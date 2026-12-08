package dev.smartparking.auth;

import java.time.Instant;

public final class AuthModels {
    private AuthModels() { }

    public record User(long id, String name, String email, String passwordHash,
                       int failedLoginCount, Instant lockedUntil) { }

    public record Session(long userId, String name, Instant expiresAt) { }
}
