package dev.smartparking.desktop;

import dev.smartparking.desktop.NearbyApi.Interval;
import dev.smartparking.desktop.NearbyApi.Point;
import dev.smartparking.desktop.NearbyApi.RecommendedLot;
import dev.smartparking.desktop.NearbyApi.StreetZone;
import dev.smartparking.desktop.ParkingApi.Lot;
import dev.smartparking.desktop.ParkingApi.Space;
import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.beans.binding.Bindings;
import javafx.collections.FXCollections;
import javafx.css.PseudoClass;
import javafx.geometry.*;
import javafx.scene.control.*;
import javafx.scene.image.ImageView;
import javafx.scene.layout.*;
import javafx.util.Duration;

import java.text.NumberFormat;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;
import java.util.stream.Collectors;

final class SearchView extends VBox {
    @FunctionalInterface
    interface BookingChoice {
        void accept(Lot lot, Space space, Interval hours);
    }

    private enum Pick { ORIGIN, DESTINATION }
    private static final PseudoClass COMPACT = PseudoClass.getPseudoClass("compact");
    private static final PseudoClass ACTIVE = PseudoClass.getPseudoClass("active");
    private static final Lot ATHENS = new Lot(0, "", "", "Athens", 37.97572, 23.73114);
    private static final Lot THESSALONIKI = new Lot(0, "", "", "Thessaloniki", 40.63523, 22.93659);
    private final ParkingApi api;
    private final NearbyApi nearby;
    private final LocationProvider location;
    private final TextField query = new TextField();
    private final ListView<Lot> lots = new ListView<>();
    private final ListView<StreetZone> streets = new ListView<>();
    private final Label catalogTitle = Ui.label("Χώροι στάθμευσης", "section-title");
    private final Label status = Ui.label("", "hint");
    private final Label geoStatus = Ui.label("", "hint");
    private final Label geoMode = Ui.label("", "geo-mode");
    private final ParkingMap map;
    private final SpaceTray tray;
    private final StreetDetails streetDetails = new StreetDetails();
    private final OccupancyPanel occupancy = new OccupancyPanel();
    private final StackPane compactBody = new StackPane();
    private final TitledPane analytics = new TitledPane("Πληρότητα ανά ώρα", compactBody);
    private final VBox wideAnalytics = new VBox(3, Ui.label("Πληρότητα ανά ώρα", "section-title"));
    private final TelemetryMonitor telemetry;
    private final GridPane workspace = new GridPane();
    private final VBox catalog;
    private final VBox mapFrame;
    private final StackPane mapOverlay;
    private final PauseTransition typing = new PauseTransition(Duration.millis(280));
    private final SearchHours hours;
    private final Button useMyLocation, organizedFilter, streetFilter, catalogButton;
    private final FlowPane mapActions;
    private final ComboBox<String> mapCityChoice = new ComboBox<>(
            FXCollections.observableArrayList("Αθήνα", "Θεσσαλονίκη"));
    private Boolean compactLayout;
    private long searchRequest, spacesRequest, locateRequest;
    private boolean streetMode;
    private Point origin, destination;
    private Pick picking;
    private Interval appliedInterval;
    private List<RecommendedLot> recommendations = List.of();
    private List<StreetZone> zones = List.of();

