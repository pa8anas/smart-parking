package dev.smartparking.desktop;

import javafx.scene.Group;
import javafx.scene.Node;
import javafx.scene.layout.Pane;
import javafx.scene.shape.*;

/** Small outline symbols drawn in a shared 24-unit coordinate system. */
final class Icons {
    enum Symbol { SEARCH, BOOKINGS, PIN, USER, LOGOUT, ARROW, CLOCK, FORM }

    private Icons() {}

    static Pane of(Symbol symbol, double size) {
        var paths = switch (symbol) {
            case SEARCH -> new Group(new Circle(10, 10, 6.5), new Line(15, 15, 21, 21));
            case BOOKINGS -> new Group(box(3, 5, 18, 16), new Line(3, 10, 21, 10),
                    new Line(7, 3, 7, 7), new Line(17, 3, 17, 7));
            case PIN -> new Group(new Path(new MoveTo(12, 22), new CubicCurveTo(10, 19, 4, 13, 4, 9),
                    new CubicCurveTo(4, -1, 20, -1, 20, 9), new CubicCurveTo(20, 13, 14, 19, 12, 22),
                    new ClosePath()), new Circle(12, 9, 2.6));
            case USER -> new Group(new Circle(12, 7, 4), new Path(new MoveTo(4, 21),
                    new LineTo(4, 18), new CubicCurveTo(4, 12, 20, 12, 20, 18), new LineTo(20, 21)));
            case LOGOUT -> new Group(new Polyline(12, 4, 5, 4, 5, 20, 12, 20),
                    new Line(10, 12, 22, 12), new Polyline(17, 7, 22, 12, 17, 17));
            case ARROW -> new Group(new Line(2, 12, 20, 12), new Polyline(14, 5, 21, 12, 14, 19));
            case CLOCK -> new Group(new Circle(12, 12, 9), new Polyline(12, 6, 12, 12, 16, 14));
            case FORM -> new Group(box(5, 3, 15, 18), new Line(8, 9, 16, 9), new Line(8, 14, 14, 14));
        };
        for (Node node : paths.getChildren()) {
            var shape = (Shape) node;
            shape.getStyleClass().add("icon-line");
            shape.setStrokeLineCap(StrokeLineCap.ROUND);
            shape.setStrokeLineJoin(StrokeLineJoin.ROUND);
        }
        paths.getTransforms().add(new javafx.scene.transform.Scale(size / 24, size / 24));
        paths.setManaged(false);
        var icon = new Pane(paths);
        icon.setMinSize(size, size);
        icon.setPrefSize(size, size);
        icon.setMaxSize(size, size);
        icon.setMouseTransparent(true);
        return icon;
    }

    private static Rectangle box(double x, double y, double w, double h) {
        var box = new Rectangle(x, y, w, h);
        box.setArcWidth(3);
        box.setArcHeight(3);
        return box;
    }
}
