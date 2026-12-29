package dev.notifyflow.messaging;

import java.util.UUID;
import dev.notifyflow.intake.Assignment;

record EventReference(int version, UUID eventId, String recipientId, String type) {
    boolean validFor(String key) {
        return version == 1 && eventId != null && recipientId != null &&
                recipientId.equals(key) && dev.notifyflow.intake.NotificationType.supports(type);
    }

    boolean matches(Assignment event) {
        return eventId.equals(event.eventId()) && recipientId.equals(event.recipientId())
                && type.equals(event.type());
    }
}