    SearchView(ParkingApi api, NearbyApi nearby, LocationProvider location, BookingChoice onChoose) {
        this.api = api;
        this.nearby = nearby;
        this.location = location;
        useMyLocation = Ui.button("Χρήση τοποθεσίας μου", "secondary", "useMyLocation", this::locate);
        setId("searchPage");
        getStyleClass().add("search-page");
        setMinSize(0, 0);

        query.setId("query");
        query.setPromptText("Όνομα, διεύθυνση ή πόλη");
        query.setAccessibleText("Αναζήτηση με όνομα, διεύθυνση ή πόλη");
        query.setOnAction(e -> search());
        typing.setOnFinished(e -> search());
        query.textProperty().addListener(o -> typing.playFromStart());
        var submit = Ui.button("", "search-icon", "searchButton", this::search);
        submit.setGraphic(Icons.of(Icons.Symbol.SEARCH, 21));
        submit.setAccessibleText("Αναζήτηση");
        submit.setTooltip(new Tooltip("Αναζήτηση"));
        var bar = new HBox(6, submit, query);
        bar.setAlignment(Pos.CENTER_LEFT);
        bar.getStyleClass().add("query-bar");
        HBox.setHgrow(query, Priority.ALWAYS);
        var heading = new VBox(12, Ui.label("Αναζήτηση parking", "page-title"), bar);
        heading.setAlignment(Pos.BOTTOM_LEFT);
        heading.getStyleClass().add("hero-content");
        var banner = Ui.panorama(heading, "search-banner");

        tray = new SpaceTray((lot, space) -> onChoose.accept(lot, space, appliedInterval));
        telemetry = new TelemetryMonitor(tray, occupancy);
        analytics.setId("compactAnalytics");
        analytics.getStyleClass().add("analytics-card");
        analytics.setAnimated(false);
        wideAnalytics.getStyleClass().add("analytics-wide");
        wideAnalytics.setMinHeight(USE_PREF_SIZE);
        mapOverlay = new StackPane(tray, streetDetails);
        mapOverlay.setMaxHeight(USE_PREF_SIZE);
        mapOverlay.managedProperty().bind(tray.managedProperty().or(streetDetails.managedProperty()));
        map = new ParkingMap(this::selectMarker, mapOverlay);
        mapFrame = new VBox(map);
        VBox.setVgrow(map, Priority.ALWAYS);
        mapFrame.getStyleClass().add("map-frame");
        mapFrame.setMinSize(0, 0);

        lots.setId("lotList");
        lots.setAccessibleText("Χώροι στάθμευσης");
        lots.setCellFactory(list -> new ResultCell<>(list, Lot::name,
                lot -> lot.address() + " · " + Ui.cityName(lot.city()), this::lotMetrics));
        lots.setPlaceholder(Ui.label("Δεν βρέθηκαν parking.", "hint"));
        streets.setId("streetList");
        streets.setAccessibleText("Ζώνες στάθμευσης στον δρόμο");
        streets.setCellFactory(list -> new ResultCell<>(list, StreetZone::name,
                zone -> zone.address() + " · " + Ui.cityName(zone.city()),
                zone -> distance(zone.distanceMeters()) + " · " + (zone.permitted() ? "Εντός ωραρίου" : "Εκτός ωραρίου")));
        streets.setPlaceholder(Ui.label("Δεν βρέθηκαν ζώνες δρόμου.", "hint"));
        for (var list : List.of(lots, streets)) {
            list.setMinSize(0, 0);
            list.setMaxWidth(Double.MAX_VALUE);
        }
        lots.getSelectionModel().selectedItemProperty().addListener((o, before, after) -> {
            if (streetMode) return;
            showMap();
            loadSpaces(after);
        });
        streets.getSelectionModel().selectedItemProperty().addListener((o, before, after) -> {
            if (!streetMode) return;
            updateStreetDetails(after);
            showMap();
        });
        sceneProperty().addListener((o, before, after) -> {
            if (after == null) {
                locateRequest++;
                useMyLocation.setDisable(false);
            }
            telemetry.watch(after == null || streetMode ? null : lots.getSelectionModel().getSelectedItem());
        });

        var texture = new ImageView();
        texture.imageProperty().bind(map.previewProperty());
        texture.setPreserveRatio(false);
        texture.setManaged(false);
        texture.setMouseTransparent(true);
        var fade = new Region();
        fade.getStyleClass().add("atlas-fade");
        var atlas = new StackPane(texture, fade);
        texture.fitWidthProperty().bind(atlas.widthProperty());
        texture.fitHeightProperty().bind(atlas.heightProperty());
        atlas.setMinHeight(0);
        VBox.setVgrow(atlas, Priority.ALWAYS);
        catalog = new VBox(8, catalogTitle, lots, streets, atlas);
        catalog.getStyleClass().add("catalog");
        catalog.setMinSize(0, 0);
        atlas.visibleProperty().bind(lots.orientationProperty().isEqualTo(Orientation.VERTICAL));
        atlas.managedProperty().bind(atlas.visibleProperty());

        var pickDestination = Ui.button("Επιλογή προορισμού στον χάρτη", "secondary", "pickDestination",
                () -> {
                    cancelLocationRequest();
                    beginPicking(Pick.DESTINATION, "");
                });
        organizedFilter = Ui.button("Οργανωμένα parking", "geo-filter", "organizedFilter", () -> filter(false));
        streetFilter = Ui.button("Στον δρόμο", "geo-filter", "streetFilter", () -> filter(true));
        catalogButton = Ui.button("Όλος ο κατάλογος", "secondary", "catalogMode", this::reset);
        geoMode.setId("geoModeLabel");
        geoStatus.setId("geoStatus");
        mapCityChoice.setId("mapCityChoice");
        mapCityChoice.setAccessibleText("Πόλη χάρτη");
        mapCityChoice.getSelectionModel().selectFirst();
        mapCityChoice.setOnAction(e -> showMap());
        var setCenter = Ui.button("Χρήση κέντρου χάρτη", "secondary", "useMapCenter", map::pickCenter);
        var cancelPick = Ui.button("Ακύρωση επιλογής", "secondary", "cancelMapPick", () -> {
            stopPicking();
            geoStatus.setText("");
        });
        mapActions = new FlowPane(6, 5, mapCityChoice, setCenter, cancelPick);
        hours = new SearchHours(interval -> refreshNearby());
        var actions = new FlowPane(6, 5, useMyLocation, pickDestination, organizedFilter, streetFilter, catalogButton);
        var controls = new VBox(6, actions, mapActions, hours, geoMode, geoStatus);
        controls.getStyleClass().add("geo-controls");

        workspace.getStyleClass().add("search-workspace");
        workspace.setMinSize(0, 0);
        var catalogScroll = Ui.scroll(catalog);
        catalogScroll.setFitToHeight(true);
        catalogScroll.setMinSize(0, 0);
        workspace.add(catalogScroll, 0, 0);
        workspace.add(mapFrame, 1, 0);
        VBox.setVgrow(workspace, Priority.ALWAYS);
        for (var label : List.of(status, geoMode, geoStatus)) {
            label.managedProperty().bind(label.textProperty().isNotEmpty());
            label.visibleProperty().bind(label.managedProperty());
        }
        status.getStyleClass().add("search-status");
        getChildren().addAll(banner, controls, workspace, status);
        widthProperty().addListener((o, before, after) -> arrange());
        lots.getItems().addListener((javafx.collections.ListChangeListener<Lot>) change -> arrange());
        streets.getItems().addListener((javafx.collections.ListChangeListener<StreetZone>) change -> arrange());
        updateMode();
        arrange();
        showMap();
    }

