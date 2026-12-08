package dev.smartparking.payment;

import static org.junit.jupiter.api.Assertions.*;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Set;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.json.JsonMapper;

@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class PaymentIntegrationTest {
    @Container static final PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17");
    private static HttpServer upstream;
    private static final HttpClient client = HttpClient.newHttpClient();
    private static final JsonMapper json = new JsonMapper();
    private static final AtomicBoolean closed = new AtomicBoolean(false);
    private static final CountDownLatch fetchedLateHold = new CountDownLatch(1);

    @LocalServerPort int port;
    @Autowired DataSource db;

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry properties) throws IOException {
        upstream = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        upstream.createContext("/api/auth/introspect", exchange -> {
            String token = exchange.getRequestHeaders().getFirst("Authorization");
            if ("Bearer a".equals(token) || "Bearer b".equals(token)) {
                reply(exchange, 200, "{\"active\":true,\"userId\":" + ("Bearer a".equals(token) ? 11 : 22) +
                        ",\"name\":\"Test Driver\"}");
            } else {
                reply(exchange, 401, "{}");
            }
        });
        upstream.createContext("/api/bookings/", exchange -> {
            int id = Integer.parseInt(exchange.getRequestURI().getPath().substring("/api/bookings/".length()));
            String owner = id == 22 ? "Bearer b" : "Bearer a";
            if (!owner.equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
                reply(exchange, 404, "{}");
                return;
            }
            String status = id == 8 || (id == 7 && closed.get()) ? "EXPIRED" : "PENDING_PAYMENT";
            var expiry = Instant.now().plusSeconds(id == 14 ? 1 : 600);
            reply(exchange, 200, "{\"id\":" + id + ",\"spaceId\":1,\"amountCents\":200,\"status\":\"" + status +
                    "\",\"expiresAt\":\"" + expiry + "\"}");
            if (id == 14) fetchedLateHold.countDown();
        });
        upstream.start();
        String url = "http://127.0.0.1:" + upstream.getAddress().getPort();
        properties.add("auth.service.url", () -> url);
        properties.add("booking.service.url", () -> url);
        properties.add("spring.datasource.url", postgres::getJdbcUrl);
        properties.add("spring.datasource.username", postgres::getUsername);
        properties.add("spring.datasource.password", postgres::getPassword);
    }

    @AfterAll static void stop() {
        if (upstream != null) upstream.stop(0);
    }

    private static void reply(HttpExchange exchange, int status, String body) throws IOException {
        try (exchange) {
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
        }
    }

    private HttpRequest request(String path, String token, String body) {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/payments" + path))
                .timeout(Duration.ofSeconds(15));
        if (token != null) request.header("Authorization", "Bearer " + token);
        if (body != null) request.header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body));
        return request.build();
    }

    private HttpResponse<String> send(String path, String token, String body) throws Exception {
        return client.send(request(path, token, body), HttpResponse.BodyHandlers.ofString());
    }

    private static String body(long id, String outcome) {
        return "{\"bookingId\":" + id + ",\"outcome\":\"" + outcome + "\"}";
    }

    @Test void concurrentRequestsRecordOnceAndRetriesKeepTheOriginalOutcome() throws Exception {
        var success = client.sendAsync(request("", "a", body(7, "SUCCEEDED")), HttpResponse.BodyHandlers.ofString());
        var decline = client.sendAsync(request("", "a", body(7, "FAILED")), HttpResponse.BodyHandlers.ofString());
        var first = success.get(20, TimeUnit.SECONDS);
        var second = decline.get(20, TimeUnit.SECONDS);
        assertEquals(Set.of(200, 201), Set.copyOf(java.util.List.of(first.statusCode(), second.statusCode())));
        assertEquals(json.readTree(first.body()), json.readTree(second.body()));
        var payment = json.readTree(first.body());
        assertTrue(payment.get("id").asLong() > 0);
        assertEquals(200, payment.get("amountCents").asInt());
        assertEquals(11, payment.get("userId").asLong());
        assertEquals(first.statusCode() == 201 ? "SUCCEEDED" : "FAILED", payment.get("outcome").asString());

        closed.set(true);
        var retry = send("", "a", body(7, "FAILED"));
        assertEquals(200, retry.statusCode());
        assertEquals(payment, json.readTree(retry.body()));
        assertEquals(payment, json.readTree(send("/booking/7", "a", null).body()));
        assertEquals(payment, json.readTree(send("/" + payment.get("id").asLong(), "a", null).body()));
    }

    @Test void allReadsAndRetriesAreOwnedAndPricingComesFromBooking() throws Exception {
        var created = send("", "b", body(22, "FAILED"));
        assertEquals(201, created.statusCode());
        var payment = json.readTree(created.body());
        assertEquals("FAILED", payment.get("outcome").asString());
        assertEquals(22L, payment.get("userId").asLong());
        var id = payment.get("id").asLong();

        assertEquals(401, send("", null, null).statusCode());
        assertEquals(401, send("/" + id, "revoked", null).statusCode());
        assertEquals(404, send("", "a", body(22, "SUCCEEDED")).statusCode());
        assertEquals(404, send("/booking/22", "a", null).statusCode());
        assertEquals(404, send("/" + id, "a", null).statusCode());
        assertEquals(json.readTree("[" + created.body() + "]"), json.readTree(send("", "b", null).body()));
        assertEquals(400, send("", "b", "{\"bookingId\":22,\"outcome\":\"SUCCEEDED\",\"amountCents\":1}").statusCode());
        assertEquals(400, send("", "b", body(22, "UNKNOWN")).statusCode());
    }

    @Test void refusesClosedHoldAndResultArrivingAfterDeadline() throws Exception {
        assertEquals(409, send("", "a", body(8, "SUCCEEDED")).statusCode());
        try (var connection = db.getConnection(); var sql = connection.createStatement()) {
            connection.setAutoCommit(false);
            sql.execute("SELECT pg_advisory_xact_lock(14)");
            var delayed = client.sendAsync(request("", "a", body(14, "SUCCEEDED")), HttpResponse.BodyHandlers.ofString());
            assertTrue(fetchedLateHold.await(8, TimeUnit.SECONDS));
            // The gateway verified a live hold. Keep the ledger write waiting until it has expired.
            sql.execute("SELECT pg_sleep(1.1)");
            connection.commit();
            assertEquals(409, delayed.get(10, TimeUnit.SECONDS).statusCode());
        }
        assertEquals(404, send("/booking/8", "a", null).statusCode());
        assertEquals(404, send("/booking/14", "a", null).statusCode());
    }
}
