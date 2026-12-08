package dev.smartparking.occupancy;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/occupancy")
class OccupancyController {
    record Current(long parkingId, int totalSpaces, List<ObservationStore.Latest> spaces) {}
    record Hourly(long parkingId, int totalSpaces, List<ObservationStore.Bucket> buckets) {}

    private final ParkingCatalog catalog;
    private final ObservationStore store;
    private final Clock clock;

    OccupancyController(ParkingCatalog catalog, ObservationStore store, Clock clock) {
        this.catalog = catalog;
        this.store = store;
        this.clock = clock;
    }

    @GetMapping("/parkings/{id}")
    Current current(@PathVariable long id) {
        var spaces = catalog.spaces(id);
        var now = clock.instant();
        var cutoff = now.minus(15, ChronoUnit.MINUTES);
        var latest = store.latest(id, spaces, now);
        var result = new ArrayList<ObservationStore.Latest>(spaces.size());
        for (long space : spaces) result.add(fresh(space, latest.get(space), cutoff));
        return new Current(id, spaces.size(), result);
    }

    @GetMapping("/street-spaces/{id}")
    ObservationStore.Latest street(@PathVariable long id) {
        var space = catalog.streetSpace(id).orElseThrow(() ->
                new ResponseStatusException(HttpStatus.NOT_FOUND, "Unknown street space."));
        var now = clock.instant();
        var reading = store.latest(space.parkingId(), List.of(id), now).get(id);
        return fresh(id, reading, now.minus(15, ChronoUnit.MINUTES));
    }

    private static ObservationStore.Latest fresh(long id, ObservationStore.Latest event, Instant cutoff) {
        if (event == null) return new ObservationStore.Latest(id, "UNKNOWN", null, null);
        if (event.measuredAt().isBefore(cutoff)) {
            return new ObservationStore.Latest(id, "UNKNOWN", event.measuredAt(), event.source());
        }
        return event;
    }

    @GetMapping("/parkings/{id}/hourly")
    Hourly hourly(@PathVariable long id) {
        var spaces = catalog.spaces(id);
        var now = clock.instant();
        var start = now.truncatedTo(ChronoUnit.HOURS).minus(23, ChronoUnit.HOURS);
        var measured = store.buckets(id, spaces, ObservationStore.Period.HOURLY, start, now).stream()
                .collect(Collectors.toMap(ObservationStore.Bucket::bucketStart, Function.identity()));
        var buckets = new ArrayList<ObservationStore.Bucket>(24);
        for (int hour = 0; hour < 24; hour++) {
            var at = start.plus(hour, ChronoUnit.HOURS);
            buckets.add(measured.getOrDefault(at, new ObservationStore.Bucket(at, 0, 0, 0)));
        }
        return new Hourly(id, spaces.size(), buckets);
    }

    @GetMapping(value = "/parkings/{id}/export.csv", produces = "text/csv;charset=UTF-8")
    String export(@PathVariable long id) {
        var spaces = catalog.spaces(id);
        long seconds = clock.instant().getEpochSecond();
        var end = Instant.ofEpochSecond(seconds - Math.floorMod(seconds, 1800L));
        var rows = store.buckets(id, spaces, ObservationStore.Period.HALF_HOURLY, null, end);
        var csv = new StringBuilder("timestamp,parking_id,occupied_spaces,observed_spaces,total_spaces,simulated_spaces\n");
        for (var row : rows) {
            csv.append(row.bucketStart().plus(30, ChronoUnit.MINUTES)).append(',').append(id).append(',')
                    .append(row.occupiedSpaces()).append(',').append(row.observedSpaces()).append(',')
                    .append(spaces.size()).append(',').append(row.simulatedSpaces()).append('\n');
        }
        return csv.toString();
    }
}
