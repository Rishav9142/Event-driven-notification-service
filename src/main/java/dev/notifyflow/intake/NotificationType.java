package dev.notifyflow.intake;

import java.util.Arrays;

public enum NotificationType {
    TASK_ASSIGNED("Task assigned", "You have been assigned %s."),
    COMMENT_MENTIONED("New mention", "You were mentioned in a comment on %s."),
    TASK_DUE("Task reminder", "Your task %s is due soon.");

    private final String heading;
    private final String template;

    NotificationType(String heading, String template) {
        this.heading = heading;
        this.template = template;
    }

    public String subject(String taskId) {
        return heading + ": " + taskId;
    }

    public String body(String taskId, String title) {
        return template.formatted(taskId) + " " + title;
    }

    public static boolean supports(String value) {
        return Arrays.stream(values()).anyMatch(t -> t.name().equals(value));
    }
}
