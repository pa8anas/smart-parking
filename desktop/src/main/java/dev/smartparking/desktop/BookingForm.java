package dev.smartparking.desktop;

import dev.smartparking.desktop.ParkingApi.*;

import javafx.application.Platform;
import javafx.scene.control.*;
import javafx.scene.layout.*;

import java.time.*;
import java.time.format.*;
import java.util.List;
import java.util.function.*;

final class BookingForm extends VBox {
    private static final DateTimeFormatter TIME =
            DateTimeFormatter.ofPattern("HH:mm").withResolverStyle(ResolverStyle.STRICT);
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("dd/MM/yyyy");
    private final ZoneId zone = ZoneId.systemDefault();
    private final DatePicker startDate = new DatePicker(), endDate = new DatePicker();
    private final TextField startTime = new TextField(), endTime = new TextField();
    private final Label selection = Ui.label("Choose a space from Search.", "summary-name");
    private final Label address = Ui.label("", "hint");
    private final Label arrival = Ui.label("", "value"), departure = Ui.label("", "value");
    private final Label message = Ui.label("", "error-text");
    private final FlowPane recovery;
    private final VBox alert;
    private Space space;
    private NearbyApi.Interval prefilledHours;

    BookingForm(
            ParkingApi api, Runnable search, Consumer<Boolean> busy, BiConsumer<Booking, String> onHeld) {
        super(18);
        setId("formPage");
        getStyleClass().add("page");
        startDate.setId("startDate");
        endDate.setId("endDate");
        startTime.setId("startTime");
        endTime.setId("endTime");
        var nextHour = LocalDateTime.now(zone).plusHours(1).withMinute(0).withSecond(0).withNano(0);
        setDateTime(startDate, startTime, nextHour);
        setDateTime(endDate, endTime, nextHour.plusHours(1));
        var changeTime =
                Ui.button(
                        "Change time",
                        "secondary",
                        "changeTime",
                        () -> {
                            startTime.requestFocus();
                            startTime.selectAll();
                        });
        var other = Ui.button("Choose another space", "secondary", "changeSpace", search);
        recovery = new FlowPane(6, 6, changeTime, other);
        alert = new VBox(8, message, recovery);
        alert.setId("bookingAlert");
        alert.getStyleClass().add("alert");
        Ui.visible(alert, false);
        var submit =
                Ui.button(
                        "Hold space",
                        "primary",
                        "submitBooking",
                        () -> {
                            try {
                                if (space == null) {
                                    search.run();
                                    return;
                                }
                                var start = dateTime("arrival", startDate, startTime,
                                        prefilledHours == null ? null : prefilledHours.start());
                                if (start == null) return;
                                var end = dateTime("departure", endDate, endTime,
                                        prefilledHours == null ? null : prefilledHours.end());
                                if (end == null) return;
                                if (!end.isAfter(start)) {
                                    error("Departure must be after arrival.", false);
                                    endTime.requestFocus();
                                    endTime.selectAll();
                                    return;
                                }
                                Ui.visible(alert, false);
                                setDisable(true);
                                busy.accept(true);
                                var draft =
                                        new CreateBooking(
                                                space.id(),
                                                start.toInstant().toString(),
                                                end.toInstant().toString());
                                api.create(draft)
                                        .whenCompleteAsync(
                                                (booking, ex) -> {
                                                    setDisable(false);
                                                    busy.accept(false);
                                                    if (ex != null) {
                                                        error(
                                                                ParkingApi.errorMessage(ex, true),
                                                                ParkingApi.isConflict(ex));
                                                        return;
                                                    }
                                                    onHeld.accept(booking, selection.getText());
                                                },
                                                Platform::runLater);
                            } catch (DateTimeException ex) {
                                error(ex.getMessage(), false);
                            }
                        });
        var editor =
                Ui.card(
                        Ui.label("Parking times", "section-title"),
                        row("Arrival", startDate, startTime),
                        row("Departure", endDate, endTime),
                        Ui.label("Local time · " + zone.getId(), "hint"),
                        alert,
                        submit);
        var change = Ui.button("Choose space", "secondary", "selectSpace", search);
        var summary =
                Ui.card(
                        Ui.label("Booking summary", "section-title"),
                        selection,
                        address,
                        new Separator(),
                        Ui.label("Arrival", "field-label"),
                        arrival,
                        Ui.label("Departure", "field-label"),
                        departure,
                        change);
        summary.getStyleClass().add("summary");
        var columns = Ui.columns(widthProperty(), editor, summary, 57);
        GridPane.setValignment(summary, javafx.geometry.VPos.TOP);
        summary.setMaxHeight(USE_PREF_SIZE);
        selection.setGraphic(Icons.of(Icons.Symbol.PIN, 23));
        getChildren().addAll(Ui.panorama(Ui.label("Booking form", "page-title"), "section-banner"), columns);
        for (var date : List.of(startDate, endDate))
            date.valueProperty().addListener(o -> update());
        for (var time : List.of(startTime, endTime)) time.textProperty().addListener(o -> update());
        update();
    }

