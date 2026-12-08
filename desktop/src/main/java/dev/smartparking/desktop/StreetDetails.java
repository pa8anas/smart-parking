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
        var demo = Ui.label("Demo data", "street-badge");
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
        var more = new TitledPane("Weekly hours and spaces", scroll);
        more.setId("streetWeekly");
        more.getStyleClass().add("street-weekly");
        more.setExpanded(false);
        more.setAnimated(false);
        more.setAccessibleHelp("Expand for weekly hours, restrictions and space readings.");
        getChildren().addAll(headline, timing, more);
    }

    void show(NearbyApi.StreetZone zone, OffsetDateTime arrival) {
        details.getChildren().clear();
        scroll.setVvalue(0);
        if (zone == null) return;

        permission.setText(zone.permitted() ? "Parking permitted" : "Outside hours");
        permission.pseudoClassStateChanged(PERMITTED, zone.permitted());
        var schedule = zone.schedule();
        var arrivalDay = arrival.atZoneSameInstant(ZoneId.of(schedule.timeZone())).getDayOfWeek();
        timing.setText("Arrival " + name(arrivalDay) + " · " + hours(schedule, arrivalDay));
        timing.setTooltip(new Tooltip("Time zone · " + schedule.timeZone()));
        scroll.setAccessibleText("Details for time zone " + schedule.timeZone());
        showWeek(schedule);
        if (!zone.restrictions().isEmpty()) {
            details.getChildren().add(Ui.label("Parking restrictions", "street-detail-heading"));
        }
        for (String restriction : zone.restrictions()) {
            details.getChildren().add(Ui.label(restriction, "hint"));
        }
        details.getChildren().add(Ui.label("Latest reading by space", "street-detail-heading"));
        for (var space : zone.spaces()) {
            String state = switch (space.state()) {
                case "FREE" -> "Free";
                case "OCCUPIED" -> "Occupied";
                default -> "Occupancy unknown";
            };
            var reading = Ui.label(space.label() + " · " + state, "street-reading");
            reading.setId("streetSpace" + space.id());
            details.getChildren().add(reading);
            if (space.measuredAt() != null) {
                var label = Ui.label("Reading · " + Ui.bookingTime(space.measuredAt()) + " · "
                        + (space.simulated() ? "Simulation" : space.source()), "hint");
                details.getChildren().add(label);
            }
        }
        if (zone.spaces().isEmpty()) details.getChildren().add(Ui.label("Occupancy unknown", "hint"));
    }

    private static String name(DayOfWeek day) {
        return day.getDisplayName(TextStyle.FULL, Locale.ENGLISH);
    }

    private static String hours(NearbyApi.Schedule schedule, DayOfWeek day) {
        return schedule.days().contains(day.name()) ? schedule.opensAt() + "–" + schedule.closesAt() : "Closed";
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
            var line = Ui.label(closed + " · Closed", "street-timing");
            line.setId("streetWeekClosed");
            details.getChildren().add(line);
        }
    }

    private static String days(NearbyApi.Schedule schedule, boolean open) {
        var group = Arrays.stream(DayOfWeek.values()).filter(day -> schedule.days().contains(day.name()) == open).toList();
        return group.size() == 1 ? name(group.getFirst()) : group.stream()
                .map(day -> day.getDisplayName(TextStyle.SHORT, Locale.ENGLISH)).collect(Collectors.joining(", "));
    }
}
