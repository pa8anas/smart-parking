package dev.smartparking.occupancy;

import java.time.OffsetDateTime;
import java.util.UUID;

record Observation(UUID eventId, long spaceId, OffsetDateTime measuredAt, State state, String source) {
    enum State { FREE, OCCUPIED }

    boolean validFor(String topic) {
        return eventId != null && spaceId > 0 && measuredAt != null
                && measuredAt.getYear() >= 1 && measuredAt.getYear() <= 9999 && state != null
                && source != null && !source.isBlank() && source.length() <= 128
                && source.chars().noneMatch(Character::isISOControl)
                && topic.equals("smart-parking/v1/spaces/" + spaceId + "/occupancy");
    }
}