    private void arrange() {
        boolean compact = getWidth() < 800;
        pseudoClassStateChanged(COMPACT, compact);
        if (compactLayout == null || compactLayout != compact) {
            compactLayout = compact;
            occupancy.setCompact(compact);
            if (compact) {
                map.setTrayOverlay(false);
                mapFrame.getChildren().add(mapOverlay);
                wideAnalytics.getChildren().remove(occupancy);
                catalog.getChildren().remove(wideAnalytics);
                compactBody.getChildren().setAll(occupancy);
                analytics.setExpanded(false);
                getChildren().add(getChildren().indexOf(status), analytics);
            } else {
                mapFrame.getChildren().remove(mapOverlay);
                map.setTrayOverlay(true);
                compactBody.getChildren().clear();
                getChildren().remove(analytics);
                wideAnalytics.getChildren().add(occupancy);
                catalog.getChildren().add(catalog.getChildren().size() - 1, wideAnalytics);
            }
        }
        for (var list : List.of(lots, streets)) {
            list.setOrientation(compact ? Orientation.HORIZONTAL : Orientation.VERTICAL);
            list.setFixedCellSize(compact ? -1 : 82);
            list.setPrefHeight(compact ? (nearbyMode() || streetMode ? 65 : 44)
                    : 4 + Math.min(5, Math.max(1, list.getItems().size())) * 82);
        }
        workspace.getRowConstraints().clear();
        workspace.getColumnConstraints().clear();
        var flexible = new ColumnConstraints();
        flexible.setMinWidth(0);
        flexible.setHgrow(Priority.ALWAYS);
        var fill = new RowConstraints();
        fill.setMinHeight(0);
        fill.setVgrow(Priority.ALWAYS);
        if (compact) {
            double listHeight = nearbyMode() || streetMode ? 94 : 83;
            workspace.getColumnConstraints().add(flexible);
            workspace.getRowConstraints().addAll(new RowConstraints(listHeight), fill);
        } else {
            double width = Math.clamp(getWidth() * .25, 225, 290);
            workspace.getColumnConstraints().addAll(new ColumnConstraints(width), flexible);
            workspace.getRowConstraints().add(fill);
        }
        GridPane.setColumnIndex(mapFrame, compact ? 0 : 1);
        GridPane.setRowIndex(mapFrame, compact ? 1 : 0);
    }

