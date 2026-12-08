package dev.smartparking.desktop;

import java.time.DateTimeException;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.ResolverStyle;
import java.time.temporal.ChronoUnit;
import java.util.function.Consumer;
import javafx.scene.control.DatePicker;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.control.TitledPane;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

final class SearchHours extends TitledPane {
    private static final DateTimeFormatter TIME =
            DateTimeFormatter.ofPattern("HH:mm").withResolverStyle(ResolverStyle.STRICT);
    private final ZoneId zone = ZoneId.systemDefault();
    private final DatePicker startDate = new DatePicker(), endDate = new DatePicker();
    private final TextField startTime = new TextField(), endTime = new TextField();
    private final Label message = Ui.label("", "error-text");
    private NearbyApi.Interval value;

    SearchHours(Consumer<NearbyApi.Interval> apply) {
        setId("searchHours");
        getStyleClass().addAll("analytics-card", "search-hours");
        setExpanded(false);
        setAnimated(false);
        var start = ZonedDateTime.now(zone).plusHours(1).truncatedTo(ChronoUnit.HOURS);
        var end = start.plusHours(1);
        startDate.setId("searchStartDate");
        endDate.setId("searchEndDate");
        startTime.setId("searchStartTime");
        endTime.setId("searchEndTime");
        BookingForm.setDateTime(startDate, startTime, start.toLocalDateTime());
        BookingForm.setDateTime(endDate, endTime, end.toLocalDateTime());
        value = new NearbyApi.Interval(start.toOffsetDateTime(), end.toOffsetDateTime());
        showInterval();
        var actions = new HBox(8, Ui.button("Εφαρμογή ωρών", "primary", "applySearchHours", () -> {
            try {
                var from = parse(startDate, startTime);
                var to = parse(endDate, endTime);
                if (!to.isAfter(from)) {
                    message.setText("Η αναχώρηση πρέπει να είναι μετά την άφιξη.");
                    return;
                }
                value = new NearbyApi.Interval(from, to);
                message.setText("");
                showInterval();
                setExpanded(false);
                apply.accept(value);
            } catch (DateTimeException ex) {
                message.setText(ex.getMessage());
            }
        }));
        var rows = new FlowPane(10, 6, fields("Άφιξη", startDate, startTime), fields("Αναχώρηση", endDate, endTime));
        message.managedProperty().bind(message.textProperty().isNotEmpty());
        setContent(new VBox(6, rows, actions, message));
    }

    NearbyApi.Interval value() { return value; }

    private static VBox fields(String label, DatePicker date, TextField time) {
        date.setAccessibleText("Ημερομηνία · " + label);
        time.setAccessibleText("Ώρα · " + label);
        date.setPrefWidth(136);
        HBox.setHgrow(date, Priority.ALWAYS);
        return new VBox(3, Ui.label(label, "field-label"), new HBox(6, date, time));
    }

    private OffsetDateTime parse(DatePicker date, TextField time) {
        if (date.getValue() == null) throw new DateTimeException("Συμπλήρωσε τις ημερομηνίες.");
        LocalTime clock;
        try {
            clock = LocalTime.parse(time.getText().strip(), TIME);
        } catch (DateTimeException ex) {
            throw new DateTimeException("Συμπλήρωσε τις ώρες σε μορφή ΩΩ:ΛΛ, π.χ. 14:30.");
        }
        var local = date.getValue().atTime(clock);
        var offsets = zone.getRules().getValidOffsets(local);
        if (offsets.size() != 1) throw new DateTimeException("Επίλεξε άλλη ώρα λόγω αλλαγής της τοπικής ώρας.");
        return local.atOffset(offsets.getFirst());
    }

    private void showInterval() {
        setText("Ώρες · " + Ui.bookingTime(value.start().toString()) + " – " + Ui.bookingTime(value.end().toString()));
    }
}
