package dev.smartparking.payment;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Repository
class PaymentRepository {
    private static final String COLUMNS = "id, booking_id, user_id, amount_cents, outcome, created_at";
    private final JdbcTemplate jdbc;

    PaymentRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    Optional<Payment> findByBooking(long bookingId, long userId) {
        return jdbc.query("SELECT " + COLUMNS + " FROM payments WHERE booking_id=? AND user_id=?",
                PaymentRepository::read, bookingId, userId).stream().findFirst();
    }

    Optional<Payment> find(long id, long userId) {
        return jdbc.query("SELECT " + COLUMNS + " FROM payments WHERE id=? AND user_id=?",
                PaymentRepository::read, id, userId).stream().findFirst();
    }

    List<Payment> list(long userId) {
        return jdbc.query("SELECT " + COLUMNS + " FROM payments WHERE user_id=? ORDER BY id",
                PaymentRepository::read, userId);
    }

    record Receipt(Payment payment, boolean created) {}

    @Transactional
    public Receipt record(BookingAuthority.Hold hold, long userId, Payment.Outcome outcome) {
        // Serialize the local decision; all network verification already completed before this transaction.
        jdbc.query("SELECT pg_advisory_xact_lock(?)", row -> {}, hold.id());
        var existing = findByBooking(hold.id(), userId);
        if (existing.isPresent()) return new Receipt(existing.get(), false);
        if (!"PENDING_PAYMENT".equals(hold.status())) throw inactive();

        // Evaluate one database timestamp after acquiring the lock, for both the deadline and receipt.
        var inserted = jdbc.query("""
                INSERT INTO payments (booking_id, user_id, amount_cents, outcome, created_at)
                SELECT ?, ?, ?, ?, measured_at FROM clock_timestamp() AS measured_at
                WHERE measured_at < ?
                RETURNING id, booking_id, user_id, amount_cents, outcome, created_at
                """, PaymentRepository::read, hold.id(), userId, hold.amountCents(), outcome.name(), hold.expiresAt());
        return new Receipt(inserted.stream().findFirst().orElseThrow(PaymentRepository::inactive), true);
    }

    private static ResponseStatusException inactive() {
        return new ResponseStatusException(HttpStatus.CONFLICT, "Booking is no longer an active payment hold.");
    }

    private static Payment read(ResultSet row, int index) throws SQLException {
        return new Payment(row.getLong("id"), row.getLong("booking_id"), row.getLong("user_id"),
                row.getInt("amount_cents"), Payment.Outcome.valueOf(row.getString("outcome")),
                row.getObject("created_at", OffsetDateTime.class));
    }
}
