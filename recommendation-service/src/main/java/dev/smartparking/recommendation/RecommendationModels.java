package dev.smartparking.recommendation;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;

final class RecommendationModels {
    private RecommendationModels() {}

    record Point(Double latitude, Double longitude) {
        @Override
        public String toString() {
            return "[location withheld]";
        }
    }
    record Request(Point origin, Point destination, Integer radiusMeters, Integer limit,
                   OffsetDateTime startAt, OffsetDateTime endAt) {}
    record Nearby(Point center, int radiusMeters, int limit) {}
    record Lot(long id, String name, String address, String city,
               double latitude, double longitude, long distanceMeters) {}
    @JsonIgnoreProperties(ignoreUnknown = true)
    record CatalogSpace(long id, String label) {}
    record AvailabilityRequest(List<Long> spaceIds, OffsetDateTime startAt, OffsetDateTime endAt) {}
    record Availability(List<Long> availableSpaceIds) {}
    record Observation(long spaceId, String state, Instant measuredAt, String source) {}
    @JsonIgnoreProperties(ignoreUnknown = true)
    record Occupancy(List<Observation> spaces) {}
    record Space(long id, String label, boolean available, String state, Instant measuredAt, String source) {}
    record Parking(long id, String name, String address, String city, double latitude, double longitude,
                   long distanceMeters, Integer drivingSeconds, List<Space> spaces) {}
    enum Ranking { DISTANCE, DRIVING_TIME }
    enum Routing { AVAILABLE, UNAVAILABLE, NOT_REQUESTED }
    record Response(Ranking ranking, Routing routing, List<Parking> parkings) {}
}
