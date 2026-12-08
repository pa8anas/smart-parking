package dev.smartparking.recommendation;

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
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class RecommendationHttpTest {
    private static final JsonMapper JSON = new JsonMapper();
    private static final HttpClient HTTP = HttpClient.newHttpClient();
    private static final String TIMES = """
            ,"startAt":"2030-06-01T08:00:00Z","endAt":"2030-06-01T10:00:00Z"}
            """;
    private static final String ORIGIN = """
            {"origin":{"latitude":37.97,"longitude":23.73}
            """;
    private static final String DESTINATION = """
            ,"destination":{"latitude":37.93,"longitude":23.63}
            """;
    private static final AtomicBoolean empty = new AtomicBoolean();
    private static final AtomicBoolean routingOffline = new AtomicBoolean();
    private static final AtomicBoolean occupancyOffline = new AtomicBoolean();
    private static final AtomicReference<JsonNode> searchBody = new AtomicReference<>();
    private static final AtomicReference<JsonNode> availabilityBody = new AtomicReference<>();
    private static HttpServer upstream;

    @LocalServerPort
    int port;

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry properties) throws IOException {
        upstream = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        upstream.createContext("/api/parkings/nearby", exchange -> {
            if (!"POST".equals(exchange.getRequestMethod()) || exchange.getRequestURI().getRawQuery() != null) {
                respond(exchange, 405, "{}");
                return;
            }
            searchBody.set(JSON.readTree(exchange.getRequestBody().readAllBytes()));
            respond(exchange, 200, empty.get() ? "[]" : """
                    [{"id":1,"name":"Syntagma","address":"Filellinon","city":"Athens",
                      "latitude":37.97349,"longitude":23.73333,"distanceMeters":80},
                     {"id":2,"name":"Monastiraki","address":"Athinas","city":"Athens",
                      "latitude":37.97813,"longitude":23.72549,"distanceMeters":180}]
                    """);
        });
        upstream.createContext("/api/parkings/1/spaces", exchange -> respond(exchange, 200, """
                [{"id":1,"parkingId":1,"label":"A-01"},{"id":2,"parkingId":1,"label":"A-02"}]
                """));
        upstream.createContext("/api/parkings/2/spaces", exchange -> respond(exchange, 200, """
                [{"id":4,"parkingId":2,"label":"B-01"}]
                """));
        upstream.createContext("/api/bookings/availability", exchange -> {
            availabilityBody.set(JSON.readTree(exchange.getRequestBody().readAllBytes()));
            if (!"Bearer test-session".equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
                respond(exchange, 401, "{}");
                return;
            }
            respond(exchange, 200, empty.get() ? "{\"availableSpaceIds\":[]}" : "{\"availableSpaceIds\":[2,4]}");
        });
        upstream.createContext("/api/occupancy/parkings/1", exchange ->
                respond(exchange, occupancyOffline.get() ? 503 : 200, """
                        {"parkingId":1,"totalSpaces":2,"spaces":[
                         {"spaceId":1,"state":"FREE","measuredAt":"2029-06-01T07:50:00Z","source":"simulator"},
                         {"spaceId":2,"state":"OCCUPIED","measuredAt":"2029-06-01T07:55:00Z","source":"sensor"}]}
                        """));
        upstream.createContext("/api/occupancy/parkings/2", exchange -> respond(exchange, 200, """
                {"parkingId":2,"totalSpaces":1,"spaces":[
                 {"spaceId":4,"state":"UNKNOWN","measuredAt":null,"source":null}]}
                """));
        upstream.createContext("/table/v1/driving/", exchange -> {
            var query = exchange.getRequestURI().getRawQuery();
            if (!query.contains("sources=0&destinations=1;2&annotations=duration")) {
                respond(exchange, 400, "{}");
                return;
            }
            respond(exchange, routingOffline.get() ? 502 : 200, """
                    {"code":"Ok","durations":[[720.3,120.1]]}
                    """);
        });
        upstream.start();
        var url = "http://127.0.0.1:" + upstream.getAddress().getPort();
        properties.add("parking.service.url", () -> url);
        properties.add("booking.service.url", () -> url);
        properties.add("occupancy.service.url", () -> url);
        properties.add("osrm.base.url", () -> url);
    }

    @AfterEach
    void resetUpstream() {
        empty.set(false);
        routingOffline.set(false);
        occupancyOffline.set(false);
        searchBody.set(null);
        availabilityBody.set(null);
    }

    @AfterAll
    static void stopUpstream() {
        if (upstream != null) upstream.stop(0);
    }

    @Test
    void routesFromOriginButRanksByDistanceToKnownDestination() throws Exception {
        var origin = successful(ORIGIN + TIMES);
        assertEquals("DRIVING_TIME", origin.get("ranking").asString());
        assertEquals("AVAILABLE", origin.get("routing").asString());
        assertEquals(2L, origin.get("parkings").get(0).get("id").asLong());
        assertEquals(120, origin.get("parkings").get(0).get("drivingSeconds").asInt());
        assertEquals(37.97, searchBody.get().get("center").get("latitude").doubleValue());
        assertEquals(JSON.readTree("[1,2,4]"), availabilityBody.get().get("spaceIds"));

        var destination = successful(ORIGIN + DESTINATION + TIMES);
        assertEquals("DISTANCE", destination.get("ranking").asString());
        assertEquals("AVAILABLE", destination.get("routing").asString());
        assertEquals(1L, destination.get("parkings").get(0).get("id").asLong());
        assertEquals(80, destination.get("parkings").get(0).get("distanceMeters").asInt());
        assertEquals(720, destination.get("parkings").get(0).get("drivingSeconds").asInt());
        assertEquals(37.93, searchBody.get().get("center").get("latitude").doubleValue());
        var spaces = destination.get("parkings").get(0).get("spaces");
        assertFalse(spaces.get(0).get("available").asBoolean());
        assertEquals("FREE", spaces.get(0).get("state").asString());
        assertEquals("simulator", spaces.get(0).get("source").asString());
        assertTrue(spaces.get(1).get("available").asBoolean());
        assertEquals("OCCUPIED", spaces.get(1).get("state").asString());
    }

    @Test
    void routingAndTelemetryOutageLeaveDistanceAndBookingAvailability() throws Exception {
        routingOffline.set(true);
        occupancyOffline.set(true);
        var result = successful(ORIGIN + TIMES);
        assertEquals("DISTANCE", result.get("ranking").asString());
        assertEquals("UNAVAILABLE", result.get("routing").asString());
        var closest = result.get("parkings").get(0);
        assertEquals(1L, closest.get("id").asLong());
        assertTrue(closest.get("drivingSeconds").isNull());
        assertTrue(closest.get("spaces").get(1).get("available").asBoolean());
        assertEquals("UNKNOWN", closest.get("spaces").get(1).get("state").asString());
        assertTrue(closest.get("spaces").get(1).get("measuredAt").isNull());
    }

    @Test
    void supportsDestinationWithoutAnOriginAndValidatesBearerOnEmptyResult() throws Exception {
        var destination = "{" + DESTINATION.strip().substring(1) + TIMES;
        assertEquals("NOT_REQUESTED", successful(destination).get("routing").asString());
        empty.set(true);
        assertEquals(401, submit(destination, "Bearer revoked").statusCode());
        assertEquals(JSON.readTree("[]"), availabilityBody.get().get("spaceIds"));
        assertTrue(successful(destination).get("parkings").isEmpty());
    }

    @Test
    void invalidPointReturnsGenericBadRequestWithoutEchoingItsValues() throws Exception {
        var response = submit(ORIGIN.replace("37.97", "90.1234567") + TIMES, "Bearer test-session");
        assertEquals(400, response.statusCode());
        assertFalse(response.body().contains("90.1234567"));
        assertNull(searchBody.get());
        assertEquals(400, submit(ORIGIN + ",\"radiusMeters\":1.7" + TIMES, "Bearer test-session").statusCode());
    }

    private JsonNode successful(String request) throws Exception {
        var response = submit(request, "Bearer test-session");
        assertEquals(200, response.statusCode(), response.body());
        assertEquals("no-store", response.headers().firstValue("Cache-Control").orElseThrow());
        return JSON.readTree(response.body());
    }

    private HttpResponse<String> submit(String json, String bearer) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/recommendations"))
                .timeout(Duration.ofSeconds(10)).header("Authorization", bearer)
                .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(json)).build();
        return HTTP.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private static void respond(HttpExchange exchange, int status, String json) throws IOException {
        try (exchange) {
            byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
        }
    }
}
