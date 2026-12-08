package dev.smartparking.auth;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/auth")
public class AuthController {
    private final AuthService service;

    public AuthController(AuthService service) {
        this.service = service;
    }

    @PostMapping("/register")
    public ResponseEntity<SessionResponse> register(@Valid @RequestBody RegisterRequest request) {
        if (!request.password().equals(request.passwordConfirmation())) {
            throw new AuthService.InvalidRegistrationException();
        }
        return ResponseEntity.status(HttpStatus.CREATED).body(toResponse(
                service.register(request.name(), request.email(), request.password())));
    }

    @PostMapping("/login")
    public SessionResponse login(@Valid @RequestBody LoginRequest request) {
        return toResponse(service.login(request.email(), request.password()));
    }

    @PostMapping("/logout")
    public ResponseEntity<Void> logout(@RequestHeader(value = "Authorization", required = false) String authorization) {
        String token = bearerToken(authorization);
        if (token == null || service.introspect(token).isEmpty()) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        service.logout(token);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/introspect")
    public ResponseEntity<IntrospectResponse> introspect(
            @RequestHeader(value = "Authorization", required = false) String authorization) {
        String token = bearerToken(authorization);
        if (token == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        return service.introspect(token)
                .map(session -> ResponseEntity.ok(new IntrospectResponse(true, session.userId(), session.name())))
                .orElseGet(() -> ResponseEntity.status(HttpStatus.UNAUTHORIZED).build());
    }

    private static String bearerToken(String authorization) {
        if (authorization == null || !authorization.startsWith("Bearer ")) return null;
        String token = authorization.substring(7).trim();
        return token.isEmpty() ? null : token;
    }

    private static SessionResponse toResponse(AuthService.LoginResult result) {
        return new SessionResponse(result.userId(), result.name(), result.email(), result.token(), result.expiresAt());
    }

    public record RegisterRequest(@NotBlank @Size(min = 2, max = 100) String name,
                                  @NotBlank @Email @Size(max = 320) String email,
                                  @NotBlank @Size(min = 8, max = 200) String password,
                                  @NotBlank @Size(min = 8, max = 200) String passwordConfirmation) {
        @Override public String toString() { return "RegisterRequest[redacted]"; }
    }
    public record LoginRequest(@NotBlank @Email @Size(max = 320) String email,
                               @NotBlank String password) {
        @Override public String toString() { return "LoginRequest[redacted]"; }
    }
    public record SessionResponse(long userId, String name, String email, String token, Instant expiresAt) {
        @Override public String toString() { return "SessionResponse[userId=" + userId + "]"; }
    }
    public record IntrospectResponse(boolean active, long userId, String name) { }
}
