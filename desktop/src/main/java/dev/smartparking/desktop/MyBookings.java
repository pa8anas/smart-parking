package dev.smartparking.desktop;

import dev.smartparking.desktop.ParkingApi.Booking;

import javafx.application.Platform;
import javafx.geometry.Pos;
import javafx.scene.control.*;
import javafx.scene.layout.*;

import java.time.*;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiConsumer;

final class MyBookings extends VBox {
    private final ParkingApi api;
    private final Runnable search;
    private final BiConsumer<Booking, String> openHold;
    private final javafx.animation.PauseTransition expiry = new javafx.animation.PauseTransition();
    private final VBox results = new VBox(12);
    private final Label feedback = Ui.label("", "hint");
    private long generation;

    MyBookings(ParkingApi api, Runnable search, BiConsumer<Booking, String> openHold) {
        super(16);
        this.api = api;
        this.search = search;
        this.openHold = openHold;
        expiry.setOnFinished(event -> refresh());
        sceneProperty().addListener((obs, before, scene) -> {
            if (scene == null) {
                expiry.stop();
                generation++;
            }
        });
        setId("historyPage");
        getStyleClass().add("page");
        var title = Ui.label("My bookings", "page-title");
        var spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        var refresh = Ui.button("Refresh", "secondary", "refreshBookings", this::refresh);
        var header = new HBox(12, title, spacer, refresh);
        header.setAlignment(Pos.CENTER_LEFT);
        feedback.setId("historyStatus");
        feedback.managedProperty().bind(feedback.textProperty().isNotEmpty());
        results.setId("bookingRows");
        getChildren().addAll(Ui.panorama(header, "section-banner"), feedback, results);
    }

    void refresh() {
        expiry.stop();
        long request = ++generation;
        results.getChildren().clear();
        feedback.setText("Loading bookings…");
        api.bookings()
                .whenCompleteAsync(
                        (rows, error) -> {
                            if (request != generation) return;
                            if (error != null) {
                                feedback.setText(ParkingApi.errorMessage(error, false));
                                return;
                            }
                            if (rows.isEmpty()) {
                                feedback.setText("");
                                results.getChildren()
                                        .setAll(
                                                Ui.card(
                                                        Ui.label(
                                                                "No bookings yet",
                                                                "section-title"),
                                                        Ui.button(
                                                                "Find parking",
                                                                "primary",
                                                                "emptySearch",
                                                                search)));
                                return;
                            }
                            titles().whenCompleteAsync(
                                            (titles, unavailable) -> {
                                                if (request != generation) return;
                                                feedback.setText(
                                                        unavailable == null
                                                                ? ""
                                                                : "The parking catalog is"
                                                                      + " unavailable. Showing the"
                                                                      + " space ID.");
                                                for (var row : rows)
                                                    results.getChildren()
                                                            .add(
                                                                    card(
                                                                            row,
                                                                            titles == null
                                                                                    ? Map.of()
                                                                                    : titles));
                                                rows.stream().filter(Booking::pending)
                                                        .map(b -> OffsetDateTime.parse(b.expiresAt()).toInstant())
                                                        .min(Instant::compareTo).ifPresent(deadline -> {
                                                            long delay = Duration.between(Instant.now(), deadline).toMillis();
                                                            expiry.setDuration(javafx.util.Duration.millis(Math.max(500, delay + 100)));
                                                            expiry.playFromStart();
                                                        });
                                            },
                                            Platform::runLater);
                        },
                        Platform::runLater);
    }

    private CompletableFuture<Map<Long, String>> titles() {
        return api.search("")
                .thenCompose(
                        lots -> {
                            var names = new java.util.concurrent.ConcurrentHashMap<Long, String>();
                            var tasks =
                                    lots.stream()
                                            .map(
                                                    lot ->
                                                            api.spaces(lot.id())
                                                                    .thenAccept(
                                                                            spaces ->
                                                                                    spaces.forEach(
                                                                                            s ->
                                                                                                    names
                                                                                                            .put(
                                                                                                                    s
                                                                                                                            .id(),
                                                                                                                    lot
                                                                                                                                    .name()
                                                                                                                            + " · "
                                                                                                                            + s
                                                                                                                                    .label()))))
                                            .toArray(CompletableFuture<?>[]::new);
                            return CompletableFuture.allOf(tasks).thenApply(done -> names);
                        });
    }

    private VBox card(Booking b, Map<Long, String> titles) {
        var title = titles.getOrDefault(b.spaceId(), "Space #" + b.spaceId());
        var name = Ui.label(title, "summary-name");
        name.setGraphic(Icons.of(Icons.Symbol.PIN, 22));
        var status = Ui.bookingStatus(b);
        var headline = new FlowPane(18, 6, name, status);
        headline.setAlignment(Pos.CENTER_LEFT);
        var dates =
                new FlowPane(
                        28,
                        10,
                        Ui.detail("Arrival", Ui.bookingTime(b.startAt())),
                        Ui.detail("Departure", Ui.bookingTime(b.endAt())));
        var card = Ui.card(headline, new Separator(), dates, Ui.label("Booking #" + b.id(), "hint"));
        if (b.pending()) {
            card.getChildren().addAll(Ui.label("Hold expires at " + Ui.deadline(b.expiresAt()) + ".", "hint"),
                    Ui.button("Continue to payment", "primary", "resumeHold" + b.id(), () -> openHold.accept(b, title)));
        } else if (b.released()) {
            card.getChildren().add(Ui.button("New search", "secondary", "newSearch" + b.id(), search));
        }
        card.setUserData(b);
        return card;
    }

}