    private static final class ResultCell<T> extends ListCell<T> {
        private final Label name = Ui.label("", "lot-name");
        private final Label address = Ui.label("", "lot-address");
        private final Label metric = Ui.label("", "lot-metric");
        private final HBox row = new HBox(9, Icons.of(Icons.Symbol.PIN, 19), new VBox(2, name, address, metric));
        private final Function<T, String> nameOf, addressOf, metricOf;

        ResultCell(ListView<T> list, Function<T, String> nameOf, Function<T, String> addressOf,
                   Function<T, String> metricOf) {
            this.nameOf = nameOf;
            this.addressOf = addressOf;
            this.metricOf = metricOf;
            row.setAlignment(Pos.CENTER_LEFT);
            name.setWrapText(false);
            address.setWrapText(false);
            var horizontal = list.orientationProperty().isEqualTo(Orientation.HORIZONTAL);
            prefWidthProperty().bind(Bindings.when(horizontal)
                    .then(list.widthProperty().subtract(12).divide(3)).otherwise(USE_COMPUTED_SIZE));
            prefHeightProperty().bind(Bindings.when(horizontal)
                    .then(list.prefHeightProperty().subtract(11)).otherwise(USE_COMPUTED_SIZE));
            address.visibleProperty().bind(horizontal.not());
            address.managedProperty().bind(address.visibleProperty());
            metric.visibleProperty().bind(metric.textProperty().isNotEmpty());
            metric.managedProperty().bind(metric.visibleProperty());
        }

        @Override protected void updateItem(T item, boolean empty) {
            super.updateItem(item, empty);
            setGraphic(empty || item == null ? null : row);
            if (empty || item == null) {
                setAccessibleText("");
                return;
            }
            name.setText(nameOf.apply(item));
            address.setText(addressOf.apply(item));
            metric.setText(metricOf.apply(item));
            setAccessibleText(name.getText() + ", " + address.getText() + ", " + metric.getText());
        }
    }

    private void reset() {
        cancelLocationRequest();
        origin = null;
        destination = null;
        appliedInterval = null;
        recommendations = List.of();
        zones = List.of();
        streetMode = false;
        stopPicking();
        geoStatus.setText("");
        updateMode();
        search();
    }

    private void cancelLocationRequest() {
        locateRequest++;
        useMyLocation.setDisable(false);
    }

    private void locate() {
        stopPicking();
        long request = ++locateRequest;
        useMyLocation.setDisable(true);
        geoStatus.setText("Αναζήτηση τοποθεσίας στα Windows…");
        location.locate().whenCompleteAsync((fix, error) -> {
            if (request != locateRequest || getScene() == null) return;
            useMyLocation.setDisable(false);
            if (error != null || fix == null || fix.status() != LocationProvider.Status.AVAILABLE || fix.point() == null) {
                String reason = fix != null && fix.status() == LocationProvider.Status.DENIED
                        ? "Η πρόσβαση στην τοποθεσία απορρίφθηκε."
                        : "Τα Windows δεν επέστρεψαν τοποθεσία.";
                beginPicking(Pick.ORIGIN, reason + " ");
                return;
            }
            setPoint(Pick.ORIGIN, fix.point());
        }, Platform::runLater);
    }

    private void beginPicking(Pick pick, String reason) {
        var last = streetMode ? streets.getSelectionModel().getSelectedItem() : null;
        var selectedCity = last != null ? last.city() : selectedLotCity();
        mapCityChoice.getSelectionModel().select("Thessaloniki".equals(selectedCity) ? 1 : 0);
        picking = pick;
        geoStatus.setText(reason + (pick == Pick.ORIGIN
                ? "Επίλεξε την αφετηρία σου στον χάρτη."
                : "Επίλεξε τον προορισμό σου στον χάρτη."));
        map.setPicking(point -> setPoint(pick, point));
        updateMode();
        showMap();
    }

    private String selectedLotCity() {
        var lot = lots.getSelectionModel().getSelectedItem();
        return lot == null ? "" : lot.city();
    }

    private void stopPicking() {
        picking = null;
        map.setPicking(null);
        updateMode();
        showMap();
    }

    private void setPoint(Pick pick, Point point) {
        if (pick == Pick.DESTINATION) destination = point;
        else {
            origin = point;
            destination = null;
        }
        query.clear();
        stopPicking();
        refreshNearby();
    }

    private Point center() { return destination == null ? origin : destination; }

    private boolean nearbyMode() { return center() != null; }

