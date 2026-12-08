package dev.smartparking.auth;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class AuthRepository {
    private final JdbcTemplate jdbc;

    public AuthRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<AuthModels.User> lockByNormalizedEmail(String normalizedEmail) {
        return jdbc.query("SELECT id, name, email, password_hash, failed_login_count, locked_until "
                        + "FROM auth_users WHERE normalized_email = ? FOR UPDATE", this::mapUser, normalizedEmail)
                .stream().findFirst();
    }

    public AuthModels.User create(String name, String email, String normalizedEmail, String passwordHash) {
        try {
            return jdbc.queryForObject("INSERT INTO auth_users (name, email, normalized_email, password_hash) "
                            + "VALUES (?, ?, ?, ?) RETURNING id, name, email, password_hash, failed_login_count, locked_until",
                    this::mapUser, name, email, normalizedEmail, passwordHash);
        } catch (DataIntegrityViolationException exception) {
            throw new EmailAlreadyExistsException();
        }
    }

    public void recordFailedLogin(long id, int count, Instant lockedUntil) {
        jdbc.update("UPDATE auth_users SET failed_login_count = ?, locked_until = ? WHERE id = ?",
                count, lockedUntil == null ? null : lockedUntil.atOffset(ZoneOffset.UTC), id);
    }

    public void resetFailedLogins(long id) {
        jdbc.update("UPDATE auth_users SET failed_login_count = 0, locked_until = NULL WHERE id = ?", id);
    }

    private AuthModels.User mapUser(ResultSet rs, int row) throws SQLException {
        var lockedUntil = rs.getObject("locked_until", OffsetDateTime.class);
        return new AuthModels.User(rs.getLong("id"), rs.getString("name"), rs.getString("email"),
                rs.getString("password_hash"), rs.getInt("failed_login_count"),
                lockedUntil == null ? null : lockedUntil.toInstant());
    }

    public static class EmailAlreadyExistsException extends RuntimeException { }
}
