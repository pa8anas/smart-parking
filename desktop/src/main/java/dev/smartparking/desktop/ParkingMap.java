package dev.smartparking.desktop;

import static dev.smartparking.desktop.ParkingApi.Lot;

import javafx.application.Platform;
import javafx.geometry.*;
import javafx.scene.Cursor;
import javafx.scene.canvas.*;
import javafx.beans.property.ReadOnlyObjectProperty;
import javafx.beans.property.ReadOnlyObjectWrapper;
import javafx.scene.image.Image;
import javafx.scene.input.MouseButton;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.scene.paint.Color;
import javafx.scene.shape.Rectangle;
import javafx.scene.text.Font;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

final class ParkingMap extends StackPane {
    private static final double WORLD = 16777216.0;

    private record Feature(
            String type,
            String name,
            double[] x,
            double[] y,
            double minX,
            double maxX,
            double minY,
            double maxY) {}

    private record Drawing(
            List<Feature> features, double minX, double maxX, double minY, double maxY) {}

    private static final Color LAND = Color.web("#162a37"), WATER = Color.web("#123643"),
            PARK = Color.web("#23473c"), STREET = Color.web("#516573"),
            HIGHWAY_EDGE = Color.web("#635442"), HIGHWAY = Color.web("#d79a58"),
            HIGHWAY_LIGHT = Color.web("#ffe1a3"), INK = Color.web("#061a2a"), TEXT = Color.web("#ecf0ec");
    private static final Color[] ROOFS = {
            Color.web("#293d4c"), Color.web("#334b5b"), Color.web("#263a48"), Color.web("#344755")
    };
    private final ReadOnlyObjectWrapper<Image> preview = new ReadOnlyObjectWrapper<>();
    private final Region tray;
    private final Canvas canvas = new Canvas();
    private final Pane pins = new Pane();
    private final TilePane tools = new TilePane(Orientation.VERTICAL, 2, 2);
    private final Label notice = Ui.label("", "map-notice");
    private final Label city = Ui.label("", "map-city");
    private final Consumer<Lot> select;
    private final Map<String, CompletableFuture<Drawing>> drawings = new HashMap<>();
    private boolean trayOverlay = true;
    private List<Lot> lots = List.of();
    private List<NearbyApi.StreetZone> streetZones = List.of();
    private Consumer<NearbyApi.Point> pickPoint;
    private NearbyApi.Point reference;
    private Lot selected;
    private Drawing drawing;
    private double centerX, centerY, scale = 1, dragX, dragY;

    ParkingMap(Consumer<Lot> select, Region tray) {
        this.tray = tray;
        this.select = select;
        setId("parkingMap");
        setMinHeight(160);
        setPrefHeight(400);
        setMaxHeight(Double.MAX_VALUE);
        var clip = new Rectangle();
        clip.widthProperty().bind(widthProperty());
        clip.heightProperty().bind(heightProperty());
        clip.setArcWidth(18);
        clip.setArcHeight(18);
        setClip(clip);
        canvas.setManaged(false);
        canvas.setId("mapSurface");
        canvas.widthProperty().bind(widthProperty());
        canvas.heightProperty().bind(heightProperty());
        pins.setPickOnBounds(false);
        var zoomIn = Ui.button("+", "map-tool", "zoomIn", () -> zoom(1.35));
        var zoomOut = Ui.button("−", "map-tool", "zoomOut", () -> zoom(1 / 1.35));
        var reset = Ui.button("◎", "map-tool", "mapReset", this::fit);
        zoomIn.setAccessibleText("Μεγέθυνση χάρτη");
        zoomOut.setAccessibleText("Σμίκρυνση χάρτη");
        reset.setAccessibleText("Κεντράρισμα χάρτη");
        tools.setPrefRows(3);
        tools.setPrefColumns(3);
        tools.getChildren().setAll(zoomIn, zoomOut, reset);
        tools.setMaxSize(USE_PREF_SIZE, USE_PREF_SIZE);
        var credit = Ui.label("© OpenStreetMap contributors · OpenMapTiles · OpenFreeMap", "map-credit");
        for (var item : List.of(city, credit, notice)) item.setMouseTransparent(true);
        getChildren().addAll(canvas, pins, city, tools, notice, tray, credit);
        setAlignment(tray, Pos.BOTTOM_CENTER);
        setMargin(tray, new Insets(0, 10, 25, 10));
        tray.heightProperty().addListener(o -> {
            if (trayOverlay) fit();
        });
        setAlignment(city, Pos.TOP_LEFT);
        setMargin(city, new Insets(12));
        setAlignment(tools, Pos.TOP_RIGHT);
        setMargin(tools, new Insets(10));
        setAlignment(credit, Pos.BOTTOM_RIGHT);
        setMargin(credit, new Insets(0,6,2,0));
        Ui.visible(notice, false);
        canvas.setOnMousePressed(
                e -> {
                    dragX = e.getX();
                    dragY = e.getY();
                });
        canvas.setOnMouseDragged(
                e -> {
                    centerX += (dragX - e.getX()) / scale;
                    centerY += (dragY - e.getY()) / scale;
                    dragX = e.getX();
                    dragY = e.getY();
                    constrain();
                    draw();
                });
        canvas.setOnScroll(
                e -> {
                    zoom(e.getDeltaY() > 0 ? 1.2 : 1 / 1.2);
                    e.consume();
                });
        canvas.setOnMouseClicked(e -> {
            if (pickPoint != null && e.getButton() == MouseButton.PRIMARY && e.isStillSincePress()) {
                pickPoint.accept(pointAt(e.getX(), e.getY()));
            }
        });
        widthProperty().addListener(o -> fit());
        heightProperty().addListener(o -> fit());
    }

