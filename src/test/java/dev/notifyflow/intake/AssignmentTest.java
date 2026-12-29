package dev.notifyflow.intake;

import org.junit.jupiter.api.Test;
import java.time.Instant;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;

class AssignmentTest {
    @Test
    void normalizesToPostgresPrecisionBeforeDeduplication() {
        var id = UUID.randomUUID();
        var first = new Assignment(id, "TASK_ASSIGNED", "u", "T-12", " Review ",
                Instant.parse("2026-01-01T00:00:00.123456789Z"), null);
        var replay = new Assignment(id, "TASK_ASSIGNED", "u", "T-12", "Review",
                Instant.parse("2026-01-01T00:00:00.123456Z"), null);
        assertThat(first).isEqualTo(replay);
    }
}
