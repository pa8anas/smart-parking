package dev.smartparking.desktop;

import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

final class AuthClient {
    record Session(long userId, String name, String email, String token, Instant expiresAt) {
        boolean expired() { return !expiresAt.isAfter(Instant.now()); }
    }

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(4)).build();
    private final JsonMapper json = JsonMapper.builder().build();
    private final String baseUrl;

    AuthClient(String baseUrl) { this.baseUrl = baseUrl.strip().replaceAll("/+$", ""); }

    static AuthClient fromEnvironment() {
        return new AuthClient(System.getenv().getOrDefault("AUTH_SERVICE_URL", "http://localhost:8083"));
    }

    CompletableFuture<Session> login(String email, String password) {
        return authenticate("login", new Credentials(email, password));
    }

    CompletableFuture<Session> register(String name, String email, String password, String confirmation) {
        return authenticate("register", new Registration(name, email, password, confirmation));
    }

    CompletableFuture<Void> logout(String token) {
        return http.sendAsync(request("/api/auth/logout", token)
                        .POST(HttpRequest.BodyPublishers.noBody()).build(),
                        HttpResponse.BodyHandlers.discarding())
                .thenApply(response -> {
                    if (response.statusCode() != 204 && response.statusCode() != 401)
                        throw new AuthError(response.statusCode());
                    return null;
                });
    }

    static String errorMessage(Throwable error, boolean registration) {
        while (error instanceof CompletionException && error.getCause() != null) error = error.getCause();
        if (error instanceof AuthError auth) {
            return switch (auth.status) {
                case 400 -> registration ? "Η εγγραφή δεν ολοκληρώθηκε. Έλεγξε τα στοιχεία σου."
                        : "Η σύνδεση απέτυχε. Έλεγξε το email και τον κωδικό σου ή δοκίμασε ξανά αργότερα.";
                case 401 -> "Το email ή ο κωδικός πρόσβασης δεν είναι σωστά.";
                case 409 -> "Υπάρχει ήδη λογαριασμός με αυτό το email.";
                case 429 -> "Πολλές προσπάθειες. Περιμένετε λίγο και δοκιμάστε ξανά.";
                default -> "Η υπηρεσία σύνδεσης δεν είναι διαθέσιμη. Δοκιμάστε ξανά.";
            };
        }
        return "Δεν ήταν δυνατή η επικοινωνία με την υπηρεσία σύνδεσης.";
    }

    private CompletableFuture<Session> authenticate(String operation, Object payload) {
        return http.sendAsync(request("/api/auth/" + operation, null)
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(payload))).build(),
                        HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8))
                .thenApply(response -> {
                    if (response.statusCode() != 200 && response.statusCode() != 201)
                        throw new AuthError(response.statusCode());
                    var node = json.readTree(response.body());
                    return new Session(node.path("userId").asLong(), node.path("name").asString(""),
                            node.path("email").asString(""), node.path("token").asString(""),
                            Instant.parse(node.path("expiresAt").asString()));
                });
    }

    private HttpRequest.Builder request(String path, String token) {
        var builder = HttpRequest.newBuilder(URI.create(baseUrl + path))
                .timeout(Duration.ofSeconds(12)).header("Accept", "application/json");
        if (token != null) builder.header("Authorization", "Bearer " + token);
        return builder;
    }

    private record Credentials(String email, String password) {}
    private record Registration(String name, String email, String password, String passwordConfirmation) {}
    private static final class AuthError extends RuntimeException {
        final int status;
        AuthError(int status) { this.status = status; }
    }
}