    ReadOnlyObjectProperty<Image> previewProperty() { return preview.getReadOnlyProperty(); }

    void setTrayOverlay(boolean overlay) {
        if (trayOverlay == overlay) return;
        trayOverlay = overlay;
        if (overlay) getChildren().add(getChildren().size() - 1, tray);
        else getChildren().remove(tray);
        tools.setOrientation(overlay ? Orientation.VERTICAL : Orientation.HORIZONTAL);
        setMinHeight(overlay ? 160 : 64);
        for (var child : pins.getChildren()) {
            var pin = (Button) child;
            if (pin.getStyleClass().contains("selected-pin")) {
                setSelectedGraphic(pin, ((Lot) pin.getUserData()).name());
            }
        }
    }

    void setPicking(Consumer<NearbyApi.Point> picker) {
        pickPoint = picker;
        canvas.setCursor(picker == null ? Cursor.DEFAULT : Cursor.CROSSHAIR);
    }

    void pickCenter() {
        if (pickPoint != null && selected != null) {
            var usableHeight = Math.max(1, getHeight() - (trayOverlay && tray.isManaged() ? tray.getHeight() + 25 : 0));
            pickPoint.accept(pointAt(getWidth() / 2, usableHeight / 2));
        }
    }

    Point2D screenPoint(NearbyApi.Point point) {
        return new Point2D(getWidth() / 2 + (worldX(point.longitude()) - centerX) * scale,
                getHeight() / 2 + (worldY(point.latitude()) - centerY) * scale);
    }

    private NearbyApi.Point pointAt(double px, double py) {
        var worldX = centerX + (px - getWidth() / 2) / scale;
        var worldY = centerY + (py - getHeight() / 2) / scale;
        var longitude = Math.clamp(worldX / WORLD * 360 - 180, -180, 180);
        var latitude = Math.toDegrees(Math.atan(Math.sinh(Math.PI * (1 - 2 * worldY / WORLD))));
        return new NearbyApi.Point(latitude, longitude);
    }