    private void filter(boolean street) {
        if (streetMode == street && picking == null && (nearbyMode() || !street)) {
            if (nearbyMode()) refreshNearby();
            return;
        }
        streetMode = street;
        status.setText("");
        if (street && !nearbyMode()) {
            searchRequest++;
            cancelLocationRequest();
            telemetry.watch(null);
            beginPicking(Pick.DESTINATION, "");
        } else {
            stopPicking();
            if (nearbyMode()) refreshNearby();
            else search();
        }
        updateMode();
    }

    private void updateMode() {
        Ui.visible(lots, !streetMode);
        Ui.visible(streets, streetMode);
        Ui.visible(mapActions, picking != null);
        Ui.visible(catalogButton, nearbyMode() || streetMode || picking != null);
        Ui.visible(analytics, !streetMode);
        Ui.visible(wideAnalytics, !streetMode);
        catalogTitle.setText(streetMode ? "Ζώνες στον δρόμο" : "Χώροι στάθμευσης");
        query.setPromptText(nearbyMode() || streetMode ? "Φίλτρο αποτελεσμάτων" : "Όνομα, διεύθυνση ή πόλη");
        organizedFilter.pseudoClassStateChanged(ACTIVE, !streetMode);
        streetFilter.pseudoClassStateChanged(ACTIVE, streetMode);
        organizedFilter.setAccessibleHelp(streetMode ? "" : "Ενεργό φίλτρο");
        streetFilter.setAccessibleHelp(streetMode ? "Ενεργό φίλτρο" : "");
        geoMode.setText(destination != null ? "Parking κοντά στον προορισμό" : origin != null ? "Parking κοντά μου" : "");
        arrange();
    }

    private void selectMarker(Lot lot) {
        if (streetMode) {
            streets.getItems().stream().filter(zone -> zone.id() == lot.id()).findFirst().ifPresent(zone -> {
                streets.getSelectionModel().select(zone);
                streets.scrollTo(zone);
            });
        } else {
            lots.getSelectionModel().select(lot);
            lots.scrollTo(lot);
        }
    }

    private void updateStreetDetails(StreetZone zone) {
        streetDetails.show(zone, hours.value().start());
    }

    private void showMap() {
        var zone = streets.getSelectionModel().getSelectedItem();
        var lot = lots.getSelectionModel().getSelectedItem();
        Lot anchor = mapCityChoice.getSelectionModel().getSelectedIndex() == 1 ? THESSALONIKI : ATHENS;
        Lot selected = streetMode ? (zone == null ? null : zone.marker()) : lot;
        if (picking != null && selected != null && !selected.city().equals(anchor.city())) selected = null;
        Ui.visible(tray, !streetMode && lot != null && picking == null);
        Ui.visible(streetDetails, streetMode && zone != null && picking == null);
        if (streetMode) {
            var visibleZones = List.copyOf(streets.getItems());
            map.show(visibleZones.stream().map(StreetZone::marker).toList(), selected, anchor, visibleZones, center());
        } else {
            map.show(lots.getItems(), selected, anchor, List.of(), center());
        }
    }

    void search() {
        typing.stop();
        if (nearbyMode() || streetMode) {
            applyQuery();
            return;
        }
        long request = ++searchRequest;
        lots.getItems().clear();
        showMap();
        status.setText("Αναζήτηση…");
        api.search(query.getText().strip()).whenCompleteAsync((result, error) -> {
            if (request != searchRequest) return;
            status.setText(error == null ? "" : ParkingApi.errorMessage(error, false));
            if (error != null) return;
            lots.getItems().setAll(result);
            lots.getSelectionModel().selectFirst();
        }, Platform::runLater);
    }

    private void refreshNearby() {
        if (!nearbyMode()) return;
        long request = ++searchRequest;
        appliedInterval = null;
        status.setText("");
        recommendations = List.of();
        zones = List.of();
        applyQuery();
        geoStatus.setText("Αναζήτηση σε ακτίνα 3 χλμ.…");
        var interval = hours.value();
        if (streetMode) {
            nearby.streetZones(center(), interval).whenCompleteAsync((result, ex) -> {
                if (request != searchRequest) return;
                if (ex != null) {
                    geoStatus.setText("Οι ζώνες δρόμου δεν είναι διαθέσιμες αυτή τη στιγμή.");
                    return;
                }
                zones = result;
                geoStatus.setText(result.isEmpty() ? "Δεν βρέθηκαν ζώνες σε ακτίνα 3 χλμ."
                        : "Δεδομένα επίδειξης · Απόσταση από το σημείο αναζήτησης.");
                applyQuery();
            }, Platform::runLater);
        } else {
            nearby.recommendations(origin, destination, interval).whenCompleteAsync((result, ex) -> {
                if (request != searchRequest) return;
                if (ex != null) {
                    geoStatus.setText("Η διαθεσιμότητα δεν φορτώθηκε. Δοκίμασε ξανά ή άνοιξε τον κατάλογο.");
                    return;
                }
                recommendations = result.parkings();
                appliedInterval = interval;
                geoStatus.setText(recommendationStatus(result));
                applyQuery();
            }, Platform::runLater);
        }
    }

