package dev.smartparking.parking;

import java.util.Comparator;
import java.util.List;
import java.util.function.Function;
import java.util.function.ToLongFunction;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

final class Nearby {
    private static final double EARTH_RADIUS_METERS = 6_371_008.8;

    record Point(Double latitude, Double longitude) {
        boolean valid() {
            return within(latitude, 90) && within(longitude, 180);
        }

        private static boolean within(Double value, double max) {
            return value != null && Double.isFinite(value) && Math.abs(value) <= max;
        }

        private double distanceTo(Point other) {
            double lat1 = Math.toRadians(latitude);
            double lat2 = Math.toRadians(other.latitude);
            double sinLat = Math.sin((lat2 - lat1) / 2);
            double sinLon = Math.sin(Math.toRadians(other.longitude - longitude) / 2);
            double a = sinLat * sinLat + Math.cos(lat1) * Math.cos(lat2) * sinLon * sinLon;
            return 2 * EARTH_RADIUS_METERS * Math.asin(Math.sqrt(Math.clamp(a, 0, 1)));
        }

        @Override public String toString() { return "Point[redacted]"; }
    }

    record Query(Point center, Integer radiusMeters, Integer limit, String at) {
        private int radius() { return bounded(radiusMeters, 3000, 50_000, "radiusMeters"); }
        private int resultLimit() { return bounded(limit, 10, 20, "limit"); }
    }

    record Match<T>(T item, double exactMeters, long id) {
        long distanceMeters() { return Math.round(exactMeters); }
    }

    static <T> List<Match<T>> find(List<T> items, Query query, Function<T, Point> point, ToLongFunction<T> id) {
        if (query == null || query.center() == null || !query.center().valid()) {
            throw badRequest("center must contain valid WGS84 latitude and longitude.");
        }
        int radius = query.radius();
        int limit = query.resultLimit();
        return items.stream()
                .map(item -> new Match<>(item, query.center().distanceTo(point.apply(item)), id.applyAsLong(item)))
                .filter(match -> match.exactMeters() <= radius)
                .sorted(Comparator.comparingLong(Match<T>::distanceMeters).thenComparingLong(Match<T>::id))
                .limit(limit).toList();
    }

    private static int bounded(Integer value, int defaultValue, int max, String name) {
        if (value == null) return defaultValue;
        if (value < 1 || value > max) throw badRequest(name + " is out of range.");
        return value;
    }

    static ResponseStatusException badRequest(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }
}