    private VBox row(String title, DatePicker date, TextField time) {
        date.setMaxWidth(Double.MAX_VALUE);
        date.setMinWidth(100);
        time.setPrefColumnCount(5);
        time.setAccessibleText("Time · " + title);
        date.setAccessibleText("Date · " + title);
        var fields = new HBox(8, date, time);
        HBox.setHgrow(date, Priority.ALWAYS);
        var caption = Ui.label(title, "field-label");
        caption.setLabelFor(date);
        return new VBox(5, caption, fields);
    }

    private void update() {
        arrival.setText(summaryTime(startDate, startTime));
        departure.setText(summaryTime(endDate, endTime));
        Ui.visible(alert, false);
    }

    private static String summaryTime(DatePicker date, TextField time) {
        return (date.getValue() == null ? "—" : DAY.format(date.getValue()))
                + "  ·  "
                + time.getText();
    }

    private void error(String text, boolean conflict) {
        message.setText(text);
        Ui.visible(recovery, conflict);
        Ui.visible(alert, true);
        if (conflict) Platform.runLater(() -> recovery.getChildren().getFirst().requestFocus());
    }

    void choose(Lot lot, Space chosen, NearbyApi.Interval hours) {
        space = chosen;
        prefilledHours = hours;
        if (hours != null) {
            setDateTime(startDate, startTime, hours.start().atZoneSameInstant(zone).toLocalDateTime());
            setDateTime(endDate, endTime, hours.end().atZoneSameInstant(zone).toLocalDateTime());
        }
        selection.setText(lot.name() + " · " + chosen.label());
        address.setText(lot.address() + " · " + lot.city());
        Ui.visible(alert, false);
    }

    private OffsetDateTime dateTime(String field, DatePicker date, TextField time, OffsetDateTime prefilled) {
        if (date.getValue() == null)
            throw new DateTimeException("Choose a date for " + field + ".");
        LocalTime clock;
        try {
            clock = LocalTime.parse(time.getText().strip(), TIME);
        } catch (DateTimeException ex) {
            throw new DateTimeException(
                    "Enter the time for " + field + " in HH:mm format, e.g. 14:30.");
        }
        LocalDateTime local = date.getValue().atTime(clock);
        if (prefilled != null && local.equals(prefilled.atZoneSameInstant(zone).toLocalDateTime())) {
            return prefilled;
        }
        List<ZoneOffset> offsets = zone.getRules().getValidOffsets(local);
        if (offsets.isEmpty())
            throw new DateTimeException("The time " + field + " does not exist due to a clock change.");
        if (offsets.size() == 1) return local.atOffset(offsets.getFirst());
        var dialog = new ChoiceDialog<>(offsets.getFirst(), offsets);
        dialog.initOwner(getScene().getWindow());
        dialog.setTitle("Change time");
        dialog.setHeaderText(
                "The time " + field + " occurs twice. Choose the UTC offset.");
        return dialog.showAndWait().map(local::atOffset).orElse(null);
    }

    static void setDateTime(DatePicker date, TextField time, LocalDateTime value) {
        date.setConverter(
                new javafx.util.converter.LocalDateStringConverter(
                        DateTimeFormatter.ofPattern("dd/MM/uuuu"),
                        DateTimeFormatter.ofPattern("dd/MM/uuuu")));
        date.setEditable(false);
        date.setValue(value.toLocalDate());
        time.setText(TIME.format(value));
        time.setPrefColumnCount(5);
    }
}
