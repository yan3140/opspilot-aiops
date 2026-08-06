package com.opspilot.knowledge.entity;

import static org.assertj.core.api.Assertions.assertThat;

import com.opspilot.knowledge.dto.KnowledgeIndexTaskStatus;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class KnowledgeIndexTaskEntityTest {

    @Test
    void shouldBackOffThenMoveToDeadLetterAndAllowExplicitReplay() {
        KnowledgeIndexTaskEntity task = KnowledgeIndexTaskEntity.index(7L, UUID.randomUUID());

        task.claim("worker-1");
        assertThat(task.recordFailure("embedding unavailable")).isFalse();
        assertThat(task.status()).isEqualTo(KnowledgeIndexTaskStatus.RETRY_WAIT);

        task.claim("worker-2");
        assertThat(task.recordFailure("embedding unavailable")).isFalse();
        task.claim("worker-3");
        assertThat(task.recordFailure("embedding unavailable")).isTrue();
        assertThat(task.status()).isEqualTo(KnowledgeIndexTaskStatus.DEAD_LETTER);

        task.replay();

        assertThat(task.status()).isEqualTo(KnowledgeIndexTaskStatus.PENDING);
    }
}
