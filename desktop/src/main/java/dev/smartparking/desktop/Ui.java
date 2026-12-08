package dev.smartparking.desktop;

import javafx.beans.property.ReadOnlyDoubleProperty;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.geometry.Rectangle2D;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.control.*;
import javafx.scene.layout.*;

final class Ui {
    private static final java.time.format.DateTimeFormatter BOOKING_TIME =
            java.time.format.DateTimeFormatter.ofPattern("dd/MM/yyyy  ·  HH:mm")
                    .withZone(java.time.ZoneId.systemDefault());
    private static final java.time.format.DateTimeFormatter DEADLINE =
            java.time.format.DateTimeFormatter.ofPattern("HH:mm:ss")
                    .withZone(java.time.ZoneId.systemDefault());
    private static final Image DUSK = new Image(Ui.class.getResource("city-dusk.png").toExternalForm());
    private Ui() {}

    static Label label(String text, String style) {
        var label = new Label(text);
        label.getStyleClass().add(style);
        label.setWrapText(true);
        return label;
    }

    static Button button(String text, String style, String id, Runnable action) {
        var button = new Button(text);
        button.setId(id);
        button.getStyleClass().add(style);
        button.setOnAction(event -> action.run());
        return button;
    }

    static VBox card(Node... children) {
        var box = new VBox(12, children);
        box.getStyleClass().add("card");
        box.setMinWidth(0);
        return box;
    }

    static String bookingTime(String text) {
        return BOOKING_TIME.format(java.time.OffsetDateTime.parse(text).toInstant());
    }

    static String deadline(String text) {
        return DEADLINE.format(java.time.OffsetDateTime.parse(text).toInstant());
    }

    static Label bookingStatus(ParkingApi.Booking booking) {
        var label = label(booking.statusLabel(), "booking-state");
        if (booking.pending()) label.getStyleClass().add("pending");
        else if (booking.released()) label.getStyleClass().add("released");
        else if (!"CONFIRMED".equals(booking.status())) label.getStyleClass().add("finished");
        return label;
    }

    static VBox detail(String caption, String value) {
        return new VBox(4, label(caption, "field-label"), label(value, "value"));
    }

    static VBox field(String title, Control control) {
        var label = label(title, "field-label");
        label.setLabelFor(control);
        control.setMaxWidth(Double.MAX_VALUE);
        return new VBox(5, label, control);
    }

    static Label mark() {
        var mark = label("P", "brand-mark");
        mark.setAlignment(Pos.CENTER);
        return mark;
    }

    static StackPane panorama(Node foreground, String style) {
        foreground.getStyleClass().add("banner-foreground");
        var shade = new Region();
        shade.getStyleClass().add("panorama-shade");
        shade.setMouseTransparent(true);
        var photo = new ImageView(DUSK);
        photo.setManaged(false);
        photo.setMouseTransparent(true);
        var banner = new StackPane(photo, shade, foreground) {
            @Override protected void layoutChildren() {
                super.layoutChildren();
                double width = getWidth(), height = getHeight();
                if (width <= 0 || height <= 0) return;
                double scale = Math.max(width / DUSK.getWidth(), height / DUSK.getHeight());
                double cropWidth = width / scale, cropHeight = height / scale;
                double top = Math.clamp(DUSK.getHeight() * .59 - cropHeight / 2, 0,
                        Math.max(0, DUSK.getHeight() - cropHeight));
                photo.setViewport(new Rectangle2D(Math.max(0, (DUSK.getWidth() - cropWidth) / 2),
                        top, cropWidth, cropHeight));
                photo.setFitWidth(width);
                photo.setFitHeight(height);
            }
        };
        banner.getStyleClass().addAll("panorama", style);
        return banner;
    }

    static String greekCityName(String city) {
        return switch (city) {
            case "Athens" -> "Αθήνα";
            case "Thessaloniki" -> "Θεσσαλονίκη";
            default -> city;
        };
    }

    static void visible(Node node, boolean show) {
        node.setManaged(show);
        node.setVisible(show);
    }

    static ScrollPane scroll(Node content) {
        var pane = new ScrollPane(content);
        pane.setFitToWidth(true);
        pane.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        pane.getStyleClass().add("page-scroll");
        return pane;
    }

    static GridPane columns(
            ReadOnlyDoubleProperty width, Region left, Region right, double leftShare) {
        var grid = new GridPane();
        grid.setHgap(18);
        grid.setVgap(16);
        left.setMaxWidth(Double.MAX_VALUE);
        right.setMaxWidth(Double.MAX_VALUE);
        left.setMinWidth(0);
        right.setMinWidth(0);
        grid.add(left, 0, 0);
        grid.add(right, 1, 0);
        var first = new ColumnConstraints();
        var second = new ColumnConstraints();
        Runnable resize =
                () -> {
                    boolean stack = width.get() < 570;
                    grid.getColumnConstraints().setAll(first);
                    first.setPercentWidth(stack ? 100 : leftShare);
                    if (!stack) {
                        second.setPercentWidth(100 - leftShare);
                        grid.getColumnConstraints().add(second);
                    }
                    GridPane.setColumnIndex(right, stack ? 0 : 1);
                    GridPane.setRowIndex(right, stack ? 1 : 0);
                };
        width.addListener((obs, before, after) -> resize.run());
        resize.run();
        return grid;
    }
}