    void show(List<Lot> results, Lot lot, Lot anchor, List<NearbyApi.StreetZone> zones, NearbyApi.Point point) {
        var focus = lot != null && lot.hasCoordinates() ? lot : anchor;
        boolean changed = selected == null || !selected.city().equals(focus.city());
        lots = results.stream().filter(Lot::hasCoordinates).toList();
        streetZones = zones;
        reference = point;
        selected = focus;
        pins.getChildren().clear();
        city.setText(Ui.cityName(focus.city()));
        for (var candidate : lots) {
            if (!candidate.city().equals(focus.city())) continue;
            boolean street = !zones.isEmpty();
            boolean active = candidate.equals(lot);
            var pin =
                    Ui.button(
                            "",
                            "map-pin",
                            (street ? "streetPin" : "pin") + candidate.id(),
                            () -> {
                                if (pickPoint == null) select.accept(candidate);
                                else pickPoint.accept(new NearbyApi.Point(candidate.latitude(), candidate.longitude()));
                            });
            pin.setAccessibleText((street ? "Επιλογή ζώνης " : "Επιλογή parking ") + candidate.name());
            pin.setContentDisplay(ContentDisplay.GRAPHIC_ONLY);
            if (active) {
                pin.getStyleClass().add("selected-pin");
                setSelectedGraphic(pin, candidate.name());
            } else {
                var marker = Icons.of(Icons.Symbol.PIN, 16);
                var tag = Ui.label(candidate.name(), "pin-name");
                tag.setWrapText(false);
                var badge = new HBox(5, marker, tag);
                badge.setMaxSize(USE_PREF_SIZE, USE_PREF_SIZE);
                badge.getStyleClass().add("pin-badge");
                badge.setAlignment(Pos.CENTER);
                pin.setGraphic(badge);
            }
            pin.setUserData(candidate);
            pin.setManaged(false);
            pins.getChildren().add(pin);
        }
        if (changed) {
            preview.set(null);
            drawing = null;
            fit();
        } else if (!trayOverlay) {
            fit();
        } else if (!inView(focus)) {
            centerX = x(focus);
            centerY = y(focus);
        }
        var key = focus.city().toLowerCase(Locale.ROOT);
        message(drawing == null ? "Φόρτωση χάρτη…" : "");
        drawings.computeIfAbsent(key, cityKey -> CompletableFuture.supplyAsync(() -> load(cityKey)))
                .whenCompleteAsync(
                        (data, error) -> {
                            if (selected == null || !selected.city().equals(focus.city())) return;
                            boolean newMap = drawing != data;
                            drawing = data;
                            message(
                                    error == null
                                            ? ""
                                            : "Ο χάρτης δεν είναι διαθέσιμος. Επίλεξε parking από"
                                                  + " τη λίστα.");
                            draw();
                            if (newMap && data != null && canvas.getWidth() > 0 && canvas.getHeight() > 0) {
                                preview.set(canvas.snapshot(null, null));
                            }
                        },
                        Platform::runLater);
        draw();
    }

    private void setSelectedGraphic(Button pin, String name) {
        var tag = Ui.label(name, "pin-name");
        tag.setWrapText(false);
        var marker = Icons.of(Icons.Symbol.PIN, trayOverlay ? 31 : 18);
        if (trayOverlay) {
            var stack = new VBox(1, marker, tag);
            stack.setAlignment(Pos.CENTER);
            pin.setGraphic(stack);
        } else {
            var badge = new HBox(5, marker, tag);
            badge.setAlignment(Pos.CENTER);
            badge.getStyleClass().addAll("pin-badge", "compact-pin-badge");
            pin.setGraphic(badge);
        }
    }

    private static double x(Lot l) {
        return worldX(l.longitude());
    }

    private static double y(Lot l) {
        return worldY(l.latitude());
    }

    private static double worldX(double longitude) {
        return (longitude + 180) / 360 * WORLD;
    }

    private static double worldY(double latitude) {
        double r = Math.toRadians(Math.clamp(latitude, -85.05112878, 85.05112878));
        return (1 - Math.log(Math.tan(r) + 1 / Math.cos(r)) / Math.PI) * WORLD / 2;
    }

    private boolean inView(Lot l) {
        return Math.abs(x(l) - centerX) * scale < getWidth() / 2 - 60
                && Math.abs(y(l) - centerY) * scale < getHeight() / 2 - 40;
    }

