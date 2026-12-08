package dev.smartparking.recommendation;

import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.server.ResponseStatusException;

import static dev.smartparking.recommendation.RecommendationModels.*;

@Component
class ParkingData {
    private final RestClient catalog;
    private final RestClient booking;
    private final RestClient occupancy;

    ParkingData(@Value("${parking.service.url}") URI parkingUrl,
                @Value("${booking.service.url}") URI bookingUrl,
                @Value("${occupancy.service.url}") URI occupancyUrl) {
        var client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
        var factory = new JdkClientHttpRequestFactory(client);
        factory.setReadTimeout(Duration.ofSeconds(3));
        catalog = RestClient.builder().baseUrl(parkingUrl).requestFactory(factory).build();
        booking = RestClient.builder().baseUrl(bookingUrl).requestFactory(factory).build();
        occupancy = RestClient.builder().baseUrl(occupancyUrl).requestFactory(factory).build();
    }

    List<Lot> nearby(Nearby request) {
        try {
            var lots = catalog.post().uri("/api/parkings/nearby").contentType(MediaType.APPLICATION_JSON)
                    .body(request).retrieve().body(Lot[].class);
            if (lots == null || lots.length > request.limit() || Arrays.stream(lots).anyMatch(lot -> lot == null)) {
                throw unavailable("Parking catalog unavailable.");
            }
            return List.of(lots);
        } catch (RestClientException ex) {
            // The response or exception body can include request fields. Return only a generic message.
            throw unavailable("Parking catalog unavailable.");
        }
    }

    List<CatalogSpace> spaces(long parkingId) {
        try {
            var spaces = catalog.get().uri("/api/parkings/{id}/spaces", parkingId).retrieve().body(CatalogSpace[].class);
            if (spaces == null || Arrays.stream(spaces).anyMatch(space -> space == null || space.id() <= 0)) {
                throw unavailable("Parking catalog unavailable.");
            }
            return List.of(spaces);
        } catch (RestClientException ex) {
            throw unavailable("Parking catalog unavailable.");
        }
    }

    Set<Long> available(AvailabilityRequest request, String bearer) {
        try {
            var result = booking.post().uri("/api/bookings/availability").header(HttpHeaders.AUTHORIZATION, bearer)
                    .contentType(MediaType.APPLICATION_JSON).body(request).retrieve().body(Availability.class);
            if (result == null || result.availableSpaceIds() == null
                    || result.availableSpaceIds().stream().anyMatch(id -> id == null || id <= 0)) {
                throw unavailable("Booking availability unavailable.");
            }
            return Set.copyOf(result.availableSpaceIds());
        } catch (HttpClientErrorException.Unauthorized ex) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "An active session is required.");
        } catch (RestClientException ex) {
            throw unavailable("Booking availability unavailable.");
        }
    }

    Map<Long, Observation> occupancy(long parkingId) {
        try {
            var result = occupancy.get().uri("/api/occupancy/parkings/{id}", parkingId)
                    .retrieve().body(Occupancy.class);
            if (result == null || result.spaces() == null) return Map.of();
            return result.spaces().stream()
                    .filter(observation -> observation != null && observation.spaceId() > 0)
                    .collect(Collectors.toMap(Observation::spaceId, Function.identity(), (first, second) -> first));
        } catch (RestClientException ex) {
            return Map.of();
        }
    }

    private static ResponseStatusException unavailable(String reason) {
        return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, reason);
    }
}
