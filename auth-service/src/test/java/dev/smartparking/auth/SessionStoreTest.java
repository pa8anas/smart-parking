package dev.smartparking.auth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

class SessionStoreTest {
    @Test
    void createsAndRevokesOpaqueSessions() {
        Instant now = Instant.parse("2030-01-01T00:00:00Z");
        Clock clock = Clock.fixed(now, ZoneOffset.UTC);
        SessionStore store = new SessionStore(new AuthProperties(Duration.ofMinutes(5), 5, Duration.ofMinutes(1)), clock);

        SessionStore.CreatedSession created = store.create(7, "Maria");
        assertEquals(43, created.token().length());
        assertTrue(store.find(created.token()).isPresent());
        store.revoke(created.token());
        assertTrue(store.find(created.token()).isEmpty());
    }
}
