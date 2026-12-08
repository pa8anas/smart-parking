package dev.smartparking.backend;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Testcontainers
class BookingRepositoryTest {
    @Container
    static final PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17");

    private static BookingRepository bookings;
    private static JdbcTemplate jdbc;
    private static long demoId, keycloakId, preHoldId;
    private static TransactionTemplate transactions;
    private static final OffsetDateTime oldStart = OffsetDateTime.parse("2031-03-01T09:00:00Z");

    @BeforeAll
    static void migrateExistingDatabase() {
        var db = new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
        jdbc = new JdbcTemplate(db);
        Flyway.configure().dataSource(db).target("1").load().migrate();
        demoId = jdbc.queryForObject("""
                INSERT INTO bookings(space_id, customer, start_at, end_at) VALUES (7, '42', ?, ?) RETURNING id
                """, Long.class, oldStart, oldStart.plusHours(1));
        Flyway.configure().dataSource(db).target("2").load().migrate();
        keycloakId = jdbc.queryForObject("""
                INSERT INTO bookings(space_id, owner_subject, start_at, end_at) VALUES (7, '42', ?, ?) RETURNING id
                """, Long.class, oldStart.plusHours(1), oldStart.plusHours(2));
        Flyway.configure().dataSource(db).target("3").load().migrate();
        preHoldId = jdbc.queryForObject("""
                INSERT INTO bookings(space_id, auth_user_id, start_at, end_at) VALUES (7, 94, ?, ?) RETURNING id
                """, Long.class, oldStart.plusHours(5), oldStart.plusHours(6));
        Flyway.configure().dataSource(db).load().migrate();
        bookings = new BookingRepository(jdbc, Duration.ofMinutes(5));
        transactions = new TransactionTemplate(new JdbcTransactionManager(db));
    }

    @Test
    void migrationPreservesOldOwnersAndIntervalsWithoutAssigningThemToNewAccounts() {
        assertEquals("42", jdbc.queryForObject("SELECT legacy_customer FROM bookings WHERE id = ?", String.class, demoId));
        assertEquals("42", jdbc.queryForObject("SELECT owner_subject FROM bookings WHERE id = ?", String.class, keycloakId));
        assertTrue(bookings.findByUser(42).isEmpty());
        assertEquals(new Booking(preHoldId, 7, oldStart.plusHours(5), oldStart.plusHours(6), "CONFIRMED", null, 200),
                bookings.findByUser(94).getFirst());
        for (var start : List.of(oldStart, oldStart.plusHours(1))) {
            var ex = assertThrows(ResponseStatusException.class, () -> bookings.create(7, 42, start, start.plusHours(1)));
            assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        }
        var owned = bookings.create(7, 42, oldStart.plusHours(2), oldStart.plusHours(3));
        assertEquals(List.of(owned), bookings.findByUser(42));
    }