    private void fit() {
        if (selected == null) {
            draw();
            return;
        }
        var local = lots.stream().filter(l -> l.city().equals(selected.city())).toList();
        if (local.isEmpty()) local = List.of(selected);
        var xs = local.stream().mapToDouble(ParkingMap::x).summaryStatistics();
        var ys = local.stream().mapToDouble(ParkingMap::y).summaryStatistics();
        centerX = (xs.getMax() + xs.getMin()) / 2;
        double topPadding = trayOverlay ? 53 : 34;
        double bottomPadding = trayOverlay ? Math.max(58, tray.getHeight()) + 76 : 37;
        scale =
                Math.clamp(
                        Math.min(
                                (getWidth() - 140) / Math.max(1, xs.getMax() - xs.getMin()),
                                (getHeight() - topPadding - bottomPadding) / Math.max(1, ys.getMax() - ys.getMin())),
                        trayOverlay ? .14 : .04,
                        1.13);
        centerY = (ys.getMax() + ys.getMin()) / 2 + (bottomPadding - topPadding) / (2 * scale);
        if (!trayOverlay && getHeight() < topPadding + bottomPadding + 26) {
            // Keep the selected marker above the separate booking controls in short maps.
            centerX = x(selected);
            centerY = y(selected) + 7 / scale;
        }
        draw();
    }

    private void zoom(double factor) {
        scale = Math.clamp(scale * factor, .14, 4);
        constrain();
        draw();
    }

    private void constrain() {
        if (drawing != null) {
            centerX = Math.clamp(centerX, drawing.minX(), drawing.maxX());
            centerY = Math.clamp(centerY, drawing.minY(), drawing.maxY());
        }
    }

    private void message(String value) {
        notice.setText(value);
        Ui.visible(notice, !value.isEmpty());
    }

