package dev.smartparking.desktop;

import javafx.application.Application;
import javafx.application.Platform;
import javafx.animation.PauseTransition;
import javafx.geometry.*;
import javafx.scene.*;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.stage.Stage;

import java.util.*;

public final class SmartParkingApplication extends Application {
    private final AuthClient auth;
    private final LocationProvider location;
    private final PauseTransition sessionExpiry = new PauseTransition();
    private volatile AuthClient.Session session;
    private final BorderPane root = new BorderPane();
    private final List<Button> routes = new ArrayList<>();
    private long sessionGeneration;
    private Label authStatus;
    private TextField nameField, emailField;
    private PasswordField passwordField, confirmationField;
    private boolean registration;

    public SmartParkingApplication() { this(LocationProvider.windows()); }
    SmartParkingApplication(LocationProvider location) {
        this(AuthClient.fromEnvironment(), location);
    }
    SmartParkingApplication(AuthClient auth) { this(auth, LocationProvider.windows()); }
    private SmartParkingApplication(AuthClient auth, LocationProvider location) {
        this.auth = auth;
        this.location = location;
    }

    @Override public void start(Stage stage) {
        var scene = new Scene(root, 1180, 740);
        scene.getStylesheets().add(getClass().getResource("parking.css").toExternalForm());
        stage.setTitle("Smart Parking");
        stage.setMinWidth(740); stage.setMinHeight(520); stage.setScene(scene);
        showWelcome(""); stage.show();
    }

    private void showWelcome(String status) {
        sessionExpiry.stop();
        root.setDisable(false);
        clearPasswords();
        session = null; sessionGeneration++; routes.clear(); root.setLeft(null);
        authStatus = Ui.label(status, "hint"); authStatus.setId("authStatus");
        authStatus.managedProperty().bind(authStatus.textProperty().isNotEmpty());
        var login = Ui.button("Σύνδεση", "primary", "login", () -> showAuth(false, ""));
        var register = Ui.button("Δημιουργία λογαριασμού", "secondary", "register", () -> showAuth(true, ""));
        login.setMaxWidth(Double.MAX_VALUE); register.setMaxWidth(Double.MAX_VALUE);
        var body = new VBox(13, Ui.mark(), Ui.label("Καλώς ήρθες στο Smart Parking", "page-title"),
                Ui.label("Βρες διαθέσιμες θέσεις, κλείσε εύκολα και διαχειρίσου τις κρατήσεις σου.", "lead"),
                authStatus, login, register);
        body.getStyleClass().add("login-body");
        var box = new VBox(body); box.getStyleClass().add("login-card"); box.setMaxSize(440, Region.USE_PREF_SIZE);
        var content = new StackPane(box); content.setAlignment(Pos.CENTER_LEFT); content.getStyleClass().add("login-layout");
        root.setCenter(Ui.panorama(content, "login-panorama"));
        Platform.runLater(login::requestFocus);
    }

    private void showAuth(boolean registration, String status) {
        this.registration = registration;
        authStatus = Ui.label(status, "hint"); authStatus.setId("authStatus");
        authStatus.managedProperty().bind(authStatus.textProperty().isNotEmpty());
        nameField = new TextField(); nameField.setPromptText("Ονοματεπώνυμο");
        emailField = new TextField(); emailField.setPromptText("email@example.com");
        passwordField = new PasswordField(); passwordField.setPromptText("Κωδικός πρόσβασης");
        confirmationField = new PasswordField(); confirmationField.setPromptText("Επιβεβαίωση κωδικού");
        nameField.setId("authName");
        emailField.setId("authEmail");
        passwordField.setId("authPassword");
        confirmationField.setId("authConfirmation");
        var form = new VBox(10, Ui.label(registration ? "Δημιουργία λογαριασμού" : "Σύνδεση", "page-title"));
        if (registration) form.getChildren().add(Ui.field("Ονοματεπώνυμο", nameField));
        form.getChildren().addAll(Ui.field("Email", emailField), Ui.field("Κωδικός πρόσβασης", passwordField));
        if (registration) form.getChildren().add(Ui.field("Επιβεβαίωση κωδικού", confirmationField));
        var submit = Ui.button(registration ? "Δημιουργία λογαριασμού" : "Σύνδεση", "primary", "submitAuth", this::submitAuth);
        submit.setMaxWidth(Double.MAX_VALUE);
        submit.setDefaultButton(true);
        var back = Ui.button("Πίσω", "secondary", "back", () -> showWelcome("")); back.setMaxWidth(Double.MAX_VALUE);
        form.getChildren().addAll(authStatus, submit, back); form.getStyleClass().add("login-body");
        var box = new VBox(form); box.getStyleClass().add("login-card"); box.setMaxSize(440, Region.USE_PREF_SIZE);
        var content = new StackPane(box); content.setAlignment(Pos.CENTER_LEFT); content.getStyleClass().add("login-layout");
        var scroll = Ui.scroll(content);
        scroll.setFitToHeight(true);
        scroll.getStyleClass().add("auth-scroll");
        root.setCenter(Ui.panorama(scroll, "login-panorama"));
        Platform.runLater((registration ? nameField : emailField)::requestFocus);
    }

