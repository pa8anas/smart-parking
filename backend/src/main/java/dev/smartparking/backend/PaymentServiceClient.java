package dev.smartparking.backend;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Optional;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

@Component
class PaymentServiceClient {
    enum Outcome { SUCCEEDED, FAILED }
    private record Attempt(long bookingId, Outcome outcome) {}
    private record Receipt(long id, long bookingId, long userId, int amountCents, Outcome outcome, String createdAt) {}

    private final URI paymentBase;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
    private final JsonMapper json = new JsonMapper();

    PaymentServiceClient(@Value("${payment.service.url}") URI paymentBase) {
        this.paymentBase = paymentBase;
    }

    Outcome record(Booking booking, long userId, Outcome outcome, String authorization) {
        var body = json.writeValueAsString(new Attempt(booking.id(), outcome));
        var response = send(request("/api/payments", authorization)
                .header(HttpHeaders.CONTENT_TYPE, "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build());
        if (response.statusCode() == 409)
            throw new ResponseStatusException(HttpStatus.CONFLICT, "The hold is no longer available for payment.");
        return verifiedOutcome(response, booking, userId);
    }

    Optional<Outcome> recorded(Booking booking, long userId, String authorization) {
        var response = send(request("/api/payments/booking/" + booking.id(), authorization).GET().build());
        if (response.statusCode() == 404) return Optional.empty();
        return Optional.of(verifiedOutcome(response, booking, userId));
    }

    private Outcome verifiedOutcome(HttpResponse<String> response, Booking booking, long userId) {
        if (response.statusCode() == 401)
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "The session is no longer active.");
        if (response.statusCode() != 200 && response.statusCode() != 201)
            throw unavailable(null);

        try {
            var receipt = json.readValue(response.body(), Receipt.class);
            if (receipt == null || receipt.id() <= 0 || receipt.bookingId() != booking.id()
                    || receipt.userId() != userId || receipt.amountCents() != booking.amountCents()
                    || receipt.outcome() == null) throw unavailable(null);
            return receipt.outcome();
        } catch (JacksonException ex) {
            throw unavailable(ex);
        }
    }

    private HttpRequest.Builder request(String path, String authorization) {
        return HttpRequest.newBuilder(paymentBase.resolve(path)).header(HttpHeaders.AUTHORIZATION, authorization)
                .timeout(Duration.ofSeconds(5));
    }

    private HttpResponse<String> send(HttpRequest request) {
        try {
            return http.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw unavailable(ex);
        } catch (IOException ex) {
            throw unavailable(ex);
        }
    }

    private static ResponseStatusException unavailable(Exception cause) {
        return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                "Payment outcome could not be verified. Retry payment on this booking.", cause);
    }
}
