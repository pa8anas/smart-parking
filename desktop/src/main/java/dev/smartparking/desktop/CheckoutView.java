package dev.smartparking.desktop;

import dev.smartparking.desktop.ParkingApi.Booking;
import dev.smartparking.desktop.ParkingApi.PaymentOutcome;
import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.Separator;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.VBox;

import java.math.BigDecimal;
import java.text.NumberFormat;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Locale;
import java.util.function.Consumer;

final class CheckoutView extends VBox {
    private enum Action { REFRESH, PAY, DECLINE, CANCEL }

    private final ParkingApi api;
    private final Consumer<Boolean> busy;
    private final Runnable done;
    private final PauseTransition expiry = new PauseTransition();
    private final Label feedback = Ui.label("", "hint");
    private final VBox actions = new VBox(10);
    private final Button retry;
    private Booking hold;
    private Action failedAction;
    private boolean submitting;

    CheckoutView(ParkingApi api, Booking hold, String title, Consumer<Boolean> busy, Runnable done) {
        super(16);
        this.api = api;
        this.hold = hold;
        this.busy = busy;
        this.done = done;
        getStyleClass().add("page");

        var heading = Ui.label("Σύνοψη δέσμευσης", "page-title");
        var place = Ui.label(title, "summary-name");
        place.setGraphic(Icons.of(Icons.Symbol.PIN, 23));
        var summary = Ui.card(Ui.label("Προσωρινή δέσμευση", "section-title"), place,
                Ui.bookingStatus(hold), new Separator(), Ui.detail("Άφιξη", Ui.bookingTime(hold.startAt())),
                Ui.detail("Αναχώρηση", Ui.bookingTime(hold.endAt())), Ui.label("Αρ. κράτησης  #" + hold.id(), "hint"));
        summary.getStyleClass().add("summary");
        var caption = Ui.label("Ποσό κράτησης", "section-title");
        var euros = NumberFormat.getCurrencyInstance(Locale.forLanguageTag("el-GR"));
        var amount = Ui.label(euros.format(BigDecimal.valueOf(hold.amountCents(), 2)), "payment-total");
        amount.setId("checkoutAmount");
        var deadline = Ui.label("Η δέσμευση λήγει στις " + Ui.deadline(hold.expiresAt()) + ".", "hint");
        var cancel = Ui.button("Ακύρωση δέσμευσης", "secondary", "cancelHold", () -> execute(Action.CANCEL));
        var pay = Ui.button("Επιτυχής πληρωμή", "primary", "paySuccess", () -> execute(Action.PAY));
        var decline = Ui.button("Απόρριψη πληρωμής", "secondary", "payDecline", () -> execute(Action.DECLINE));
        var proceed = Ui.button("Συνέχεια στην πληρωμή", "primary", "continuePayment", () -> {
            setId("paymentPanel");
            heading.setText("Δοκιμαστική πληρωμή");
            caption.setText("Ποσό δοκιμαστικής πληρωμής");
            actions.getChildren().setAll(Ui.label("Επίλεξε το αποτέλεσμα της προσομοίωσης. Δεν γίνεται πραγματική χρέωση.", "hint"),
                    pay, decline, cancel);
            Platform.runLater(pay::requestFocus);
        });
        setId("holdSummary");
        for (var button : new Button[] {proceed, cancel, pay, decline}) {
            button.setMaxWidth(Double.MAX_VALUE);
            button.setWrapText(true);
        }
        actions.getChildren().addAll(proceed, cancel);
        feedback.setId("checkoutFeedback");
        feedback.managedProperty().bind(feedback.textProperty().isNotEmpty());
        retry = Ui.button("Επανάληψη", "primary", "retryCheckout", () -> execute(failedAction));
        Ui.visible(retry, false);
        var payment = Ui.card(caption, amount, deadline, new Separator(), actions, feedback, retry);
        payment.setMaxHeight(USE_PREF_SIZE);
        summary.setMaxHeight(USE_PREF_SIZE);
        getChildren().addAll(Ui.panorama(heading, "section-banner"), Ui.columns(widthProperty(), summary, payment, 51));

        expiry.setOnFinished(event -> execute(Action.REFRESH));
        sceneProperty().addListener((obs, before, scene) -> {
            expiry.stop();
            if (scene != null && !submitting && failedAction == null) scheduleRefresh();
        });
    }

    private void scheduleRefresh() {
        var deadline = OffsetDateTime.parse(hold.expiresAt()).toInstant();
        long millis = Duration.between(Instant.now(), deadline).toMillis();
        expiry.setDuration(javafx.util.Duration.millis(Math.max(500, millis + 100)));
        expiry.playFromStart();
    }

    private void execute(Action action) {
        if (submitting || action == null) return;
        submitting = true;
        expiry.stop();
        busy.accept(true);
        actions.setDisable(true);
        retry.setDisable(true);
        feedback.setText(action == Action.REFRESH ? "Έλεγχος δέσμευσης…" : "Καταχώριση αποτελέσματος…");
        var request = switch (action) {
            case REFRESH -> api.booking(hold.id());
            case PAY -> api.pay(hold.id(), PaymentOutcome.SUCCEEDED);
            case DECLINE -> api.pay(hold.id(), PaymentOutcome.FAILED);
            case CANCEL -> api.cancel(hold.id());
        };
        request.whenCompleteAsync((booking, error) -> {
            submitting = false;
            busy.accept(false);
            if (getScene() == null) return;
            if (error != null) {
                if (action != Action.REFRESH && ParkingApi.isConflict(error)) {
                    execute(Action.REFRESH);
                    return;
                }
                failedAction = action;
                feedback.setText("Δεν επιβεβαιώθηκε η κατάσταση της δέσμευσης. Πάτησε «Επανάληψη» για την ίδια κράτηση.");
                retry.setDisable(false);
                Ui.visible(retry, true);
                retry.requestFocus();
                return;
            }
            if (!booking.pending()) {
                done.run();
                return;
            }
            hold = booking;
            failedAction = null;
            actions.setDisable(false);
            Ui.visible(retry, false);
            feedback.setText("");
            scheduleRefresh();
        }, Platform::runLater);
    }
}
