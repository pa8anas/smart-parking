package dev.smartparking.payment;

import java.time.OffsetDateTime;

record Payment(long id, long bookingId, long userId, int amountCents, Outcome outcome, OffsetDateTime createdAt) {
    enum Outcome { SUCCEEDED, FAILED }
}
