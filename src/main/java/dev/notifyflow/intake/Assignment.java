package dev.notifyflow.intake;

import jakarta.validation.constraints.*;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

public record Assignment(
        @NotNull UUID eventId,
        @NotNull @Pattern(regexp = "TASK_ASSIGNED|COMMENT_MENTIONED|TASK_DUE") String type,
        @NotNull @Pattern(regexp = "[a-zA-Z0-9_-]{1,64}") String recipientId,
        @NotNull @Pattern(regexp = "[a-zA-Z0-9_-]{1,64}") String taskId,
        @NotBlank @Size(max = 160) @Pattern(regexp = "[^\\p{Cntrl}]+") String taskTitle,
        @NotNull Instant occurredAt, Instant deliverAt) {

    public Assignment {
        // PostgreSQL timestamps have microsecond resolution.
        if (occurredAt != null) occurredAt = occurredAt.truncatedTo(ChronoUnit.MICROS);
        if (deliverAt != null) deliverAt = deliverAt.truncatedTo(ChronoUnit.MICROS);
        if (taskTitle != null) taskTitle = taskTitle.strip();
    }

    public String message() {
        return NotificationType.valueOf(type).body(taskId, taskTitle);
    }
}