    private static Drawing load(String key) {
        var url = ParkingMap.class.getResource("maps/" + key + ".tsv.gz");
        if (url == null) throw new IllegalArgumentException("Missing map");
        var features = new ArrayList<Feature>();
        var allX = new DoubleSummaryStatistics();
        var allY = new DoubleSummaryStatistics();
        try (var reader =
                new BufferedReader(
                        new InputStreamReader(
                                new java.util.zip.GZIPInputStream(url.openStream()),
                                StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                String[] parts = line.split("\\t", -1), points = parts[2].split(" ");
                var xs = new double[points.length];
                var ys = new double[points.length];
                var xx = new DoubleSummaryStatistics();
                var yy = new DoubleSummaryStatistics();
                for (int i = 0; i < points.length; i++) {
                    int comma = points[i].indexOf(',');
                    xs[i] = Integer.parseInt(points[i].substring(0, comma));
                    ys[i] = Integer.parseInt(points[i].substring(comma + 1));
                    xx.accept(xs[i]);
                    yy.accept(ys[i]);
                }
                allX.combine(xx);
                allY.combine(yy);
                features.add(
                        new Feature(
                                parts[0],
                                parts[1],
                                xs,
                                ys,
                                xx.getMin(),
                                xx.getMax(),
                                yy.getMin(),
                                yy.getMax()));
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        List<String> order =
                List.of("water", "park", "building", "street", "major", "place", "streetName");
        features.sort(Comparator.comparingInt(f -> order.indexOf(f.type())));
        return new Drawing(features, allX.getMin(), allX.getMax(), allY.getMin(), allY.getMax());
    }

    private void draw() {
        double w = getWidth(), h = getHeight();
        if (w < 1 || h < 1) return;
        var g = canvas.getGraphicsContext2D();
        g.setFill(LAND);
        g.fillRect(0, 0, w, h);
        double left = centerX - w / (2 * scale), top = centerY - h / (2 * scale);
        if (drawing != null) {
            g.save();
            g.scale(scale, scale);
            g.translate(-left, -top);
            Set<String> names = new HashSet<>();
            List<Rectangle2D> occupied = new ArrayList<>();
            for (var f : drawing.features()) {
                if (f.maxX() < left
                        || f.minX() > left + w / scale
                        || f.maxY() < top
                        || f.minY() > top + h / scale) continue;
                int n = f.x().length;
                switch (f.type()) {
                    case "water", "park", "building" -> {
                        var fill = switch (f.type()) {
                            case "water" -> WATER;
                            case "park" -> PARK;
                            default -> ROOFS[Math.floorMod((int) (f.minX() * 7 + f.minY()), ROOFS.length)];
                        };
                        g.setFill(fill);
                        g.fillPolygon(f.x(), f.y(), n);
                        if (f.type().equals("building") && scale > .6) {
                            g.setLineWidth(.55 / scale);
                            g.setStroke(STREET);
                            g.strokePolygon(f.x(), f.y(), n);
                        }
                    }
                    case "major", "street" -> {
                        boolean major = f.type().equals("major");
                        double unit = 1 / Math.sqrt(scale);
                        g.setStroke(major ? HIGHWAY_EDGE : STREET);
                        g.setLineWidth((major ? 8 : 2) * unit);
                        g.strokePolyline(f.x(), f.y(), n);
                        if (major) {
                            g.setStroke(HIGHWAY);
                            g.setLineWidth(4 * unit);
                            g.strokePolyline(f.x(), f.y(), n);
                            g.setStroke(HIGHWAY_LIGHT);
                            g.setLineWidth(1.4 * unit);
                            g.strokePolyline(f.x(), f.y(), n);
                        }
                    }
                    case "place", "streetName" -> {
                        int m = n / 2;
                        double px = f.x()[m], py = f.y()[m];
                        String name = f.name();
                        if (name.isEmpty()
                                || names.contains(name)
                                || px < left + 30 / scale
                                || py < top + 42 / scale
                                || px > left + (w - 35) / scale
                                || py > top + (h - 26) / scale) continue;
                        double font = (f.type().equals("place") ? 14 : 11.5) / scale;
                        var area =
                                new Rectangle2D(
                                        px - 5 / scale,
                                        py - 16 / scale,
                                        font * name.length() * .67 + 14 / scale,
                                        27 / scale);
                        if (occupied.stream().anyMatch(area::intersects)) continue;
                        occupied.add(area);
                        names.add(name);
                        g.setFont(Font.font("Segoe UI", font));
                        g.setStroke(INK);
                        g.setLineWidth(2.5 / scale);
                        g.strokeText(name, px, py);
                        g.setFill(TEXT);
                        g.fillText(name, px, py);
                    }
                }
            }
            g.restore();
        }
        drawOverlays(g);
        positionPins(left, top);
        requestLayout();
    }

    private void drawOverlays(GraphicsContext g) {
        for (var zone : streetZones) {
            if (!zone.city().equals(selected.city()) || zone.geometry().size() < 2) continue;
            var line = zone.geometry().stream().map(this::screenPoint).toList();
            var xs = line.stream().mapToDouble(Point2D::getX).toArray();
            var ys = line.stream().mapToDouble(Point2D::getY).toArray();
            g.setStroke(zone.permitted() ? Color.web("#58ead7") : Color.web("#eab27b"));
            g.setLineWidth(4);
            g.strokePolyline(xs, ys, xs.length);
        }
        if (reference != null) {
            var dot = screenPoint(reference);
            g.setFill(Color.web("#ffe1a3"));
            g.fillOval(dot.getX() - 4, dot.getY() - 4, 8, 8);
            g.setStroke(INK);
            g.setLineWidth(1.5);
            g.strokeOval(dot.getX() - 4, dot.getY() - 4, 8, 8);
        }
    }

    @Override
    protected void layoutChildren() {
        super.layoutChildren();
        positionPins(centerX - getWidth() / (2 * scale), centerY - getHeight() / (2 * scale));
    }

    private void positionPins(double left, double top) {
        Button active = null;
        for (var node : pins.getChildren()) {
            var pin = (Button) node;
            if (pin.getStyleClass().contains("selected-pin")) active = pin;
            var lot = (Lot) pin.getUserData();
            pin.applyCss();
            double width = pin.prefWidth(-1);
            pin.resize(width, pin.prefHeight(width));
            pin.relocate(
                    (x(lot) - left) * scale - pin.getWidth() / 2,
                    (y(lot) - top) * scale - pin.getHeight() / 2);
        }
        // Keep the selected badge readable when two pins nearly coincide on the compact map.
        var activeBounds = active == null ? null : active.getBoundsInParent();
        for (var pin : pins.getChildren()) {
            pin.setVisible(trayOverlay || activeBounds == null || pin == active
                    || !activeBounds.intersects(pin.getBoundsInParent()));
        }
    }
}
