package dev.smartparking.backend;

import java.time.OffsetDateTime;

public record Booking(long id, long spaceId, OffsetDateTime startAt, OffsetDateTime endAt,
        String status, OffsetDateTime expiresAt, int amountCents) {}