    private void submitAuth() {
        var validation = validateAuth();
        if (validation != null) { authStatus.setText(validation); return; }
        root.setDisable(true);
        authStatus.setText(registration ? "Δημιουργείται ο λογαριασμός…" : "Γίνεται σύνδεση…");
        long generation = sessionGeneration;
        var operation = registration ? auth.register(nameField.getText().strip(), emailField.getText().strip(), passwordField.getText(), confirmationField.getText())
                : auth.login(emailField.getText().strip(), passwordField.getText());
        operation.whenCompleteAsync((identity, error) -> {
            if (generation != sessionGeneration) {
                if (identity != null) auth.logout(identity.token());
                return;
            }
            root.setDisable(false);
            if (error != null) {
                authStatus.setText(AuthClient.errorMessage(error, registration));
                passwordField.requestFocus();
                return;
            }
            clearPasswords();
            session = identity;
            openSession(identity.name());
            long remaining = java.time.Duration.between(java.time.Instant.now(), identity.expiresAt()).toMillis();
            sessionExpiry.setDuration(javafx.util.Duration.millis(Math.max(1, remaining)));
            sessionExpiry.setOnFinished(e -> showWelcome("Η συνεδρία έληξε. Συνδέσου ξανά."));
            sessionExpiry.playFromStart();
        }, Platform::runLater);
    }

    private String validateAuth() {
        if (registration && nameField.getText().strip().length() < 2) return "Συμπλήρωσε το ονοματεπώνυμό σου.";
        if (!emailField.getText().strip().matches("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$")) return "Συμπλήρωσε έγκυρο email.";
        if (passwordField.getText().isEmpty()) return "Συμπλήρωσε τον κωδικό πρόσβασης.";
        if (registration && passwordField.getText().length() < 8) return "Ο κωδικός πρέπει να έχει τουλάχιστον 8 χαρακτήρες.";
        if (registration && !passwordField.getText().equals(confirmationField.getText())) return "Οι κωδικοί πρόσβασης δεν ταιριάζουν.";
        return null;
    }

    private void clearPasswords() {
        if (passwordField != null) passwordField.clear();
        if (confirmationField != null) confirmationField.clear();
    }

    private void logout(Label status) {
        var identity = session;
        root.setDisable(true);
        auth.logout(identity.token()).whenCompleteAsync((result, error) -> {
            if (session != identity) return;
            if (error == null) {
                showWelcome("");
            } else {
                root.setDisable(false);
                status.setText("Η αποσύνδεση απέτυχε. Δοκίμασε ξανά.");
            }
        }, Platform::runLater);
    }

    @Override public void stop() { sessionExpiry.stop(); clearPasswords(); session = null; sessionGeneration++; }

