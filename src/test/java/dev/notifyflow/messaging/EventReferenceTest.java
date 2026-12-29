package dev.notifyflow.messaging;

import org.junit.jupiter.api.Test;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;

class EventReferenceTest {
    @Test
    void keyMustMatchRecipient() {
        var ref = new EventReference(1, UUID.randomUUID(), "user-42", "TASK_ASSIGNED");
        assertThat(ref.validFor("user-42")).isTrue();
        assertThat(ref.validFor("user-43")).isFalse();
        assertThat(ref.validFor(null)).isFalse();
    }

    @Test
    void rejectsUnknownVersionsAndMissingIds() {
        assertThat(new EventReference(2, UUID.randomUUID(), "u", "TASK_ASSIGNED").validFor("u")).isFalse();
        assertThat(new EventReference(1, null, "u", "TASK_ASSIGNED").validFor("u")).isFalse();
    }
}
