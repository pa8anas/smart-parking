package dev.smartparking.desktop;

import static org.junit.jupiter.api.Assertions.*;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class TelemetryApiTest {
    @Test
    void readsHourlyCoverageAndCurrentStateAndSendsFractionToForecast() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var received = new AtomicReference<String>();
        server.createContext("/", exchange -> {
            String body = switch (exchange.getRequestURI().getPath()) {
                case "/api/occupancy/parkings/1" -> """
                        {"parkingId":1,"totalSpaces":1,"spaces":[{"spaceId":1,"state":"OCCUPIED",
                        "measuredAt":"2030-05-01T08:00:00Z","source":"simulator"}]}
                        """;
                case "/api/occupancy/parkings/1/hourly" -> """
                        {"parkingId":1,"totalSpaces":3,"buckets":[{"bucketStart":"2030-05-01T08:00:00Z",
                        "occupiedSpaces":1,"observedSpaces":2,"simulatedSpaces":1}]}
                        """;
                case "/api/forecast" -> {
                    received.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                    yield "{\"horizonMinutes\":30,\"predictedRate\":0.75}";
                }
                default -> throw new AssertionError("Unexpected telemetry route");
            };
            var bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        try {
            String url = "http://127.0.0.1:" + server.getAddress().getPort();
            var api = new TelemetryApi(url, url);
            var current = api.current(1).join();
            var instant = Instant.parse("2030-05-01T08:00:00Z");
            assertEquals(instant, current.spaces().getFirst().measuredAt());
            assertTrue(current.spaces().getFirst().simulated());
            assertEquals(1., current.fullCoverageRate().orElseThrow());
            assertEquals(.5, api.hourly(1).join().buckets().getFirst().rate().orElseThrow());
            assertEquals(.75, api.forecast(instant, .5).join().predictedRate());
            var payload = JsonMapper.builder().build().readTree(received.get());
            assertEquals(instant.toString(), payload.get("timestamp").asString());
            assertEquals(.5, payload.get("occupancyRate").asDouble());
        } finally { server.stop(0); }
    }

    @Test
    void excludedAndUnobservedSpacesDoNotGenerateAZeroOccupancyEstimate() {
        var free = new TelemetryApi.Reading(1, "FREE", Instant.EPOCH, "simulator");
        var stale = new TelemetryApi.Reading(2, "UNKNOWN", Instant.EPOCH, "esp32-02");
        assertTrue(new TelemetryApi.Current(1, 3, List.of(free)).fullCoverageRate().isEmpty());
        assertTrue(new TelemetryApi.Current(1, 2, List.of(free, stale)).fullCoverageRate().isEmpty());
        assertTrue(new TelemetryApi.Bucket(Instant.EPOCH, 0, 0, 0).rate().isEmpty());
        assertEquals(0., new TelemetryApi.Bucket(Instant.EPOCH, 0, 2, 2).rate().orElseThrow());
    }
}
