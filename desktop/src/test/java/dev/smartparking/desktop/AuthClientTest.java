package dev.smartparking.desktop;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class AuthClientTest {
    @Test
    void loginUsesAuthServiceAndParsesInMemorySession() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/auth/login", exchange -> {
            var request = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(request.contains("maria@example.com"));
            var body = "{\"userId\":7,\"name\":\"Maria\",\"email\":\"maria@example.com\","
                    + "\"token\":\"opaque-token\",\"expiresAt\":\"2099-01-01T00:00:00Z\"}";
            exchange.sendResponseHeaders(200, body.length());
            exchange.getResponseBody().write(body.getBytes(StandardCharsets.UTF_8));
            exchange.close();
        });
        server.start();
        try {
            var session = new AuthClient("http://127.0.0.1:" + server.getAddress().getPort())
                    .login("maria@example.com", "password123")
                    .get(5, TimeUnit.SECONDS);
            assertEquals("Maria", session.name());
            assertEquals("opaque-token", session.token());
            assertTrue(!session.expired());
        } finally {
            server.stop(0);
        }
    }
}
