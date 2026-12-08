package dev.smartparking.auth;

import java.time.Clock;
import java.time.Instant;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AuthService {
    private static final Pattern EMAIL = Pattern.compile("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$");
    private final AuthRepository repository;
    private final PasswordEncoder passwordEncoder;
    private final SessionStore sessions;
    private final AuthProperties properties;
    private final Clock clock;

    public AuthService(AuthRepository repository, PasswordEncoder passwordEncoder,
                       SessionStore sessions, AuthProperties properties, Clock clock) {
        this.repository = repository;
        this.passwordEncoder = passwordEncoder;
        this.sessions = sessions;
        this.properties = properties;
        this.clock = clock;
    }

    public LoginResult register(String name, String email, String password) {
        validateRegistration(name, email, password);
        String normalizedEmail = normalizeEmail(email);
        AuthModels.User user = repository.create(name.trim(), email.trim(), normalizedEmail,
                passwordEncoder.encode(password));
        return createSession(user);
    }

    @Transactional(noRollbackFor = InvalidCredentialsException.class)
    public LoginResult login(String email, String password) {
        String normalizedEmail = normalizeEmail(email);
        Optional<AuthModels.User> candidate = repository.lockByNormalizedEmail(normalizedEmail);
        if (candidate.isEmpty()) throw new InvalidCredentialsException();
        AuthModels.User user = candidate.get();
        Instant now = Instant.now(clock);
        if (user.lockedUntil() != null && user.lockedUntil().isAfter(now)) throw new InvalidCredentialsException();
        if (!passwordEncoder.matches(password == null ? "" : password, user.passwordHash())) {
            int count = user.lockedUntil() == null ? user.failedLoginCount() + 1 : 1;
            Instant lock = count >= properties.maxFailedLogins() ? now.plus(properties.lockoutDuration()) : null;
            repository.recordFailedLogin(user.id(), count, lock);
            throw new InvalidCredentialsException();
        }
        repository.resetFailedLogins(user.id());
        return createSession(user);
    }

    public void logout(String token) {
        sessions.revoke(token);
    }

    public Optional<AuthModels.Session> introspect(String token) {
        return sessions.find(token);
    }

    private LoginResult createSession(AuthModels.User user) {
        SessionStore.CreatedSession session = sessions.create(user.id(), user.name());
        return new LoginResult(user.id(), user.name(), user.email(), session.token(), session.expiresAt());
    }

    private void validateRegistration(String name, String email, String password) {
        if (name == null || name.trim().length() < 2 || name.trim().length() > 100
                || email == null || !EMAIL.matcher(email.trim()).matches()
                || password == null || password.length() < 8 || password.length() > 200) {
            throw new InvalidRegistrationException();
        }
    }

    static String normalizeEmail(String email) {
        return email == null ? "" : email.trim().toLowerCase(Locale.ROOT);
    }

    public record LoginResult(long userId, String name, String email, String token, Instant expiresAt) { }
    public static class InvalidCredentialsException extends RuntimeException { }
    public static class InvalidRegistrationException extends RuntimeException { }
}
