package dev.smartparking.payment;

import java.util.List;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/payments")
class PaymentController {
    record Request(Long bookingId, String outcome) {}
    private final BookingAuthority authority;
    private final PaymentRepository payments;

    PaymentController(BookingAuthority authority, PaymentRepository payments) {
        this.authority = authority;
        this.payments = payments;
    }

    @PostMapping
    ResponseEntity<Payment> record(@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String bearer,
                                   @RequestBody Request request) {
        long userId = authority.userId(bearer);
        if (request == null || request.bookingId() == null || request.bookingId() <= 0
                || !("SUCCEEDED".equals(request.outcome()) || "FAILED".equals(request.outcome())))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A booking ID and test outcome are required.");
        var existing = payments.findByBooking(request.bookingId(), userId);
        if (existing.isPresent()) return ResponseEntity.ok(existing.get());
        var hold = authority.ownedHold(request.bookingId(), bearer);
        var receipt = payments.record(hold, userId, Payment.Outcome.valueOf(request.outcome()));
        return ResponseEntity.status(receipt.created() ? HttpStatus.CREATED : HttpStatus.OK).body(receipt.payment());
    }

    @GetMapping
    List<Payment> list(@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String bearer) {
        return payments.list(authority.userId(bearer));
    }

    @GetMapping("/{id}")
    Payment get(@PathVariable long id, @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String bearer) {
        return payments.find(id, authority.userId(bearer)).orElseThrow(PaymentController::notFound);
    }

    @GetMapping("/booking/{id}")
    Payment byBooking(@PathVariable long id, @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String bearer) {
        return payments.findByBooking(id, authority.userId(bearer)).orElseThrow(PaymentController::notFound);
    }

    private static ResponseStatusException notFound() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "Payment not found.");
    }
}
