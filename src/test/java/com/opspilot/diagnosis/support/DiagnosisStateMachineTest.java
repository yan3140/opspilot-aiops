package com.opspilot.diagnosis.support;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.opspilot.diagnosis.dto.DiagnosisStatus;
import org.junit.jupiter.api.Test;

class DiagnosisStateMachineTest {

    private final DiagnosisStateMachine stateMachine = new DiagnosisStateMachine();

    @Test
    void follows_the_only_successful_diagnosis_path_in_order() {
        DiagnosisStatus status = DiagnosisStatus.PENDING;

        status = stateMachine.transition(status, DiagnosisStatus.COLLECTING_EVIDENCE);
        status = stateMachine.transition(status, DiagnosisStatus.RETRIEVING_KNOWLEDGE);
        status = stateMachine.transition(status, DiagnosisStatus.REASONING);
        status = stateMachine.transition(status, DiagnosisStatus.SUCCEEDED);

        assertThat(status).isEqualTo(DiagnosisStatus.SUCCEEDED);
    }

    @Test
    void allows_failure_terminals_from_non_terminal_states_and_never_leaves_a_terminal_state() {
        assertThat(stateMachine.transition(DiagnosisStatus.PENDING, DiagnosisStatus.DEGRADED))
            .isEqualTo(DiagnosisStatus.DEGRADED);
        assertThat(stateMachine.transition(DiagnosisStatus.REASONING, DiagnosisStatus.FAILED))
            .isEqualTo(DiagnosisStatus.FAILED);

        assertThatThrownBy(() -> stateMachine.transition(
            DiagnosisStatus.SUCCEEDED,
            DiagnosisStatus.COLLECTING_EVIDENCE
        )).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> stateMachine.transition(
            DiagnosisStatus.DEGRADED,
            DiagnosisStatus.REASONING
        )).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> stateMachine.transition(
            DiagnosisStatus.FAILED,
            DiagnosisStatus.PENDING
        )).isInstanceOf(IllegalStateException.class);
    }
}
