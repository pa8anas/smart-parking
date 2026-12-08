package dev.smartparking.desktop;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

final class ParkingApi {
    record Lot(
            long id, String name, String address, String city, Double latitude, Double longitude) {
        boolean hasCoordinates() {
            return latitude != null
                    && longitude != null
                    && Math.abs(latitude) < 85
                    && Math.abs(longitude) <= 180;
        }
    }

    record Space(long id, long parkingId, String label) {}

    record Booking(long id, long spaceId, String startAt, String endAt, String status, String expiresAt, int amountCents) {
        boolean pending() { return "PENDING_PAYMENT".equals(status); }

        boolean released() {
            return "CANCELLED".equals(status) || "REJECTED".equals(status) || "EXPIRED".equals(status);
        }

        String statusLabel() {
            return switch (status == null ? "" : status) {
                case "PENDING_PAYMENT" -> "Αναμονή πληρωμής";
                case "CONFIRMED" -> "Επιβεβαιωμένη";
                case "REJECTED" -> "Απορρίφθηκε";
                case "CANCELLED" -> "Ακυρώθηκε";
                case "EXPIRED" -> "Έληξε";
                default -> "Άγνωστη κατάσταση";
            };
        }
    }
    enum PaymentOutcome { SUCCEEDED, FAILED }

    record CreateBooking(long spaceId, String startAt, String endAt) {}

    private final HttpClient http =
            HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(4)).build();
    private final JsonMapper json = JsonMapper.builder().build();
    private final String parkingUrl;
    private final String bookingUrl;

    private final java.util.function.Supplier<String> token;
    private final Runnable expired;

    ParkingApi(
            String parkingUrl,
            String bookingUrl,
            java.util.function.Supplier<String> token,
            Runnable expired) {
        this.token = token;
        this.expired = expired;
        this.parkingUrl = parkingUrl.strip().replaceAll("/+$", "");
        this.bookingUrl = bookingUrl.strip().replaceAll("/+$", "");
    }

    static ParkingApi fromEnvironment(java.util.function.Supplier<String> token, Runnable expired) {
        return new ParkingApi(
                System.getenv().getOrDefault("PARKING_SERVICE_URL", "http://localhost:8081"),
                System.getenv().getOrDefault("BOOKING_SERVICE_URL", "http://localhost:8082"),
                token,
                expired);
    }

    CompletableFuture<List<Lot>> search(String query) {
        return get(parkingUrl + "/api/parkings?q=" + encode(query), Lot[].class)
                .thenApply(List::of);
    }

    CompletableFuture<List<Space>> spaces(long parkingId) {
        return get(parkingUrl + "/api/parkings/" + parkingId + "/spaces", Space[].class)
                .thenApply(List::of);
    }

    CompletableFuture<List<Booking>> bookings() {
        return send(bookingRequest("").GET().build(), 200, Booking[].class).thenApply(List::of);
    }

    private HttpRequest.Builder bookingRequest(String suffix) {
        return request(bookingUrl + "/api/bookings" + suffix)
                .header("Authorization", "Bearer " + token.get());
    }

    CompletableFuture<Booking> create(CreateBooking booking) {
        var body = HttpRequest.BodyPublishers.ofString(json.writeValueAsString(booking));
        return send(
                bookingRequest("").header("Content-Type", "application/json").POST(body).build(),
                201,
                Booking.class);
    }

    CompletableFuture<Booking> booking(long id) {
        return send(bookingRequest("/" + id).GET().build(), 200, Booking.class);
    }

    CompletableFuture<Booking> pay(long id, PaymentOutcome outcome) {
        var body = json.writeValueAsString(java.util.Map.of("outcome", outcome.name()));
        return send(bookingRequest("/" + id + "/pay").header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build(), 200, Booking.class);
    }

    CompletableFuture<Booking> cancel(long id) {
        return send(bookingRequest("/" + id + "/cancel").POST(HttpRequest.BodyPublishers.noBody()).build(),
                200, Booking.class);
    }

    private <T> CompletableFuture<T> get(String url, Class<T> type) {
        return send(request(url).GET().build(), 200, type);
    }

    private static HttpRequest.Builder request(String url) {
        return HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(10))
                .header("Accept", "application/json");
    }

    private <T> CompletableFuture<T> send(HttpRequest request, int expected, Class<T> type) {
        return http.sendAsync(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8))
                .thenApply(
                        response -> {
                            if (response.statusCode() != expected) {
                                if (response.statusCode() == 401
                                        && request.headers()
                                                .firstValue("Authorization")
                                                .isPresent()) expired.run();
                                throw new ServiceError(
                                        response.statusCode(), errorDetail(response.body()));
                            }
                            return json.readValue(response.body(), type);
                        });
    }

    private String errorDetail(String body) {
        try {
            return json.readTree(body).path("message").asString("");
        } catch (JacksonException ex) {
            return "";
        }
    }

    static String errorMessage(Throwable error, boolean submitting) {
        while (error instanceof CompletionException && error.getCause() != null) {
            error = error.getCause();
        }
        if (error instanceof ServiceError service) {
            return switch (service.status) {
                case 409 ->
                        "Η θέση είναι ήδη κρατημένη για μέρος ή όλο το διάστημα. Αλλάξτε ώρα ή"
                            + " θέση.";
                case 404 -> "Ο χώρος ή η θέση δεν βρέθηκε. Ανανεώστε την αναζήτηση.";
                case 503 -> "Ο κατάλογος θέσεων δεν είναι διαθέσιμος. Δοκιμάστε ξανά σε λίγο.";
                case 400 -> "Ελέγξτε τα στοιχεία. " + service.getMessage();
                default -> "Η υπηρεσία επέστρεψε σφάλμα HTTP " + service.status + ".";
            };
        }
        if (error instanceof JacksonException) {
            return "Η υπηρεσία επέστρεψε μη αναγνώσιμα δεδομένα.";
        }
        return submitting
                ? "Δεν επιβεβαιώθηκε η κράτηση. Ελέγξτε πρώτα την καρτέλα «Οι κρατήσεις μου»."
                : "Δεν ήταν δυνατή η επικοινωνία με την υπηρεσία. Ελέγξτε τη σύνδεση και δοκιμάστε"
                      + " ξανά.";
    }

    static boolean isConflict(Throwable ex) {
        while (ex instanceof CompletionException && ex.getCause() != null) ex = ex.getCause();
        return ex instanceof ServiceError service && service.status == 409;
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private static final class ServiceError extends RuntimeException {
        final int status;

        ServiceError(int status, String message) {
            super(message);
            this.status = status;
        }
    }
}
