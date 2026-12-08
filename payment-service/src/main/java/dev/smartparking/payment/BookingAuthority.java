package dev.smartparking.payment;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.net.http.HttpClient;
import java.time.Duration;
import java.time.OffsetDateTime;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.server.ResponseStatusException;

@Component
final class BookingAuthority {
    @JsonIgnoreProperties(ignoreUnknown = true)
    private record Identity(boolean active, long userId) {}
    @JsonIgnoreProperties(ignoreUnknown = true)
    record Hold(long id, String status, OffsetDateTime expiresAt, int amountCents) {}

    private final RestClient auth;
    private final RestClient bookings;

    BookingAuthority(@Value("${auth.service.url}") String authUrl, @Value("${booking.service.url}") String bookingUrl) {
        var client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
        var requests = new JdkClientHttpRequestFactory(client);
        requests.setReadTimeout(Duration.ofSeconds(4));
        auth = RestClient.builder().baseUrl(authUrl).requestFactory(requests).build();
        bookings = RestClient.builder().baseUrl(bookingUrl).requestFactory(requests).build();
    }

    long userId(String authorization) {
        if (authorization == null || !authorization.startsWith("Bearer ") || authorization.substring(7).isBlank())
            throw unauthorized();
        Identity identity;
        try {
            identity = auth.get().uri("/api/auth/introspect").header(HttpHeaders.AUTHORIZATION, authorization)
                    .retrieve().body(Identity.class);
        } catch (HttpClientErrorException.Unauthorized e) {
            throw unauthorized();
        } catch (RestClientException e) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Session verification unavailable.", e);
        }
        if (identity == null || !identity.active() || identity.userId() <= 0) throw unauthorized();
        return identity.userId();
    }

    Hold ownedHold(long bookingId, String authorization) {
        Hold hold;
        try {
            hold = bookings.get().uri("/api/bookings/{id}", bookingId).header(HttpHeaders.AUTHORIZATION, authorization)
                    .retrieve().body(Hold.class);
        } catch (HttpClientErrorException.Unauthorized e) {
            throw unauthorized();
        } catch (HttpClientErrorException.NotFound e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Booking not found.");
        } catch (RestClientException e) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Booking verification unavailable.", e);
        }
        if (hold == null || hold.id() != bookingId || hold.amountCents() != 200 || hold.status() == null
                || ("PENDING_PAYMENT".equals(hold.status()) && hold.expiresAt() == null)) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Invalid booking response.");
        }
        return hold;
    }

    private static ResponseStatusException unauthorized() {
        return new ResponseStatusException(HttpStatus.UNAUTHORIZED, "A valid session is required.");
    }
}
