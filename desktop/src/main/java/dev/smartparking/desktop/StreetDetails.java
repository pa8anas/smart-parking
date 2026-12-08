package dev.smartparking.desktop;

import java.time.DayOfWeek;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.TextStyle;
import java.util.Arrays;
import java.util.Locale;
import java.util.stream.Collectors;
import javafx.css.PseudoClass;
import javafx.geometry.Pos;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TitledPane;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;

final class StreetDetails extends VBox {
    private static final Locale GREEK = Locale.forLanguageTag("el-GR");
    private static final PseudoClass PERMITTED = PseudoClass.getPseudoClass("permitted");
    private final Label permission = Ui.label("", "street-status");
    private final Label timing = Ui.label("", "street-timing");
    private final VBox details = new VBox(4);
    private final ScrollPane scroll = new ScrollPane(details);

    StreetDetails() {
        setId("streetDetails");
        getStyleClass().add("street-details");
        setSpacing(4);
        setMinWidth(0);
        setMaxHeight(USE_PREF_SIZE);
        permission.setId("streetPermission");
        timing.setId("streetTiming");
        var demo = Ui.label("Δεδομένα επίδειξης", "street-badge");
        demo.setId("streetDemo");
        var gap = new Region();
        HBox.setHgrow(gap, Priority.ALWAYS);
        var headline = new HBox(8, permission, gap, demo);
        headline.setAlignment(Pos.CENTER_LEFT);

        details.getStyleClass().add("street-content");
        scroll.getStyleClass().add("street-scroll");
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scroll.setPrefViewportHeight(112);
        var more = new TitledPane("Εβδομαδιαίο ωράριο και θέσεις", scroll);
        more.setId("streetWeekly");
        more.getStyleClass().add("street-weekly");
        more.setExpanded(false);
        more.setAnimated(false);
        more.setAccessibleHelp("Άνοιξε για το εβδομαδιαίο ωράριο, τους όρους και τις μετρήσεις ανά θέση.");
        getChildren().addAll(headline, timing, more);
    }

    void show(NearbyApi.StreetZone zone, OffsetDateTime arrival) {
        details.getChildren().clear();
        scroll.setVvalue(0);
        if (zone == null) return;

        permission.setText(zone.permitted() ? "Επιτρέπεται" : "Εκτός ωραρίου");
        permission.pseudoClassStateChanged(PERMITTED, zone.permitted());
        var schedule = zone.schedule();
        var arrivalDay = arrival.atZoneSameInstant(ZoneId.of(schedule.timeZone())).getDayOfWeek();
        timing.setText("Άφιξη " + name(arrivalDay) + " · " + hours(schedule, arrivalDay));
        timing.setTooltip(new Tooltip("Ζώνη ώρας · " + schedule.timeZone()));
        scroll.setAccessibleText("Λεπτομέρειες για τη ζώνη ώρας " + schedule.timeZone());
        showWeek(schedule);
        if (!zone.restrictions().isEmpty()) {
            details.getChildren().add(Ui.label("Όροι στάθμευσης", "street-detail-heading"));
        }
        for (String restriction : zone.restrictions()) {
            details.getChildren().add(Ui.label(restriction, "hint"));
        }
        details.getChildren().add(Ui.label("Τελευταία μέτρηση ανά θέση", "street-detail-heading"));
        for (var space : zone.spaces()) {
            String state = switch (space.state()) {
                case "FREE" -> "Ελεύθερη";
                case "OCCUPIED" -> "Κατειλημμένη";
                default -> "Άγνωστη πληρότητα";
            };
            var reading = Ui.label(space.label() + " · " + state, "street-reading");
            reading.setId("streetSpace" + space.id());
            details.getChildren().add(reading);
            if (space.measuredAt() != null) {
                var label = Ui.label("Μέτρηση · " + Ui.bookingTime(space.measuredAt()) + " · "
                        + (space.simulated() ? "Προσομοίωση" : space.source()), "hint");
                details.getChildren().add(label);
            }
        }
        if (zone.spaces().isEmpty()) details.getChildren().add(Ui.label("Άγνωστη πληρότητα", "hint"));
    }

    private static String name(DayOfWeek day) {
        return day.getDisplayName(TextStyle.FULL, GREEK);
    }

    private static String hours(NearbyApi.Schedule schedule, DayOfWeek day) {
        return schedule.days().contains(day.name()) ? schedule.opensAt() + "–" + schedule.closesAt() : "Κλειστά";
    }

    private void showWeek(NearbyApi.Schedule schedule) {
        var open = days(schedule, true);
        if (!open.isEmpty()) {
            var line = Ui.label(open + " · " + schedule.opensAt() + "–" + schedule.closesAt(), "street-timing");
            line.setId("streetWeekOpen");
            details.getChildren().add(line);
        }
        var closed = days(schedule, false);
        if (!closed.isEmpty()) {
            var line = Ui.label(closed + " · Κλειστά", "street-timing");
            line.setId("streetWeekClosed");
            details.getChildren().add(line);
        }
    }

    private static String days(NearbyApi.Schedule schedule, boolean open) {
        var group = Arrays.stream(DayOfWeek.values()).filter(day -> schedule.days().contains(day.name()) == open).toList();
        return group.size() == 1 ? name(group.getFirst()) : group.stream()
                .map(day -> day.getDisplayName(TextStyle.SHORT, GREEK)).collect(Collectors.joining(", "));
    }
}
