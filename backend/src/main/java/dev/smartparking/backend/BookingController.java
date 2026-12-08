package dev.smartparking.backend;

import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.HashSet;
import java.util.List;

import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpHeaders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/bookings")
class BookingController {
    public record CreateBooking(Long spaceId, String startAt, String endAt) {}
    public record TestPayment(String outcome) {}
    public record AvailabilityRequest(List<Long> spaceIds, String startAt, String endAt) {}
    public record Availability(List<Long> availableSpaceIds) {}

    private final BookingRepository bookings;
    private final ParkingCatalogClient catalog;
    private final PaymentServiceClient payments;

    BookingController(BookingRepository bookings, ParkingCatalogClient catalog, PaymentServiceClient payments) {
        this.bookings = bookings;
        this.catalog = catalog;
        this.payments = payments;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    Booking create(@AuthenticationPrincipal Long userId, @RequestBody CreateBooking request) {
        if (request == null || request.spaceId() == null || request.spaceId() < 1) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "spaceId must be a positive integer.");
        }
        OffsetDateTime start = timestamp(request.startAt(), "startAt");
        OffsetDateTime end = timestamp(request.endAt(), "endAt");
        if (!end.isAfter(start)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "endAt must be later than startAt.");
        }
        catalog.requireSpace(request.spaceId());
        return bookings.create(request.spaceId(), userId, start, end);
    }

    @PostMapping("/availability")
    Availability availability(@RequestBody AvailabilityRequest request) {
        if (request == null || request.spaceIds() == null || request.spaceIds().size() > 200
                || request.spaceIds().stream().anyMatch(id -> id == null || id < 1)
                || new HashSet<>(request.spaceIds()).size() != request.spaceIds().size()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Supply up to 200 distinct positive space IDs.");
        }
        var start = timestamp(request.startAt(), "startAt");
        var end = timestamp(request.endAt(), "endAt");
        if (!end.isAfter(start)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "endAt must be later than startAt.");
        }
        return new Availability(bookings.available(request.spaceIds(), start, end));
    }

    @GetMapping
    List<Booking> list(@AuthenticationPrincipal Long userId) {
        return bookings.findByUser(userId);
    }

    @GetMapping("/{id}")
    Booking get(@AuthenticationPrincipal Long userId, @PathVariable long id) {
        return bookings.findById(id, userId).orElseThrow(() ->
                new ResponseStatusException(HttpStatus.NOT_FOUND, "Booking not found."));
    }

    @PostMapping("/{id}/pay")
    Booking pay(@AuthenticationPrincipal Long userId, @PathVariable long id,
            @RequestBody TestPayment request, @RequestHeader(HttpHeaders.AUTHORIZATION) String authorization) {
        if (request == null || !("SUCCEEDED".equals(request.outcome()) || "FAILED".equals(request.outcome())))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Supply SUCCEEDED or FAILED.");
        var requested = PaymentServiceClient.Outcome.valueOf(request.outcome());
        var hold = get(userId, id);
        if (!"PENDING_PAYMENT".equals(hold.status())) return hold;
        PaymentServiceClient.Outcome outcome;
        try {
            // Payment stores a unique, immutable decision per booking. Retrying recovers a lost response.
            outcome = payments.record(hold, userId, requested, authorization);
        } catch (ResponseStatusException ex) {
            if (ex.getStatusCode() != HttpStatus.CONFLICT) throw ex;
            var latest = get(userId, id);
            if (!"PENDING_PAYMENT".equals(latest.status())) return latest;
            throw ex;
        }
        try {
            return outcome == PaymentServiceClient.Outcome.SUCCEEDED
                    ? bookings.confirm(id, userId) : bookings.decline(id, userId);
        } catch (DataAccessException ex) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "Booking finalization unavailable. Retry payment for this booking.", ex);
        }
    }

    @PostMapping("/{id}/confirm")
    Booking confirm(@AuthenticationPrincipal Long userId, @PathVariable long id,
            @RequestHeader(HttpHeaders.AUTHORIZATION) String authorization) {
        return applyRecorded(userId, id, authorization, PaymentServiceClient.Outcome.SUCCEEDED);
    }

    @PostMapping("/{id}/cancel")
    Booking cancel(@AuthenticationPrincipal Long userId, @PathVariable long id) {
        return requireStatus(bookings.cancel(id, userId), "CANCELLED");
    }

    @PostMapping("/{id}/decline")
    Booking decline(@AuthenticationPrincipal Long userId, @PathVariable long id,
            @RequestHeader(HttpHeaders.AUTHORIZATION) String authorization) {
        return applyRecorded(userId, id, authorization, PaymentServiceClient.Outcome.FAILED);
    }

    private Booking applyRecorded(long userId, long id, String authorization, PaymentServiceClient.Outcome expected) {
        var hold = get(userId, id);
        boolean success = expected == PaymentServiceClient.Outcome.SUCCEEDED;
        String target = success ? "CONFIRMED" : "REJECTED";
        if (!"PENDING_PAYMENT".equals(hold.status())) return requireStatus(hold, target);
        if (payments.recorded(hold, userId, authorization).orElse(null) != expected)
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Matching recorded payment required.");
        return requireStatus(success ? bookings.confirm(id, userId) : bookings.decline(id, userId), target);
    }

    private static Booking requireStatus(Booking booking, String target) {
        if (target.equals(booking.status())) return booking;
        throw new ResponseStatusException(HttpStatus.CONFLICT, "Booking status is " + booking.status() + ".");
    }

    private static OffsetDateTime timestamp(String value, String field) {
        if (value != null) {
            try {
                // Match the precision of PostgreSQL timestamptz before comparing the endpoints.
                return OffsetDateTime.parse(value).truncatedTo(ChronoUnit.MICROS);
            } catch (DateTimeParseException ignored) {
                // Report one validation message for both a missing and an invalid timestamp.
            }
        }
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST, field + " must be an ISO 8601 timestamp with an offset.");
    }
}
