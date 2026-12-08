package dev.smartparking.auth;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"auth.max-failed-logins=2", "auth.lockout-duration=PT5M", "auth.session-lifetime=PT1H",
                "debug=false"})
class AuthHttpTest {
    @Container
    static final PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
    }

    private static final Instant NOW = Instant.parse("2030-05-01T10:00:00Z");
    private static final String PASSWORD = "test-only-password";
    @MockitoBean Clock clock;
    @Value("${local.server.port}") int port;
    private RestClient http;

    @BeforeEach
    void connect() {
        when(clock.instant()).thenReturn(NOW);
        http = RestClient.create("http://127.0.0.1:" + port + "/api/auth");
    }

    @Test
    void registerLoginLogoutAndExpireAtDeadline() {
        var registered = register("session@example.test");
        var identity = introspect(registered.token());
        assertTrue(identity.active());
        assertEquals(registered.userId(), identity.userId());
        var signedIn = login("SESSION@example.test", PASSWORD);
        assertEquals(registered.userId(), signedIn.userId());
        assertNotEquals(registered.token(), signedIn.token());
        var logout = http.post().uri("/logout").headers(h -> h.setBearerAuth(signedIn.token()))
                .retrieve().toBodilessEntity();
        assertEquals(HttpStatus.NO_CONTENT, logout.getStatusCode());
        assertThrows(HttpClientErrorException.Unauthorized.class, () -> introspect(signedIn.token()));

        when(clock.instant()).thenReturn(registered.expiresAt().minusSeconds(1));
        assertTrue(introspect(registered.token()).active());
        when(clock.instant()).thenReturn(registered.expiresAt());
        assertThrows(HttpClientErrorException.Unauthorized.class, () -> introspect(registered.token()));
    }

    @Test
    void failedAttemptsResetOnSuccessAndLockUntilDeadline() {
        String email = "lockout@example.test";
        var user = register(email);
        assertThrows(HttpClientErrorException.BadRequest.class, () -> login(email, "wrong-password"));
        assertEquals(user.userId(), login(email, PASSWORD).userId());
        for (int attempt = 0; attempt < 2; attempt++) {
            assertThrows(HttpClientErrorException.BadRequest.class, () -> login(email, "wrong-password"));
        }
        when(clock.instant()).thenReturn(NOW.plusSeconds(299));
        assertThrows(HttpClientErrorException.BadRequest.class, () -> login(email, PASSWORD));
        when(clock.instant()).thenReturn(NOW.plusSeconds(300));
        assertThrows(HttpClientErrorException.BadRequest.class, () -> login(email, "wrong-password"));
        assertEquals(user.userId(), login(email, PASSWORD).userId());
    }

    private AuthController.SessionResponse register(String email) {
        var result = http.post().uri("/register").contentType(MediaType.APPLICATION_JSON)
                .body(new AuthController.RegisterRequest("Maria", email, PASSWORD, PASSWORD))
                .retrieve().toEntity(AuthController.SessionResponse.class);
        assertEquals(HttpStatus.CREATED, result.getStatusCode());
        return result.getBody();
    }

    private AuthController.SessionResponse login(String email, String password) {
        return http.post().uri("/login").contentType(MediaType.APPLICATION_JSON)
                .body(new AuthController.LoginRequest(email, password))
                .retrieve().body(AuthController.SessionResponse.class);
    }

    private AuthController.IntrospectResponse introspect(String token) {
        return http.get().uri("/introspect").headers(h -> h.setBearerAuth(token))
                .retrieve().body(AuthController.IntrospectResponse.class);
    }
}
