package dev.smartparking.desktop;

import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.List;
import javafx.geometry.HPos;
import javafx.geometry.VPos;
import javafx.scene.AccessibleRole;
import javafx.scene.canvas.Canvas;
import javafx.scene.control.Label;
import javafx.scene.layout.*;
import javafx.scene.paint.Color;
import javafx.scene.text.Font;
import javafx.scene.text.TextAlignment;

/** Hourly percentages use only spaces observed during that hour. */
final class OccupancyPanel extends GridPane {
    private static final DateTimeFormatter HOUR = DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneId.systemDefault());
    private static final DateTimeFormatter MEASUREMENT =
            DateTimeFormatter.ofPattern("dd/MM HH:mm").withZone(ZoneId.systemDefault());
    private final Label latest = Ui.label("", "analytics-value");
    private final Label coverage = Ui.label("", "analytics-value");
    private final Label forecast = Ui.label("", "analytics-value");
    private final Label source = Ui.label("", "analytics-source");
    private final Label reading = Ui.label("", "analytics-reading");
    private final Label model = Ui.label("", "analytics-model");
    private final HourPlot chart = new HourPlot();
    private final VBox chartDetails = new VBox(2, chart, reading);
    private final VBox metrics = new VBox(4, metric("Τελευταία μέτρηση", latest), metric("Κάλυψη", coverage),
            metric("Πρόβλεψη 30′", forecast), source, model);
    private List<TelemetryApi.Bucket> buckets = List.of();
    private int totalSpaces, inspected = -1;

    OccupancyPanel() {
        getStyleClass().add("occupancy-panel");
        setMinWidth(0);
        setHgap(12);
        setVgap(6);
        latest.setId("latestMeasurement");
        coverage.setId("occupancyCoverage");
        reading.setId("hourlyReading");
        source.setId("telemetrySource");
        forecast.setId("occupancyForecast");
        for (var line : List.of(latest, coverage, forecast, source, reading, model)) line.setMinHeight(USE_PREF_SIZE);
        metrics.setMinHeight(USE_PREF_SIZE);
        metrics.setMinWidth(0);
        reading.setMinWidth(0);
        chartDetails.setMinWidth(0);
        setMinHeight(USE_PREF_SIZE);
        for (var optional : List.of(source, model)) {
            optional.managedProperty().bind(optional.textProperty().isNotEmpty());
            optional.visibleProperty().bind(optional.managedProperty());
        }
        setCompact(false);
        clear("Επίλεξε parking.");
    }

    void setCompact(boolean compact) {
        chart.setPrefHeight(compact ? 68 : 84);
        getChildren().clear();
        getColumnConstraints().clear();
        var full = new ColumnConstraints();
        full.setMinWidth(0);
        full.setHgrow(Priority.ALWAYS);
        getColumnConstraints().add(full);
        if (compact) {
            full.setPercentWidth(49);
            var right = new ColumnConstraints();
            right.setPercentWidth(51);
            getColumnConstraints().add(right);
            add(metrics, 0, 0);
            add(chartDetails, 1, 0);
        } else {
            add(chartDetails, 0, 0);
            add(metrics, 0, 1);
        }
        GridPane.setValignment(metrics, VPos.CENTER);
        GridPane.setHalignment(chartDetails, HPos.CENTER);
    }

    void clear(String message) {
        unavailable(message);
        updateCurrent(null);
        setForecast("—", "");
    }
    void unavailable(String message) {
        inspected = -1;
        buckets = List.of();
        reading.setText(message);
        chart.setAccessibleText(message);
        chart.redraw();
    }

    void updateCurrent(TelemetryApi.Current current) {
        if (current == null) {
            latest.setText("Μη διαθέσιμη");
            coverage.setText("—");
            source.setText("");
            return;
        }
        var recent = current.spaces().stream()
                .filter(reading -> reading.known() && reading.measuredAt() != null)
                .toList();
        var newest = recent.stream().max(Comparator.comparing(TelemetryApi.Reading::measuredAt));
        latest.setText(newest.map(reading -> MEASUREMENT.format(reading.measuredAt())).orElse("Καμία πρόσφατη"));
        coverage.setText(recent.size() + "/" + current.totalSpaces() + " θέσεις");
        long simulated = recent.stream().filter(TelemetryApi.Reading::simulated).count();
        if (recent.isEmpty()) source.setText("");
        else if (simulated == recent.size()) source.setText("Πηγή · Προσομοίωση");
        else {
            var sensors = recent.stream().filter(reading -> !reading.simulated())
                    .map(TelemetryApi.Reading::source).filter(name -> name != null && !name.isBlank()).distinct().toList();
            String real = sensors.size() == 1 ? sensors.getFirst() : "Αισθητήρες";
            source.setText("Πηγή · " + real + (simulated > 0 ? " και προσομοίωση" : ""));
        }
    }

    void show(TelemetryApi.Hourly hourly) {
        totalSpaces = hourly.totalSpaces();
        buckets = hourly.buckets();
        inspect(inspected);
    }
    void setForecast(String value, String provenance) {
        forecast.setText(value);
        model.setText(provenance);
    }

    private static HBox metric(String title, Label value) {
        var label = Ui.label(title, "analytics-label");
        var spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        var row = new HBox(6, label, spacer, value);
        row.getStyleClass().add("analytics-metric");
        return row;
    }

    private void inspect(int index) {
        inspected = index;
        if (!buckets.isEmpty()) {
            var current = buckets.get(index >= 0 ? Math.min(index, buckets.size()-1) : buckets.size()-1);
            var rate = current.rate();
            String value = rate.isPresent() ? Math.round(100 * rate.getAsDouble()) + "%" : "Χωρίς μετρήσεις";
            String info = "Ώρα " + HOUR.format(current.bucketStart()) + " · " + value;
            if (rate.isPresent()) {
                info += " · " + current.observedSpaces() + "/" + totalSpaces + " θέσεις";
                if (current.simulatedSpaces() > 0)
                    info += current.simulatedSpaces() == current.observedSpaces()
                            ? " · Προσομοίωση" : " · Μερική προσομοίωση";
            }
            reading.setText(info);
        } else {
            reading.setText("Χωρίς ωριαίες μετρήσεις");
        }
        chart.setAccessibleText("Πληρότητα ανά ώρα. " + reading.getText() + ". " + source.getText());
        chart.redraw();
    }

    /** Discrete columns leave unobserved hours empty. A measured zero has a visible baseline mark. */
    private final class HourPlot extends Region {
        private static final double LEFT = 32, RIGHT = 4, TOP = 9, BOTTOM = 22;
        private final Canvas canvas = new Canvas();
        HourPlot() {
            setId("occupancyChart");
            getStyleClass().add("occupancy-chart");
            setMinSize(0, 68);
            setPrefHeight(84);
            setMaxHeight(90);
            setAccessibleRole(AccessibleRole.NODE);
            setAccessibleHelp("Χρησιμοποίησε τα βέλη για να διαβάσεις τις μετρήσεις ανά ώρα.");
            setFocusTraversable(true);
            canvas.setManaged(false);
            getChildren().add(canvas);
            setOnMouseMoved(e -> {
                if (!buckets.isEmpty()) {
                    var fraction = (e.getX() - LEFT) / Math.max(1, getWidth() - LEFT - RIGHT);
                    inspect(Math.clamp((int)(fraction * buckets.size()), 0, buckets.size()-1));
                }
            });
            setOnMouseExited(e -> { if (!isFocused()) inspect(-1); });
            focusedProperty().addListener((obs, old, focused) -> { if (!focused) inspect(-1); });
            setOnKeyPressed(e -> {
                if (buckets.isEmpty()) return;
                int last = buckets.size()-1, selected = inspected < 0 ? last : inspected;
                switch (e.getCode()) {
                    case LEFT -> inspect(Math.max(0, selected-1));
                    case RIGHT -> inspect(Math.min(last, selected+1));
                    case HOME -> inspect(0);
                    case END -> inspect(last);
                    default -> { return; }
                }
                e.consume();
            });
        }
        @Override protected void layoutChildren() {
            canvas.setWidth(getWidth());
            canvas.setHeight(getHeight());
            redraw();
        }
        private void redraw() {
            var g = canvas.getGraphicsContext2D();
            double width = canvas.getWidth(), height = canvas.getHeight();
            double floor = height - BOTTOM, plotWidth = width - LEFT - RIGHT, plotHeight = floor - TOP;
            if (plotWidth <= 0 || plotHeight <= 0) return;
            g.clearRect(0, 0, width, height);
            g.setFont(Font.font("Segoe UI", 10));
            g.setTextAlign(TextAlignment.RIGHT);
            g.setFill(Color.web("#b9ced8"));
            g.fillText("100%", LEFT-5, TOP+4);
            g.fillText("0%", LEFT-5, floor+3);
            g.setStroke(Color.web("#365367"));
            for (int i=0; i<=2; i++) {
                var y = TOP + i * plotHeight / 2;
                g.strokeLine(LEFT, y, width-RIGHT, y);
            }
            if (buckets.isEmpty()) return;
            double step = plotWidth / buckets.size();
            for (int i=0; i<buckets.size(); i++) {
                var bucket = buckets.get(i);
                var rate = bucket.rate();
                var left = LEFT + step*i;
                if (i == inspected) {
                    g.setFill(Color.web("#b8d2de", .15));
                    g.fillRect(left, TOP, step, plotHeight);
                }
                if (rate.isPresent()) {
                    double bar = Math.max(3, plotHeight * rate.getAsDouble());
                    g.setFill(Color.web(bucket.simulatedSpaces()>0 ? "#f1b76a" : "#51e2ce"));
                    g.fillRoundRect(left+1, floor-bar, Math.max(1, step-2), bar, 2, 2);
                }
            }
            g.setFill(Color.web("#b9ced8"));
            for (int i : new int[]{0, buckets.size()/2, buckets.size()-1}) {
                g.setTextAlign(i == 0 ? TextAlignment.LEFT : i == buckets.size()-1 ? TextAlignment.RIGHT : TextAlignment.CENTER);
                double x = i==0 ? LEFT : i==buckets.size()-1 ? width-RIGHT : LEFT+(i+.5)*step;
                g.fillText(HOUR.format(buckets.get(i).bucketStart()), x, height-5);
            }
        }
    }
}
