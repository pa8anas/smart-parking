package dev.smartparking.backend;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

@Component
class ParkingCatalogClient {
    private final URI catalogBase;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();

    ParkingCatalogClient(@Value("${parking.service.url}") URI catalogBase) {
        this.catalogBase = catalogBase;
    }

    void requireSpace(long spaceId) {
        HttpRequest request = HttpRequest.newBuilder(catalogBase.resolve("/api/spaces/" + spaceId))
                .timeout(Duration.ofSeconds(5))
                .GET().build();
        int status;
        try {
            status = http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "The parking catalog is unavailable.", ex);
        } catch (IOException ex) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "The parking catalog is unavailable.", ex);
        }
        if (status == 404) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Unknown parking space.");
        }
        if (status != 200) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "The parking catalog is unavailable.");
        }
    }
}
