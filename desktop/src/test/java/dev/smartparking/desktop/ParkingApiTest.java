package dev.smartparking.desktop;

import static org.junit.jupiter.api.Assertions.*;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import org.junit.jupiter.api.Test;

import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.AtomicReference;

class ParkingApiTest {
    @Test
    void searchesCreatesAndListsUsingTheSharedContract() throws IOException {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var searchQuery = new AtomicReference<String>();
        var listingToken = new AtomicReference<String>();
        var postToken = new AtomicReference<String>();
        var searchToken = new AtomicReference<String>();
        var postedBody = new AtomicReference<String>();
        String saved =
                """
                {"id":8,"spaceId":2,"startAt":"2030-01-01T08:00:00Z","endAt":"2030-01-01T09:00:00Z",
                 "status":"PENDING_PAYMENT","expiresAt":"2030-01-01T07:55:00Z","amountCents":200}
                """;
        server.createContext(
                "/parking/api/parkings",
                exchange -> {
                    searchQuery.set(query(exchange));
                    searchToken.set(exchange.getRequestHeaders().getFirst("Authorization"));
                    respond(
                            exchange,
                            200,
                            """
                            [{"id":1,"name":"Σύνταγμα","address":"Φιλελλήνων 10","city":"Αθήνα","latitude":37.97,"longitude":23.73}]
                            """);
                });
        server.createContext(
                "/parking/api/parkings/1/spaces",
                exchange ->
                        respond(
                                exchange,
                                200,
                                """
                                [{"id":2,"parkingId":1,"label":"A-02"}]
                                """));
        server.createContext(
                "/booking/api/bookings",
                exchange -> {
                    if (exchange.getRequestMethod().equals("POST")) {
                        postToken.set(exchange.getRequestHeaders().getFirst("Authorization"));
                        postedBody.set(
                                new String(
                                        exchange.getRequestBody().readAllBytes(),
                                        StandardCharsets.UTF_8));
                        respond(exchange, 201, saved);
                    } else {
                        listingToken.set(exchange.getRequestHeaders().getFirst("Authorization"));
                        respond(exchange, 200, "[" + saved + "]");
                    }
                });
        server.start();
        try {
            String origin = "http://127.0.0.1:" + server.getAddress().getPort();
            var api =
                    new ParkingApi(
                            origin + "/parking",
                            origin + "/booking/",
                            () -> "account-token",
                            () -> {});
            var lot = api.search("Αθήνα + κέντρο").join().getFirst();
            assertEquals("Σύνταγμα", lot.name());
            assertEquals("q=Αθήνα + κέντρο", searchQuery.get());
            var space = api.spaces(lot.id()).join().getFirst();
            assertEquals("A-02", space.label());
            assertNull(searchToken.get());
            assertEquals(37.97, lot.latitude());
            var draft =
                    new ParkingApi.CreateBooking(
                            space.id(), "2030-01-01T08:00:00Z", "2030-01-01T09:00:00Z");
            var booking = api.create(draft).join();
            assertEquals(8L, booking.id());
            assertTrue(booking.pending());
            assertEquals(200, booking.amountCents());
            assertEquals("2030-01-01T07:55:00Z", booking.expiresAt());
            var json = JsonMapper.builder().build();
            assertEquals(
                    json.readTree(
                            """
                            {"spaceId":2,"startAt":"2030-01-01T08:00:00Z","endAt":"2030-01-01T09:00:00Z"}
                            """),
                    json.readTree(postedBody.get()));
            assertEquals(List.of(booking), api.bookings().join());
            assertEquals("Bearer account-token", listingToken.get());
            assertEquals("Bearer account-token", postToken.get());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void explainsAnOverlapReturnedByTheBookingService() throws IOException {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(
                "/api/bookings", exchange -> respond(exchange, 409, "{\"message\":\"Overlap\"}"));
        server.start();
        try {
            String origin = "http://127.0.0.1:" + server.getAddress().getPort();
            var api = new ParkingApi(origin, origin, () -> "account-token", () -> {});
            var draft =
                    new ParkingApi.CreateBooking(2, "2030-01-01T08:00:00Z", "2030-01-01T09:00:00Z");
            var error = assertThrows(CompletionException.class, () -> api.create(draft).join());
            assertTrue(ParkingApi.errorMessage(error, true).contains("ήδη κρατημένη"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void paysRetriesReadsAndCancelsTheSameOwnedHold() throws IOException {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var trace = new java.util.concurrent.CopyOnWriteArrayList<String>();
        var template = """
                {"id":8,"spaceId":2,"startAt":"2030-01-01T08:00:00Z","endAt":"2030-01-01T09:00:00Z",
                 "status":"%s","expiresAt":"2030-01-01T07:55:00Z","amountCents":200}
                """;
        server.createContext("/api/bookings/8", exchange -> {
            var path = exchange.getRequestURI().getPath();
            var body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            trace.add(exchange.getRequestMethod() + " " + path + " "
                    + exchange.getRequestHeaders().getFirst("Authorization") + " " + body);
            if (trace.size() == 1) respond(exchange, 503, "{}");
            else {
                var status = path.endsWith("/pay") ? "CONFIRMED" : path.endsWith("/cancel") ? "CANCELLED" : "EXPIRED";
                respond(exchange, 200, template.formatted(status));
            }
        });
        server.start();
        try {
            String origin = "http://127.0.0.1:" + server.getAddress().getPort();
            var api = new ParkingApi(origin, origin, () -> "test-session", () -> {});
            var outcome = ParkingApi.PaymentOutcome.SUCCEEDED;
            assertThrows(CompletionException.class, () -> api.pay(8, outcome).join());
            assertEquals("CONFIRMED", api.pay(8, outcome).join().status());
            assertTrue(api.booking(8).join().released());
            assertEquals("CANCELLED", api.cancel(8).join().status());
            String payment = "POST /api/bookings/8/pay Bearer test-session {\"outcome\":\"SUCCEEDED\"}";
            assertEquals(List.of(payment, payment, "GET /api/bookings/8 Bearer test-session ",
                    "POST /api/bookings/8/cancel Bearer test-session "), trace);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void displaysOnlyTheBackendState() {
        for (var status : new String[] {"PENDING_PAYMENT", "CONFIRMED", "REJECTED", "CANCELLED", "EXPIRED", "OTHER", null}) {
            var booking = new ParkingApi.Booking(8, 2, null, null, status, null, 200);
            assertEquals("CONFIRMED".equals(status), "Επιβεβαιωμένη".equals(booking.statusLabel()));
            assertEquals("PENDING_PAYMENT".equals(status), booking.pending());
            assertEquals("REJECTED".equals(status) || "CANCELLED".equals(status) || "EXPIRED".equals(status), booking.released());
        }
    }

    private static String query(HttpExchange exchange) {
        return URLDecoder.decode(exchange.getRequestURI().getRawQuery(), StandardCharsets.UTF_8);
    }

    private static void respond(HttpExchange exchange, int status, String body) throws IOException {
        try (exchange) {
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
        }
    }
}
