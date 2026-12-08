package dev.smartparking.auth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class AuthServiceTest {
    @Test
    void normalizesEmailUsingRootLocale() {
        assertEquals("maria@example.com", AuthService.normalizeEmail("  MARIA@EXAMPLE.COM "));
    }

    @Test
    void rejectsWeakRegistrationInput() {
        assertThrows(AuthService.InvalidRegistrationException.class,
                () -> new AuthService(null, null, null, null, null).register("M", "bad", "short"));
    }
}
