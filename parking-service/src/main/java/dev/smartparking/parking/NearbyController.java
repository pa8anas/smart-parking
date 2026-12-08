package dev.smartparking.parking;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api")
class NearbyController {
    record NearbyParking(long id, String name, String address, String city, double latitude,
                         double longitude, long distanceMeters) {}
    record StreetSpot(long id, String label, double latitude, double longitude, String state,
                      Instant measuredAt, String source, boolean simulated) {}
    record StreetZone(long id, String name, String address, String city, double latitude, double longitude,
                      long distanceMeters, List<Nearby.Point> geometry, StreetCatalog.Schedule schedule,
                      List<String> restrictions, boolean permitted, boolean demo, List<StreetSpot> spaces) {}

    private final ParkingCatalog catalog;
    private final StreetCatalog streets;
    private final StreetOccupancy occupancy;

    NearbyController(ParkingCatalog catalog, StreetCatalog streets, StreetOccupancy occupancy) {
        this.catalog = catalog;
        this.streets = streets;
        this.occupancy = occupancy;
    }

    @PostMapping("/parkings/nearby")
    List<NearbyParking> nearby(@RequestBody Nearby.Query query) {
        return Nearby.find(catalog.search(""), query,
                lot -> new Nearby.Point(lot.latitude(), lot.longitude()), ParkingCatalog.Parking::id)
                .stream().map(match -> {
                    var lot = match.item();
                    return new NearbyParking(lot.id(), lot.name(), lot.address(), lot.city(),
                            lot.latitude(), lot.longitude(), match.distanceMeters());
                }).toList();
    }

    @PostMapping("/street-zones/nearby")
    List<StreetZone> street(@RequestBody Nearby.Query query) {
        var at = timestamp(query == null ? null : query.at());
        return Nearby.find(streets.zones(), query, StreetCatalog.Zone::center, StreetCatalog.Zone::id)
                .stream().map(match -> {
                    var zone = match.item();
                    return new StreetZone(zone.id(), zone.name(), zone.address(), zone.city(),
                            zone.center().latitude(), zone.center().longitude(), match.distanceMeters(),
                            zone.geometry(), zone.schedule(), zone.restrictions(), zone.schedule().permits(at),
                            true, zone.spaces().stream().map(this::observed).toList());
                }).toList();
    }

    @GetMapping("/street-spaces/{id}")
    ParkingCatalog.Space streetSpace(@PathVariable long id) {
        if (id <= 0) throw Nearby.badRequest("ID must be a positive integer.");
        return streets.lookup(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Street space not found."));
    }

    private StreetSpot observed(StreetCatalog.Spot spot) {
        var reading = occupancy.current(spot.id());
        return new StreetSpot(spot.id(), spot.label(), spot.point().latitude(), spot.point().longitude(),
                reading.state(), reading.measuredAt(), reading.source(), "simulator".equals(reading.source()));
    }

    private static OffsetDateTime timestamp(String value) {
        if (value != null) {
            try {
                return OffsetDateTime.parse(value);
            } catch (DateTimeParseException invalid) {
                // Respond with a fixed validation error, omitting request values.
            }
        }
        throw Nearby.badRequest("at must be an ISO 8601 timestamp with an offset.");
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    Map<String, String> unreadable() { return Map.of("message", "Invalid JSON search request."); }

    @ExceptionHandler(ResponseStatusException.class)
    ResponseEntity<Map<String, String>> apiError(ResponseStatusException error) {
        return ResponseEntity.status(error.getStatusCode()).body(Map.of("message", error.getReason()));
    }
}
