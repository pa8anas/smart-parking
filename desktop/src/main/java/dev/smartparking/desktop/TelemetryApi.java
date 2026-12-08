package dev.smartparking.desktop;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.OptionalDouble;
import java.util.concurrent.CompletableFuture;
import tools.jackson.databind.json.JsonMapper;

final class TelemetryApi {
    record Reading(long spaceId, String state, Instant measuredAt, String source) {
        boolean simulated() { return "simulator".equals(source); }
        boolean known() { return "FREE".equals(state) || "OCCUPIED".equals(state); }
    }

    record Current(long parkingId, int totalSpaces, List<Reading> spaces) {
        OptionalDouble fullCoverageRate() {
            if (totalSpaces <= 0 || spaces.size() != totalSpaces ||
                    spaces.stream().anyMatch(reading -> !reading.known() || reading.measuredAt() == null))
                return OptionalDouble.empty();
            long occupied = spaces.stream().filter(reading -> "OCCUPIED".equals(reading.state())).count();
            return OptionalDouble.of((double) occupied / totalSpaces);
        }
    }
    record Bucket(Instant bucketStart, int occupiedSpaces, int observedSpaces, int simulatedSpaces) {
        OptionalDouble rate() {
            return observedSpaces == 0 ? OptionalDouble.empty() :
                    OptionalDouble.of((double) occupiedSpaces / observedSpaces);
        }
    }
    record Hourly(long parkingId, int totalSpaces, List<Bucket> buckets) {}
    record ForecastInput(Instant timestamp, double occupancyRate) {}
    record Forecast(int horizonMinutes, double predictedRate) {}

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    private final JsonMapper json = JsonMapper.builder().build();
    private final String occupancyUrl, forecastUrl;

    TelemetryApi(String occupancyUrl, String forecastUrl) {
        this.occupancyUrl = occupancyUrl.strip().replaceAll("/+$", "");
        this.forecastUrl = forecastUrl.strip().replaceAll("/+$", "");
    }
    static TelemetryApi fromEnvironment() {
        return new TelemetryApi(
                System.getenv().getOrDefault("OCCUPANCY_SERVICE_URL", "http://localhost:8084"),
                System.getenv().getOrDefault("FORECAST_SERVICE_URL", "http://localhost:8085"));
    }
    CompletableFuture<Current> current(long id) {
        return send(request(occupancyUrl + "/api/occupancy/parkings/" + id).GET().build(), Current.class);
    }
    CompletableFuture<Hourly> hourly(long id) {
        return send(request(occupancyUrl + "/api/occupancy/parkings/" + id + "/hourly").GET().build(), Hourly.class);
    }
    CompletableFuture<Forecast> forecast(Instant timestamp, double rate) {
        var body = json.writeValueAsString(new ForecastInput(timestamp, rate));
        var req = request(forecastUrl + "/api/forecast").header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build();
        return send(req, Forecast.class);
    }
    private HttpRequest.Builder request(String url) {
        return HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(4)).header("Accept", "application/json");
    }
    private <T> CompletableFuture<T> send(HttpRequest req, Class<T> type) {
        return http.sendAsync(req, HttpResponse.BodyHandlers.ofString()).thenApply(response -> {
            if (response.statusCode() != 200) throw new IllegalStateException("HTTP " + response.statusCode());
            return json.readValue(response.body(), type);
        });
    }
}
