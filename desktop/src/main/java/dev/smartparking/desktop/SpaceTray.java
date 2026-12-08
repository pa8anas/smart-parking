package dev.smartparking.desktop;

import dev.smartparking.desktop.ParkingApi.Lot;
import dev.smartparking.desktop.ParkingApi.Space;
import javafx.geometry.Pos;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import java.util.List;
import java.util.Set;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.function.BiConsumer;

/** The bay selector is a native radio group; its labels and actions stay live above the map. */
final class SpaceTray extends GridPane {
    private final ToggleGroup group = new ToggleGroup();
    private final FlowPane bays = new FlowPane(1, 3);
    private final Label selection = Ui.label("Επιλογή parking", "tray-selection");
    private static final DateTimeFormatter MEASURED_AT =
            DateTimeFormatter.ofPattern("dd/MM · HH:mm:ss").withZone(ZoneId.systemDefault());
    private final Label state = Ui.label("", "space-state");
    private final Label measured = Ui.label("", "measurement-time");
    private final Label availability = Ui.label("", "booking-availability");
    private final FlowPane details = new FlowPane(10, 2, availability, state, measured);
    private final HBox identity = new HBox(6, Icons.of(Icons.Symbol.PIN, 20), selection);
    private List<TelemetryApi.Reading> readings = List.of();
    private boolean availabilityChecked;
    private final Button next;
    private Lot lot;

    SpaceTray(BiConsumer<Lot, Space> onChoose) {
        setId("spaceTray");
        getStyleClass().add("space-tray");
        identity.setAlignment(Pos.CENTER_LEFT);
        identity.setMinWidth(0);
        state.setId("spaceState");
        measured.setId("spaceMeasuredAt");
        availability.setId("spaceAvailability");
        details.managedProperty().bind(state.textProperty().isNotEmpty());
        details.visibleProperty().bind(details.managedProperty());
        measured.managedProperty().bind(measured.textProperty().isNotEmpty());
        measured.visibleProperty().bind(measured.managedProperty());
        bays.setAlignment(Pos.CENTER);
        bays.setMinWidth(0);
        bays.setPrefWrapLength(200);
        next = Ui.button("Συνέχεια στην κράτηση", "primary", "continueBooking", () -> {
            if (lot != null && group.getSelectedToggle() != null) {
                onChoose.accept(lot, (Space) group.getSelectedToggle().getUserData());
            }
        });
        next.setGraphic(Icons.of(Icons.Symbol.ARROW, 16));
        next.setContentDisplay(ContentDisplay.RIGHT);
        next.setMaxWidth(Double.MAX_VALUE);
        next.disableProperty().bind(group.selectedToggleProperty().isNull());
        group.selectedToggleProperty().addListener((o, before, after) -> {
            if (lot != null) selection.setText(lot.name() + (after == null ? "" :
                    " · " + ((Space) after.getUserData()).label()));
            updateReading();
        });
        add(identity, 0, 0);
        add(bays, 1, 0);
        add(next, 2, 0);
        add(details, 0, 1, 3, 1);
        setMaxHeight(USE_PREF_SIZE);
        widthProperty().addListener((o, before, after) -> {
            if ((before.doubleValue() < 590) != (after.doubleValue() < 590)) arrange();
        });
        arrange();
    }

    private void arrange() {
        boolean narrow = getWidth() < 590;
        setHgap(narrow ? 7 : 12);
        setVgap(5);
        var titleColumn = new ColumnConstraints();
        titleColumn.setHgrow(Priority.ALWAYS);
        titleColumn.setMinWidth(0);
        var baysColumn = new ColumnConstraints();
        baysColumn.setMinWidth(184);
        baysColumn.setPrefWidth(194);
        getColumnConstraints().setAll(titleColumn, baysColumn);
        if (!narrow) {
            titleColumn.setPercentWidth(26);
            baysColumn.setPercentWidth(33);
            var actionColumn = new ColumnConstraints();
            actionColumn.setPercentWidth(41);
            getColumnConstraints().add(actionColumn);
        }
        setColumnIndex(next, narrow ? 0 : 2);
        setRowIndex(next, narrow ? 1 : 0);
        setColumnSpan(next, narrow ? 2 : 1);
        setRowIndex(details, narrow ? 2 : 1);
        setColumnSpan(details, narrow ? 2 : 3);
    }

    void clear(Lot selected) {
        lot = selected;
        availabilityChecked = false;
        readings = List.of();
        group.getToggles().clear();
        bays.getChildren().clear();
        selection.setText(lot == null ? "Επιλογή parking" : lot.name());
        updateReading();
    }

    void setReadings(List<TelemetryApi.Reading> current) {
        readings = current;
        updateReading();
    }

    private void updateReading() {
        var toggle = group.getSelectedToggle();
        var space = toggle == null ? null : (Space) toggle.getUserData();
        var row = space == null ? null : readings.stream()
                .filter(item -> item.spaceId() == space.id()).findFirst().orElse(null);
        String value = row == null ? "UNKNOWN" : row.state();
        availability.setText(space == null ? "" : availabilityChecked
                ? "Διαθέσιμη για τις ώρες κράτησης" : "Έλεγχος ωρών στη φόρμα");
        state.setText(space == null ? "" : "Τελευταία μέτρηση αισθητήρα · " + switch (value) {
            case "FREE" -> "Ελεύθερη";
            case "OCCUPIED" -> "Κατειλημμένη";
            default -> "Άγνωστη";
        });
        state.pseudoClassStateChanged(javafx.css.PseudoClass.getPseudoClass("free"), "FREE".equals(value));
        state.pseudoClassStateChanged(javafx.css.PseudoClass.getPseudoClass("occupied"), "OCCUPIED".equals(value));
        String last = row == null || row.measuredAt() == null ? "" : MEASURED_AT.format(row.measuredAt());
        if (row != null && row.simulated()) last += " · Προσομοίωση";
        measured.setText(space == null ? "" : last);
        String explanation = row == null || row.measuredAt() == null ? "Χωρίς μέτρηση" :
                "Τελευταία μέτρηση " + row.measuredAt() + " · " + (row.simulated() ? "Προσομοίωση" : row.source());
        measured.setAccessibleText(explanation);
        measured.setTooltip(new Tooltip(explanation));
    }

    void setSpaces(List<Space> result) {
        setSpaces(result, null);
    }

    void setSpaces(List<Space> result, Set<Long> available) {
        availabilityChecked = available != null;
        if (result.isEmpty()) bays.getChildren().add(Ui.label("Χωρίς θέσεις", "hint"));
        for (var space : result) {
            var button = new RadioButton(space.label());
            boolean blocked = available != null && !available.contains(space.id());
            button.setId("space" + space.id());
            button.setAccessibleText("Θέση " + space.label() + (available == null ? "" : blocked
                    ? ", μη διαθέσιμη για τις ώρες κράτησης" : ", διαθέσιμη για τις ώρες κράτησης"));
            button.setDisable(blocked);
            button.setAlignment(Pos.CENTER);
            button.getStyleClass().add("bay");
            button.setToggleGroup(group);
            button.setUserData(space);
            bays.getChildren().add(button);
        }
        group.getToggles().stream().filter(toggle -> !((RadioButton) toggle).isDisabled())
                .findFirst().ifPresent(group::selectToggle);
    }
}
