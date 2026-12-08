package dev.smartparking.recommendation;

import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Executors;
import java.util.function.Function;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import static dev.smartparking.recommendation.RecommendationModels.*;

@RestController
class RecommendationController {
    private record ErrorBody(String message) {}
    private final ParkingData data;
    private final DrivingTimes driving;

    RecommendationController(ParkingData data, DrivingTimes driving) {
        this.data = data;
        this.driving = driving;
    }

    @PostMapping("/api/recommendations")
    ResponseEntity<Response> search(@RequestBody Request query,
                                    @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String bearer) {
        if (bearer == null || !bearer.startsWith("Bearer ") || bearer.substring(7).isBlank()) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "An active session is required.");
        }
        if (query == null || (query.origin() == null && query.destination() == null)) {
            throw badRequest("Supply an origin or a destination.");
        }
        validate(query.origin());
        validate(query.destination());
        if (query.startAt() == null || query.endAt() == null) throw badRequest("Supply arrival and departure.");
        var start = query.startAt().truncatedTo(ChronoUnit.MICROS);
        var end = query.endAt().truncatedTo(ChronoUnit.MICROS);
        if (!end.isAfter(start)) throw badRequest("Departure must be after arrival.");

        var center = query.destination() != null ? query.destination() : query.origin();
        var nearby = new Nearby(center, bounded(query.radiusMeters(), 3000, 50000), bounded(query.limit(), 10, 20));
        var lots = data.nearby(nearby);
        var catalog = parallel(lots, lot -> data.spaces(lot.id()));
        var ids = catalog.stream().flatMap(List::stream).map(CatalogSpace::id).distinct().toList();
        if (ids.size() > 200) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Parking catalog exceeded the batch limit.");
        }
        var available = data.available(new AvailabilityRequest(ids, start, end), bearer);
        var estimates = driving.estimate(query.origin(), lots);
        var readings = parallel(lots, lot -> data.occupancy(lot.id()));

        var results = new ArrayList<Parking>(lots.size());
        for (int i = 0; i < lots.size(); i++) {
            var lot = lots.get(i);
            var observations = readings.get(i);
            var spaces = catalog.get(i).stream().map(space -> display(space, available.contains(space.id()),
                    observations.get(space.id()))).toList();
            results.add(new Parking(lot.id(), lot.name(), lot.address(), lot.city(), lot.latitude(), lot.longitude(),
                    lot.distanceMeters(), estimates.seconds().get(i), spaces));
        }
        var byDistance = Comparator.comparingLong(Parking::distanceMeters).thenComparingLong(Parking::id);
        boolean byTime = query.destination() == null && estimates.routing() == Routing.AVAILABLE;
        results.sort(byTime ? Comparator.comparingInt(Parking::drivingSeconds).thenComparing(byDistance) : byDistance);
        var response = new Response(byTime ? Ranking.DRIVING_TIME : Ranking.DISTANCE, estimates.routing(), results);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(response);
    }

    private static Space display(CatalogSpace space, boolean available, Observation reading) {
        if (reading == null) return new Space(space.id(), space.label(), available, "UNKNOWN", null, null);
        var state = "FREE".equals(reading.state()) || "OCCUPIED".equals(reading.state()) ? reading.state() : "UNKNOWN";
        return new Space(space.id(), space.label(), available, state, reading.measuredAt(), reading.source());
    }

    private static <A, B> List<B> parallel(List<A> inputs, Function<A, B> lookup) {
        if (inputs.isEmpty()) return List.of();
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var requests = inputs.stream().map(input -> CompletableFuture.supplyAsync(() -> lookup.apply(input), executor))
                    .toList();
            return requests.stream().map(CompletableFuture::join).toList();
        } catch (CompletionException ex) {
            if (ex.getCause() instanceof ResponseStatusException error) throw error;
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Parking data unavailable.");
        }
    }

    private static int bounded(Integer value, int defaultValue, int maximum) {
        if (value == null) return defaultValue;
        if (value < 1 || value > maximum) throw badRequest("Search radius or result limit is out of range.");
        return value;
    }

    private static void validate(Point point) {
        if (point == null) return;
        if (point.latitude() == null || !Double.isFinite(point.latitude()) || Math.abs(point.latitude()) > 90
                || point.longitude() == null || !Double.isFinite(point.longitude()) || Math.abs(point.longitude()) > 180) {
            throw badRequest("Invalid WGS84 point.");
        }
    }

    private static ResponseStatusException badRequest(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }

    @ExceptionHandler(ResponseStatusException.class)
    ResponseEntity<ErrorBody> failure(ResponseStatusException ex) {
        return ResponseEntity.status(ex.getStatusCode()).cacheControl(CacheControl.noStore())
                .body(new ErrorBody(ex.getReason()));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<ErrorBody> malformedBody() {
        return failure(badRequest("Invalid JSON request or field value."));
    }
}
