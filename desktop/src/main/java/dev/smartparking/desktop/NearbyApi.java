package dev.smartparking.desktop;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;
import tools.jackson.databind.json.JsonMapper;

final class NearbyApi {
    record Point(double latitude, double longitude) {
        Point {
            if (!Double.isFinite(latitude) || !Double.isFinite(longitude)
                    || Math.abs(latitude) > 90 || Math.abs(longitude) > 180) {
                throw new IllegalArgumentException("Invalid map point");
            }
        }
    }

    record Interval(OffsetDateTime start, OffsetDateTime end) {}

    record RecommendedSpace(long id, String label, boolean available, String state,
                            java.time.Instant measuredAt, String source) {}

    record RecommendedLot(long id, String name, String address, String city, double latitude, double longitude,
                          long distanceMeters, Long drivingSeconds, List<RecommendedSpace> spaces) {
        ParkingApi.Lot lot() { return new ParkingApi.Lot(id, name, address, city, latitude, longitude); }
    }

    record Recommendations(String ranking, String routing, List<RecommendedLot> parkings) {}

    record Schedule(List<String> days, String opensAt, String closesAt, String timeZone) {}

    record StreetSpace(long id, String label, double latitude, double longitude, String state,
                       String measuredAt, String source, boolean simulated) {}

    record StreetZone(long id, String name, String address, String city, double latitude, double longitude,
                      long distanceMeters, List<Point> geometry, Schedule schedule, List<String> restrictions,
                      boolean permitted, boolean demo, List<StreetSpace> spaces) {
        ParkingApi.Lot marker() { return new ParkingApi.Lot(id, name, address, city, latitude, longitude); }
    }

    private record RecommendationQuery(Point origin, Point destination, int radiusMeters, int limit,
                                       String startAt, String endAt) {}
    private record StreetQuery(Point center, int radiusMeters, int limit, String at) {}

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    private final JsonMapper json = JsonMapper.builder().build();
    private final URI recommendations;
    private final URI zones;
    private final Supplier<String> token;
    private final Runnable expired;

    NearbyApi(String parking, String recommendation, Supplier<String> token, Runnable expired) {
        this.recommendations = URI.create(recommendation.strip()).resolve("/api/recommendations");
        this.zones = URI.create(parking.strip()).resolve("/api/street-zones/nearby");
        this.token = token;
        this.expired = expired;
    }

    static NearbyApi fromEnvironment(Supplier<String> token, Runnable expired) {
        return new NearbyApi(
                System.getenv().getOrDefault("PARKING_SERVICE_URL", "http://localhost:8081"),
                System.getenv().getOrDefault("RECOMMENDATION_SERVICE_URL", "http://localhost:8087"),
                token, expired);
    }

    CompletableFuture<Recommendations> recommendations(Point origin, Point destination, Interval interval) {
        var data = new RecommendationQuery(origin, destination, 3000, 10,
                interval.start().toInstant().toString(), interval.end().toInstant().toString());
        return send(request(recommendations, data).header("Authorization", "Bearer " + token.get()).build(),
                Recommendations.class);
    }

    CompletableFuture<List<StreetZone>> streetZones(Point center, Interval interval) {
        var data = new StreetQuery(center, 3000, 10, interval.start().toInstant().toString());
        return send(request(zones, data).build(), StreetZone[].class).thenApply(List::of);
    }

    private HttpRequest.Builder request(URI uri, Object data) {
        return HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(12))
                .header("Accept", "application/json").header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(data)));
    }

    private <T> CompletableFuture<T> send(HttpRequest request, Class<T> type) {
        return http.sendAsync(request, HttpResponse.BodyHandlers.ofString()).thenApply(response -> {
            if (response.statusCode() != 200) {
                if (response.statusCode() == 401 && request.headers().firstValue("Authorization").isPresent())
                    expired.run();
                throw new IllegalStateException("HTTP " + response.statusCode());
            }
            return json.readValue(response.body(), type);
        });
    }
}
