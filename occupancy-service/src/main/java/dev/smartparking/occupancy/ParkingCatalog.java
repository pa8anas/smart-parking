package dev.smartparking.occupancy;

import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.server.ResponseStatusException;

@Component
class ParkingCatalog {
    record Space(long id, long parkingId, String label) {}

    private final RestClient client;

    ParkingCatalog(@Value("${parking.service.url}") URI url) {
        var http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
        var factory = new JdkClientHttpRequestFactory(http);
        factory.setReadTimeout(Duration.ofSeconds(5));
        client = RestClient.builder().baseUrl(url).requestFactory(factory).build();
    }

    Optional<Space> space(long id) {
        return spaceAt("/api/spaces/{id}", id);
    }

    Optional<Space> streetSpace(long id) {
        return spaceAt("/api/street-spaces/{id}", id);
    }

    private Optional<Space> spaceAt(String path, long id) {
        try {
            return Optional.ofNullable(client.get().uri(path, id)
                    .retrieve().body(Space.class));
        } catch (HttpClientErrorException.NotFound e) {
            return Optional.empty();
        }
    }

    List<Long> spaces(long parkingId) {
        try {
            var result = client.get().uri("/api/parkings/{id}/spaces", parkingId).retrieve().body(Space[].class);
            if (result == null) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
            return Arrays.stream(result).map(Space::id).toList();
        } catch (HttpClientErrorException.NotFound e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Unknown parking", e);
        } catch (RestClientException e) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Catalog unavailable", e);
        }
    }
}
