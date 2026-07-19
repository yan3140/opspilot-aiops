package com.opspilot.diagnosis.entity;

import static org.assertj.core.api.Assertions.assertThat;

import com.opspilot.diagnosis.dto.DiagnosisStatus;
import com.opspilot.diagnosis.support.DiagnosisStateMachine;
import com.opspilot.event.dto.AlertAcceptedEvent;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class DiagnosisTaskEntityTest {

    @Test
    void applies_valid_state_transitions_and_records_lifecycle_timestamps() {
        DiagnosisTaskEntity task = DiagnosisTaskEntity.pending(
            new AlertAcceptedEvent(UUID.randomUUID(), 42L, "checkout")
        );
        DiagnosisStateMachine stateMachine = new DiagnosisStateMachine();

        task.transitionTo(DiagnosisStatus.COLLECTING_EVIDENCE, stateMachine, null);

        assertThat(task.status()).isEqualTo(DiagnosisStatus.COLLECTING_EVIDENCE);
        assertThat(task.startedAt()).isNotNull();
        assertThat(task.completedAt()).isNull();

        task.transitionTo(DiagnosisStatus.FAILED, stateMachine, "Prometheus unavailable");

        assertThat(task.status()).isEqualTo(DiagnosisStatus.FAILED);
        assertThat(task.completedAt()).isNotNull();
        assertThat(task.failureReason()).isEqualTo("Prometheus unavailable");
    }
}
