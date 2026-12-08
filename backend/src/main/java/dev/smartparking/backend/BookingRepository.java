package dev.smartparking.backend;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;

import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Repository
class BookingRepository {
    private final JdbcTemplate jdbc;
    private final NamedParameterJdbcTemplate namedJdbc;
    private final Duration holdDuration;

    BookingRepository(JdbcTemplate jdbc, @org.springframework.beans.factory.annotation.Value("${booking.hold-duration:PT5M}") Duration holdDuration) {
        if (holdDuration.toMillis() < 1) throw new IllegalArgumentException("A hold must last at least one millisecond.");
        this.jdbc = jdbc;
        this.namedJdbc = new NamedParameterJdbcTemplate(jdbc);
        this.holdDuration = holdDuration;
    }

    List<Long> available(List<Long> spaceIds, OffsetDateTime startAt, OffsetDateTime endAt) {
        if (spaceIds.isEmpty()) return List.of();
        var params = new MapSqlParameterSource("spaces", spaceIds)
                .addValue("startAt", startAt).addValue("endAt", endAt);
        var blocked = new HashSet<>(namedJdbc.queryForList("""
                SELECT DISTINCT space_id FROM bookings
                WHERE space_id IN (:spaces)
                  AND status IN ('PENDING_PAYMENT', 'CONFIRMED')
                  AND (status = 'CONFIRMED' OR expires_at > statement_timestamp())
                  AND tstzrange(start_at, end_at, '[)') && tstzrange(:startAt, :endAt, '[)')
                """, params, Long.class));
        return spaceIds.stream().filter(id -> !blocked.contains(id)).toList();
    }

    @Transactional
    Booking create(long spaceId, long userId, OffsetDateTime startAt, OffsetDateTime endAt) {
        jdbc.queryForObject("SELECT pg_advisory_xact_lock(?)", (rs, row) -> true, spaceId);
        jdbc.update("""
                UPDATE bookings SET status = 'EXPIRED', expires_at = NULL
                WHERE space_id = ? AND status = 'PENDING_PAYMENT' AND expires_at <= clock_timestamp()
                """, spaceId);
        try {
            return jdbc.queryForObject("""
                    INSERT INTO bookings (space_id, auth_user_id, start_at, end_at, status, expires_at, amount_cents)
                    VALUES (?, ?, ?, ?, 'PENDING_PAYMENT', clock_timestamp() + (? * interval '1 millisecond'), 200)
                    RETURNING id, space_id, start_at, end_at, status, expires_at, amount_cents
                    """, BookingRepository::read, spaceId, userId, startAt, endAt, holdDuration.toMillis());
        } catch (DataAccessException ex) {
            // PostgreSQL reports exclusion violations only after resolving concurrent inserts.
            if (ex.getMostSpecificCause() instanceof SQLException sql && "23P01".equals(sql.getSQLState())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "This space is already booked for that time.", ex);
            }
            throw ex;
        }
    }

    List<Booking> findByUser(long userId) {
        jdbc.update("""
                UPDATE bookings SET status = 'EXPIRED', expires_at = NULL
                WHERE auth_user_id = ? AND status = 'PENDING_PAYMENT' AND expires_at <= clock_timestamp()
                """, userId);
        return jdbc.query("""
                SELECT id, space_id, start_at, end_at, status, expires_at, amount_cents FROM bookings
                WHERE auth_user_id = ?
                ORDER BY start_at, id
                """, BookingRepository::read, userId);
    }

    Optional<Booking> findById(long id, long userId) {
        jdbc.update("""
                UPDATE bookings SET status = 'EXPIRED', expires_at = NULL
                WHERE id = ? AND auth_user_id = ? AND status = 'PENDING_PAYMENT' AND expires_at <= clock_timestamp()
                """, id, userId);
        return findByIdWithoutSweep(id, userId);
    }

    Booking confirm(long id, long userId) {
        return transition(id, userId, "CONFIRMED");
    }

    Booking cancel(long id, long userId) {
        return transition(id, userId, "CANCELLED");
    }

    Booking decline(long id, long userId) {
        return transition(id, userId, "REJECTED");
    }

    private Booking transition(long id, long userId, String target) {
        // Sample the deadline after taking the owner's row lock, even if the caller waited for a writer.
        var updated = jdbc.query("""
                WITH hold AS MATERIALIZED (
                    SELECT id, auth_user_id, expires_at FROM bookings
                    WHERE id = ? AND auth_user_id = ? AND status = 'PENDING_PAYMENT' FOR UPDATE
                ), decision AS MATERIALIZED (
                    SELECT id, auth_user_id, CASE WHEN expires_at > clock_timestamp() THEN CAST(? AS text)
                           ELSE 'EXPIRED' END AS next_status FROM hold
                )
                UPDATE bookings b SET status = d.next_status,
                    expires_at = CASE WHEN d.next_status = 'CONFIRMED' THEN b.expires_at ELSE NULL END
                FROM decision d WHERE b.id = d.id AND b.auth_user_id = d.auth_user_id AND b.status = 'PENDING_PAYMENT'
                RETURNING b.id, b.space_id, b.start_at, b.end_at, b.status, b.expires_at, b.amount_cents
                """, BookingRepository::read, id, userId, target);
        if (!updated.isEmpty()) return updated.getFirst();
        // A concurrent identical retry reaches this branch after the first transaction commits.
        return findByIdWithoutSweep(id, userId).orElseThrow(() ->
                new ResponseStatusException(HttpStatus.NOT_FOUND, "Booking not found."));
    }

    private Optional<Booking> findByIdWithoutSweep(long id, long userId) {
        return jdbc.query("""
                SELECT id, space_id, start_at, end_at, status, expires_at, amount_cents FROM bookings
                WHERE id = ? AND auth_user_id = ?
                """, BookingRepository::read, id, userId).stream().findFirst();
    }

    private static Booking read(ResultSet row, int rowNumber) throws SQLException {
        return new Booking(row.getLong("id"), row.getLong("space_id"),
                row.getObject("start_at", OffsetDateTime.class), row.getObject("end_at", OffsetDateTime.class),
                row.getString("status"), row.getObject("expires_at", OffsetDateTime.class), row.getInt("amount_cents"));
    }
}
