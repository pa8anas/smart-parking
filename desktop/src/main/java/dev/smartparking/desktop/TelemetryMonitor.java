package dev.smartparking.desktop;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.util.Duration;

/** All view and polling state is confined to the JavaFX thread. */
final class TelemetryMonitor {
    private final TelemetryApi api = TelemetryApi.fromEnvironment();
    private final SpaceTray tray;
    private final OccupancyPanel panel;
    private final PauseTransition poll = new PauseTransition(Duration.seconds(2));
    private long generation, forecastGeneration;
    private ParkingApi.Lot selected;
    private TelemetryApi.ForecastInput lastInput;
    private boolean lastSimulated;

    TelemetryMonitor(SpaceTray tray, OccupancyPanel panel) {
        this.tray = tray;
        this.panel = panel;
        poll.setOnFinished(e -> refresh());
    }
    void watch(ParkingApi.Lot lot) {
        poll.stop();
        generation++;
        forecastGeneration++;
        lastInput = null;
        selected = lot;
        tray.setReadings(List.of());
        panel.clear(lot == null ? "Επίλεξε parking." : "Φόρτωση μετρήσεων…");
        if (lot != null) refresh();
    }
    private void refresh() {
        final long request = generation;
        long id = selected.id();
        var current = api.current(id).handleAsync((data, error) -> {
            if (generation != request) return null;
            if (error != null || data.parkingId() != id) {
                tray.setReadings(List.of());
                panel.updateCurrent(null);
                clearForecast("Μη διαθέσιμη");
            } else {
                tray.setReadings(data.spaces());
                panel.updateCurrent(data);
                updateForecast(data);
            }
            return null;
        }, Platform::runLater);
        var history = api.hourly(id).handleAsync((data, error) -> {
            if (generation != request) return null;
            if (error != null || data.parkingId() != id) panel.unavailable("Οι ωριαίες μετρήσεις είναι μη διαθέσιμες.");
            else panel.show(data);
            return null;
        }, Platform::runLater);
        CompletableFuture.allOf(current, history).whenCompleteAsync((done, error) -> {
            if (generation == request) poll.playFromStart();
        }, Platform::runLater);
    }
    private void clearForecast(String reason) {
        lastInput = null;
        forecastGeneration++;
        panel.setForecast(reason, "");
    }
    private void updateForecast(TelemetryApi.Current data) {
        var rate = data.fullCoverageRate();
        if (rate.isEmpty()) {
            clearForecast("Χωρίς πλήρη κάλυψη");
            return;
        }
        var input = new TelemetryApi.ForecastInput(Instant.now().truncatedTo(ChronoUnit.MINUTES), rate.getAsDouble());
        boolean simulated = data.spaces().stream().anyMatch(TelemetryApi.Reading::simulated);
        if (input.equals(lastInput) && lastSimulated == simulated) return;
        lastInput = input;
        lastSimulated = simulated;
        panel.setForecast("Υπολογισμός…", "");
        long request = ++forecastGeneration;
        api.forecast(input.timestamp(), input.occupancyRate()).whenCompleteAsync((result, error) -> {
            if (request != forecastGeneration) return;
            if (error != null || result.horizonMinutes() != 30 || !Double.isFinite(result.predictedRate())
                    || result.predictedRate() < 0 || result.predictedRate() > 1) {
                lastInput = null;
                panel.setForecast("Μη διαθέσιμη", "");
            } else {
                panel.setForecast(Math.round(100 * result.predictedRate()) + "%",
                        "Πείραμα Birmingham" + (simulated ? " · προσομοίωση" : ""));
            }
        }, Platform::runLater);
    }
}
