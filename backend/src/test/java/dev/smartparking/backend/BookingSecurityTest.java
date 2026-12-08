package dev.smartparking.backend;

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
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;

@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class BookingSecurityTest {
    @Container
    static final PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17");
    private static HttpServer upstream;
    private static final HttpClient client = HttpClient.newHttpClient();
    private static final JsonMapper json = new JsonMapper();
    private static final Map<Long, String> recordedPayments = new ConcurrentHashMap<>();
    private static final AtomicLong interruptAfterRecording = new AtomicLong(-1);

    @LocalServerPort
    int port;

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry properties) throws IOException {
        upstream = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        upstream.createContext("/api/auth/introspect", exchange -> {
            switch (exchange.getRequestHeaders().getFirst("Authorization")) {
                case "Bearer first-session" -> respond(exchange, 200, "{\"active\":true,\"userId\":1,\"name\":\"Driver\"}");
                case "Bearer second-session" -> respond(exchange, 200, "{\"active\":true,\"userId\":2,\"name\":\"Driver\"}");
                case "Bearer payment-session" -> respond(exchange, 200, "{\"active\":true,\"userId\":3,\"name\":\"Driver\"}");
                case "Bearer inactive" -> respond(exchange, 200, "{\"active\":false,\"userId\":1}");
                case "Bearer unavailable" -> respond(exchange, 503, "{}");
                default -> respond(exchange, 401, "{}");
            }
        });
        upstream.createContext("/api/spaces/1", exchange -> respond(exchange, 200, "{}"));
        upstream.createContext("/api/payments", BookingSecurityTest::payment);
        upstream.start();
        String url = "http://127.0.0.1:" + upstream.getAddress().getPort();
        properties.add("parking.service.url", () -> url);
        properties.add("auth.service.url", () -> url);
        properties.add("payment.service.url", () -> url);
        properties.add("spring.datasource.url", postgres::getJdbcUrl);
        properties.add("spring.datasource.username", postgres::getUsername);
        properties.add("spring.datasource.password", postgres::getPassword);
    }

    @AfterAll
    static void stopUpstream() {
        if (upstream != null) upstream.stop(0);
    }

    private static void respond(HttpExchange exchange, int status, String json) throws IOException {
        try (exchange) {
            byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
        }
    }

    private static void payment(HttpExchange exchange) throws IOException {
        if (!"Bearer payment-session".equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
            respond(exchange, 401, "{}");
            return;
        }
        if (exchange.getRequestMethod().equals("POST")) {
            var attempt = json.readTree(exchange.getRequestBody().readAllBytes());
            long id = attempt.get("bookingId").asLong();
            String receipt = json.writeValueAsString(Map.of("id", 10 + id, "bookingId", id,
                    "userId", 3, "amountCents", 200, "outcome", attempt.get("outcome").asString()));
            String stored = recordedPayments.putIfAbsent(id, receipt);
            if (interruptAfterRecording.compareAndSet(id, -1)) {
                respond(exchange, 503, "{}");
                return;
            }
            respond(exchange, stored == null ? 201 : 200, stored == null ? receipt : stored);
        } else {
            var path = exchange.getRequestURI().getPath();
            var stored = recordedPayments.get(Long.parseLong(path.substring(path.lastIndexOf('/') + 1)));
            respond(exchange, stored == null ? 404 : 200, stored == null ? "{}" : stored);
        }
    }

    private HttpResponse<String> bookings(String token, String body) throws Exception {
        return bookingRoute("", token, body);
    }

    private HttpResponse<String> bookingRoute(String suffix, String token, String body) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/bookings" + suffix))
                .timeout(Duration.ofSeconds(10));
        if (token != null) request.header("Authorization", "Bearer " + token);
        if (body != null) request.header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body));
        return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void rejectsMissingAndInvalidSessionsAndReportsAuthServiceOutages() throws Exception {
        assertEquals(401, bookings(null, null).statusCode());
        assertEquals(401, bookings("expired", null).statusCode());
        assertEquals(401, bookings("inactive", null).statusCode());
        assertEquals(503, bookings("unavailable", null).statusCode());
    }

    @Test
    void introspectedUserOwnsEachBookingWhileOverlapsAreCheckedAcrossUsers() throws Exception {
        String interval = """
                {"spaceId":1,"startAt":"2030-06-01T08:00:00Z","endAt":"2030-06-01T10:00:00Z"}
                """;
        var first = bookings("first-session", interval);
        assertEquals(201, first.statusCode());
        var check = """
                {"spaceIds":[1,2],"startAt":"2030-06-01T08:00:00Z","endAt":"2030-06-01T10:00:00Z"}
                """;
        assertEquals(401, bookingRoute("/availability", null, check).statusCode());
        var available = bookingRoute("/availability", "second-session", check);
        assertEquals(200, available.statusCode());
        assertEquals(json.readTree("{\"availableSpaceIds\":[2]}"), json.readTree(available.body()));
        assertEquals(400, bookingRoute("/availability", "second-session",
                check.replace("[1,2]", "[1,1]")).statusCode());
        assertEquals(400, bookingRoute("/availability", "second-session",
                check.replace("[1,2]", "[1,0]")).statusCode());
        var overlapping = interval.replace("08:00", "09:30");
        assertEquals(409, bookings("second-session", overlapping).statusCode());
        var second = bookings("second-session", interval.replace("06-01", "06-02"));
        assertEquals(201, second.statusCode());
        assertHistory("first-session", first.body());
        assertHistory("second-session", second.body());
    }

    private void assertHistory(String token, String expectedBooking) throws Exception {
        var list = bookings(token, null);
        assertEquals(200, list.statusCode());
        assertEquals(json.readTree("[" + expectedBooking + "]"), json.readTree(list.body()));
    }

    @Test
    void resumesRecordedPaymentAndVerifiesOwnershipAndPersistedOutcome() throws Exception {
        var created = bookings("payment-session",
                "{\"spaceId\":1,\"startAt\":\"2032-05-15T09:00:00Z\",\"endAt\":\"2032-05-15T10:00:00Z\"}");
        assertEquals(201, created.statusCode());
        var hold = json.readTree(created.body());
        assertEquals("PENDING_PAYMENT", hold.get("status").asString());
        long id = hold.get("id").asLong();
        String base = "/" + id;
        String success = "{\"outcome\":\"SUCCEEDED\"}";
        String failed = "{\"outcome\":\"FAILED\"}";
        assertEquals(404, bookingRoute(base + "/pay", "second-session", success).statusCode());
        assertEquals(409, bookingRoute(base + "/confirm", "payment-session", "").statusCode());
        assertEquals(409, bookingRoute(base + "/decline", "payment-session", "").statusCode());
        assertEquals(400, bookingRoute(base + "/pay", "payment-session", "{}").statusCode());
        assertEquals(400, bookingRoute(base + "/pay", "payment-session", "{\"outcome\":0}").statusCode());
        interruptAfterRecording.set(id);
        assertEquals(503, bookingRoute(base + "/pay", "payment-session", success).statusCode());
        assertEquals("PENDING_PAYMENT", json.readTree(bookingRoute(base,"payment-session",null).body()).get("status").asString());
        var retry = bookingRoute(base + "/pay", "payment-session", failed);
        assertEquals(200, retry.statusCode());
        assertEquals("CONFIRMED", json.readTree(retry.body()).get("status").asString());
        assertEquals(retry.body(), bookingRoute(base + "/pay", "payment-session", failed).body());
        assertEquals(409, bookingRoute(base + "/decline", "payment-session", "").statusCode());
    }
}
