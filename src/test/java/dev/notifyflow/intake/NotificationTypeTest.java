package dev.notifyflow.intake;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import java.util.Arrays;

class NotificationTypeTest {
    @Test
    void typesHaveDistinctSubjects() {
        assertThat(Arrays.stream(NotificationType.values()).map(type -> type.subject("T-1")).distinct().count())
                .isEqualTo(3);
    }

    @Test
    void acceptsOnlyKnownTypes() {
        assertThat(NotificationType.supports("COMMENT_MENTIONED")).isTrue();
        assertThat(NotificationType.supports(null)).isFalse();
        assertThat(NotificationType.supports("OTHER")).isFalse();
    }

    @Test
    void treatsTitlesAsPlainText() {
        assertThat(NotificationType.TASK_DUE.body("T-9", "100% done %s"))
                .isEqualTo("Your task T-9 is due soon. 100% done %s");
    }
}