    void refreshAvailability() {
        if (nearbyMode() && !streetMode) refreshNearby();
    }

    private String recommendationStatus(NearbyApi.Recommendations result) {
        if (result.parkings().isEmpty()) return "Δεν βρέθηκαν parking σε ακτίνα 3 χλμ.";
        if ("UNAVAILABLE".equals(result.routing()))
            return "Η δρομολόγηση δεν είναι διαθέσιμη · Ταξινόμηση κατά απόσταση.";
        if ("DRIVING_TIME".equals(result.ranking())) return "Ταξινόμηση κατά εκτιμώμενο χρόνο οδήγησης.";
        return destination == null ? "Ταξινόμηση κατά απόσταση."
                : "Ταξινόμηση κατά απόσταση από τον προορισμό.";
    }

    private void applyQuery() {
        var term = query.getText().strip().toLowerCase(Locale.ROOT);
        if (streetMode) {
            streets.getItems().setAll(zones.stream().filter(z -> matches(term, z.marker())).toList());
            streets.getSelectionModel().selectFirst();
            updateStreetDetails(streets.getSelectionModel().getSelectedItem());
        } else {
            lots.getItems().setAll(recommendations.stream().map(RecommendedLot::lot)
                    .filter(lot -> matches(term, lot)).toList());
            lots.getSelectionModel().selectFirst();
        }
        showMap();
    }

    private static boolean matches(String term, Lot lot) {
        return (lot.name() + " " + lot.address() + " " + lot.city() + " " + Ui.cityName(lot.city()))
                .toLowerCase(Locale.ROOT).contains(term);
    }

    private String lotMetrics(Lot lot) {
        var entry = recommendation(lot);
        if (entry == null) return "";
        long available = entry.spaces().stream().filter(NearbyApi.RecommendedSpace::available).count();
        String travel = entry.drivingSeconds() == null ? "" : " · " + Math.max(1, Math.round(entry.drivingSeconds() / 60.0)) + " λεπτά";
        return distance(entry.distanceMeters()) + travel + " · Για τις ώρες σου " + available + "/" + entry.spaces().size();
    }

    private static String distance(long meters) {
        if (meters < 1000) return meters + " μ.";
        var formatter = NumberFormat.getNumberInstance(Locale.forLanguageTag("el-GR"));
        formatter.setMaximumFractionDigits(1);
        return formatter.format(meters / 1000.0) + " χλμ.";
    }

    private RecommendedLot recommendation(Lot lot) {
        return recommendations.stream().filter(item -> item.id() == lot.id()).findFirst().orElse(null);
    }

    private void loadSpaces(Lot lot) {
        long request = ++spacesRequest;
        tray.clear(lot);
        if (lot == null) {
            telemetry.watch(null);
            status.setText("");
            return;
        }
        if (nearbyMode()) {
            var entry = recommendation(lot);
            if (entry == null) return;
            status.setText("");
            telemetry.watch(getScene() == null ? null : lot);
            tray.setSpaces(entry.spaces().stream().map(s -> new Space(s.id(), lot.id(), s.label())).toList(),
                    entry.spaces().stream().filter(NearbyApi.RecommendedSpace::available)
                            .map(NearbyApi.RecommendedSpace::id).collect(Collectors.toSet()));
            tray.setReadings(entry.spaces().stream().map(s -> new TelemetryApi.Reading(s.id(), s.state(),
                    s.measuredAt(), s.source())).toList());
            return;
        }
        telemetry.watch(getScene() == null ? null : lot);
        status.setText("Ανάκτηση θέσεων…");
        api.spaces(lot.id()).whenCompleteAsync((result, error) -> {
            if (request != spacesRequest || streetMode || nearbyMode()) return;
            status.setText(error == null ? "" : ParkingApi.errorMessage(error, false));
            if (error == null) tray.setSpaces(result);
        }, Platform::runLater);
    }
}
