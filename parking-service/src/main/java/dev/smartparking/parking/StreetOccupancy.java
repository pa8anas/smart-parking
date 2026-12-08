package dev.smartparking.parking;

import java.net.http.HttpClient;
import java.time.Duration;
import java.time.Instant;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

@Component
class StreetOccupancy {
    record Reading(long spaceId, String state, Instant measuredAt, String source) {
        static Reading unknown(long id) { return new Reading(id, "UNKNOWN", null, null); }
    }

    private final RestClient api;

    StreetOccupancy(@Value("${occupancy.service.url}") String url) {
        var factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(700)).build());
        factory.setReadTimeout(Duration.ofMillis(900));
        api = RestClient.builder().baseUrl(url).requestFactory(factory).build();
    }

    Reading current(long id) {
        try {
            var reading = api.get().uri("/api/occupancy/street-spaces/{id}", id)
                    .retrieve().body(Reading.class);
            if (reading != null && reading.spaceId() == id) return reading;
        } catch (RestClientException unavailable) {
            // A sensor or service outage does not remove catalog geometry or street rules.
        }
        return Reading.unknown(id);
    }
}
