package dev.smartparking.recommendation;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

import static dev.smartparking.recommendation.RecommendationModels.*;

@Component
class DrivingTimes {
    record Estimates(Routing routing, List<Integer> seconds) {}

    private static final Duration TIMEOUT = Duration.ofMillis(1500);
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofMillis(800)).build();
    private final JsonMapper json = new JsonMapper();
    private final URI base;

    DrivingTimes(@Value("${osrm.base.url}") String configured) {
        if (configured.isBlank()) {
            base = null;
            return;
        }
        var url = URI.create(configured);
        if (!("http".equals(url.getScheme()) || "https".equals(url.getScheme())) || url.getHost() == null
                || url.getUserInfo() != null || url.getRawQuery() != null || url.getRawFragment() != null) {
            throw new IllegalArgumentException("OSRM_BASE_URL must identify a trusted HTTP routing service.");
        }
        base = URI.create(configured.endsWith("/") ? configured : configured + "/");
    }

    Estimates estimate(Point origin, List<Lot> lots) {
        var unknown = Collections.<Integer>nCopies(lots.size(), null);
        if (origin == null) return new Estimates(Routing.NOT_REQUESTED, unknown);
        var unavailable = new Estimates(Routing.UNAVAILABLE, unknown);
        if (base == null) return unavailable;
        if (lots.isEmpty()) return new Estimates(Routing.NOT_REQUESTED, unknown);
        try {
            var locations = new StringBuilder().append(origin.longitude()).append(',').append(origin.latitude());
            for (var lot : lots) {
                locations.append(';').append(lot.longitude()).append(',').append(lot.latitude());
            }
            var targets = IntStream.rangeClosed(1, lots.size()).mapToObj(Integer::toString)
                    .collect(Collectors.joining(";"));
            var endpoint = base.resolve("table/v1/driving/" + locations
                    + "?sources=0&destinations=" + targets + "&annotations=duration");
            var request = HttpRequest.newBuilder(endpoint).timeout(TIMEOUT).GET().build();
            var pending = http.sendAsync(request, HttpResponse.BodyHandlers.ofString());
            HttpResponse<String> reply;
            try {
                reply = pending.get(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
            } finally {
                if (!pending.isDone()) pending.cancel(true);
            }
            if (reply.statusCode() != 200) return unavailable;
            var table = json.readTree(reply.body());
            if (table == null || !"Ok".equals(table.path("code").asString())) return unavailable;
            var durations = table.path("durations").path(0);
            if (!durations.isArray() || durations.size() != lots.size()) return unavailable;

            var seconds = new ArrayList<Integer>(lots.size());
            for (var value : durations) {
                double number = value.isNumber() ? value.doubleValue() : Double.NaN;
                seconds.add(Double.isFinite(number) && number >= 0 && number <= Integer.MAX_VALUE
                        ? (int) Math.round(number) : null);
            }
            return new Estimates(seconds.contains(null) ? Routing.UNAVAILABLE : Routing.AVAILABLE, seconds);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return unavailable;
        } catch (ExecutionException | TimeoutException | JacksonException | IllegalArgumentException ex) {
            // OSRM embeds driver coordinates in the table URI. Do not log the request, response or exception.
            return unavailable;
        }
    }
}