    private void openSession(String name) {
        long generation = ++sessionGeneration;
        var brand = new HBox(9, Ui.mark(), Ui.label("Smart Parking", "brand-name")); brand.setAlignment(Pos.CENTER_LEFT);
        var spacer = new Region(); VBox.setVgrow(spacer, Priority.ALWAYS);
        var user = Ui.label(name, "profile-name"); user.setId("profileName"); user.setGraphic(Icons.of(Icons.Symbol.USER, 18));
        var logoutStatus = Ui.label("", "hint");
        logoutStatus.managedProperty().bind(logoutStatus.textProperty().isNotEmpty());
        var signOut = Ui.button("Αποσύνδεση", "rail-action", "logout", () -> logout(logoutStatus));
        signOut.setGraphic(Icons.of(Icons.Symbol.LOGOUT, 18));
        var sidebar = new VBox(8); sidebar.getStyleClass().add("rail"); sidebar.setId("sidebar");
        sidebar.prefWidthProperty().bind(javafx.beans.binding.Bindings.when(root.widthProperty().lessThan(930)).then(150).otherwise(196));
        sidebar.setMinWidth(Region.USE_PREF_SIZE); sidebar.setMaxWidth(Region.USE_PREF_SIZE);
        var pages = new ArrayList<Region>(); var viewport = Ui.scroll(null);
        java.util.function.IntConsumer navigate = index -> {
            if (generation != sessionGeneration) return;
            viewport.setContent(index == 0 ? null : pages.get(index)); root.setCenter(index == 0 ? pages.get(0) : viewport); viewport.setVvalue(0);
            for (int i = 0; i < routes.size(); i++) routes.get(i).pseudoClassStateChanged(javafx.css.PseudoClass.getPseudoClass("current"), i == index);
            if (index == 2) ((MyBookings) pages.get(2)).refresh();
        };
        Runnable expired = () -> Platform.runLater(() -> {
            if (generation == sessionGeneration) showWelcome("Η συνεδρία έληξε. Συνδέσου ξανά.");
        });
        var api = ParkingApi.fromEnvironment(session::token, expired);
        var nearby = NearbyApi.fromEnvironment(session::token, expired);
        Runnable finish = () -> {
            if (generation != sessionGeneration) return;
            routes.get(1).setDisable(true);
            navigate.accept(2);
        };
        java.util.function.BiConsumer<ParkingApi.Booking, String> openHold = (booking, title) -> {
            if (generation != sessionGeneration) return;
            if (!booking.pending()) {
                finish.run();
                return;
            }
            pages.set(1, new CheckoutView(api, booking, title, sidebar::setDisable, finish));
            routes.get(1).setText("Πληρωμή");
            routes.get(1).setDisable(false);
            navigate.accept(1);
        };
        var history = new MyBookings(api, () -> navigate.accept(0), openHold);
        var form = new BookingForm(api, () -> {
            navigate.accept(0);
            ((SearchView) pages.getFirst()).refreshAvailability();
        }, sidebar::setDisable, openHold);
        var search = new SearchView(api, nearby, location, (lot, space, hours) -> {
            form.choose(lot, space, hours);
            pages.set(1, form);
            routes.get(1).setText("Φόρμα κράτησης");
            routes.get(1).setDisable(false);
            navigate.accept(1);
        });
        pages.addAll(List.of(search, form, history));
        String[] labels = {"Αναζήτηση", "Φόρμα κράτησης", "Οι κρατήσεις μου"};
        for (int i = 0; i < labels.length; i++) { int index = i; var button = Ui.button(labels[i], "nav", "nav" + i, () -> navigate.accept(index)); button.setGraphic(Icons.of(switch (index) { case 0 -> Icons.Symbol.SEARCH; case 1 -> Icons.Symbol.FORM; default -> Icons.Symbol.BOOKINGS; }, 20)); button.setMaxWidth(Double.MAX_VALUE); button.setWrapText(true); button.setAlignment(Pos.CENTER_LEFT); routes.add(button); }
        routes.get(1).setDisable(true); routes.get(1).visibleProperty().bind(routes.get(1).disableProperty().not()); routes.get(1).managedProperty().bind(routes.get(1).visibleProperty());
        sidebar.getChildren().add(brand); VBox.setMargin(brand, new Insets(4, 0, 31, 0)); sidebar.getChildren().addAll(routes); sidebar.getChildren().addAll(spacer, new Separator(), user, logoutStatus, signOut);
        root.setLeft(sidebar); root.setCenter(viewport); navigate.accept(0); search.search();
    }

    public static void main(String[] args) { launch(args); }
}