    @Test
    void concurrentBookingsConflictWhileAdjacentTimesAndOtherSpacesRemainAvailable() throws Exception {
        var start = OffsetDateTime.parse("2030-06-01T08:00:00Z");
        var end = start.plusHours(1);

        var ready = new CountDownLatch(2);
        var begin = new CountDownLatch(1);
        Callable<Integer> reserve = () -> {
            ready.countDown();
            if (!begin.await(10, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Timed out waiting to start concurrent reservations");
            }
            try {
                transactions.execute(status -> bookings.create(1, 1, start, end));
                return HttpStatus.CREATED.value();
            } catch (ResponseStatusException ex) {
                return ex.getStatusCode().value();
            }
        };
        try (var workers = Executors.newFixedThreadPool(2)) {
            var first = workers.submit(reserve);
            var second = workers.submit(reserve);
            assertTrue(ready.await(10, TimeUnit.SECONDS));
            begin.countDown();
            var statuses = List.of(first.get(15, TimeUnit.SECONDS), second.get(15, TimeUnit.SECONDS));
            assertEquals(List.of(201, 409), statuses.stream().sorted().toList());
        }

        var adjacent = bookings.create(1, 1, end, end.plusHours(1));
        bookings.create(2, 2, start, end);
        var mine = bookings.findByUser(1);
        assertEquals(2, mine.size());
        assertEquals(start, mine.getFirst().startAt());
        assertEquals(adjacent, mine.getLast());
    }

    @Test
    void simultaneousConfirmationsReturnTheSameBooking() throws Exception {
        var hold = bookings.create(3, 31, oldStart, oldStart.plusHours(1));
        assertEquals(HttpStatus.NOT_FOUND, assertThrows(ResponseStatusException.class,
                () -> bookings.confirm(hold.id(), 99)).getStatusCode());
        var start = new CountDownLatch(1);
        Callable<Booking> confirm = () -> {
            assertTrue(start.await(5, TimeUnit.SECONDS));
            return bookings.confirm(hold.id(), 31);
        };
        try (var workers = Executors.newFixedThreadPool(2)) {
            var first = workers.submit(confirm);
            var second = workers.submit(confirm);
            start.countDown();
            var settled = first.get(10, TimeUnit.SECONDS);
            assertEquals("CONFIRMED", settled.status());
            assertEquals(settled, second.get(10, TimeUnit.SECONDS));
        }
    }

    @Test
    void decisionUsesDatabaseTimeAfterWaitingForTheRowAndReleasesTheInterval() throws Exception {
        var hold = bookings.create(4, 31, oldStart, oldStart.plusHours(1));
        try (var conn = jdbc.getDataSource().getConnection(); var query = conn.createStatement();
                var worker = Executors.newSingleThreadExecutor()) {
            conn.setAutoCommit(false);
            query.executeUpdate("UPDATE bookings SET expires_at=clock_timestamp()+interval '0.5 seconds' WHERE id=" + hold.id());
            conn.commit();
            query.execute("SELECT id FROM bookings WHERE id=" + hold.id() + " FOR UPDATE");
            var decision = worker.submit(() -> bookings.confirm(hold.id(), 31));
            query.execute("SELECT pg_sleep(0.65)");
            conn.commit();
            assertEquals("EXPIRED", decision.get(10, TimeUnit.SECONDS).status());
        }
        var replacement = bookings.create(4, 32, oldStart, oldStart.plusHours(1));
        assertEquals("PENDING_PAYMENT", replacement.status());
        assertEquals("CANCELLED", bookings.cancel(replacement.id(), 32).status());
        var next = bookings.create(4, 31, oldStart, oldStart.plusHours(1));
        assertEquals("REJECTED", bookings.decline(next.id(), 31).status());
        assertEquals("PENDING_PAYMENT", bookings.create(4, 32, oldStart, oldStart.plusHours(1)).status());
    }

    @Test
    void batchAvailabilityIncludesOtherOwnersAndIgnoresUnconfirmedHoldsPastTheirDeadline() {
        var start = OffsetDateTime.parse("2034-01-06T09:00:00Z");
        var end = start.plusHours(1);
        var pending = bookings.create(1, 1, start, end);
        var confirmed = bookings.create(2, 2, start, end);
        var expired = bookings.create(3, 3, start, end);
        var cancelled = bookings.create(4, 4, start, end);
        var rejected = bookings.create(5, 5, start, end);
        bookings.confirm(confirmed.id(), 2);
        bookings.cancel(cancelled.id(), 4);
        bookings.decline(rejected.id(), 5);
        jdbc.update("UPDATE bookings SET expires_at = clock_timestamp() - interval '1 second' WHERE id = ?", expired.id());

        var spaces = List.of(1L, 2L, 3L, 4L, 5L);
        assertEquals(List.of(3L, 4L, 5L), bookings.available(spaces, start, end));
        assertEquals(spaces, bookings.available(spaces, end, end.plusHours(1)));
        assertEquals("PENDING_PAYMENT", jdbc.queryForObject(
                "SELECT status FROM bookings WHERE id = ?", String.class, expired.id()));
        assertEquals("PENDING_PAYMENT", bookings.findById(pending.id(), 1).orElseThrow().status());
    }
}
