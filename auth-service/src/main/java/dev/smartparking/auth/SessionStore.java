package dev.smartparking.auth;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;

@Component
public class SessionStore {
    private final SecureRandom random = new SecureRandom();
    private final Map<String, StoredSession> sessions = new ConcurrentHashMap<>();
    private final Clock clock;
    private final AuthProperties properties;

    public SessionStore(AuthProperties properties, Clock clock) {
        this.properties = properties;
        this.clock = clock;
    }

    public CreatedSession create(long userId, String name) {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        Instant expiresAt = Instant.now(clock).plus(properties.sessionLifetime());
        sessions.put(token, new StoredSession(userId, name, expiresAt));
        return new CreatedSession(token, expiresAt);
    }

    public Optional<AuthModels.Session> find(String token) {
        StoredSession session = sessions.get(token);
        if (session == null) return Optional.empty();
        if (!session.expiresAt().isAfter(Instant.now(clock))) {
            sessions.remove(token, session);
            return Optional.empty();
        }
        return Optional.of(new AuthModels.Session(session.userId(), session.name(), session.expiresAt()));
    }

    public void revoke(String token) {
        sessions.remove(token);
    }

    record CreatedSession(String token, Instant expiresAt) { }
    private record StoredSession(long userId, String name, Instant expiresAt) { }
}
