package com.opspilot.diagnosis.service.impl;

import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verify;

import com.opspilot.diagnosis.dto.DiagnosisFeedbackRequest;
import com.opspilot.diagnosis.entity.DiagnosisFeedbackEntity;
import com.opspilot.diagnosis.entity.DiagnosisTaskEntity;
import com.opspilot.diagnosis.repository.DiagnosisFeedbackRepository;
import com.opspilot.diagnosis.repository.DiagnosisTaskRepository;
import com.opspilot.event.dto.AlertAcceptedEvent;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class DiagnosisFeedbackServiceImplTest {

    @Mock
    private DiagnosisTaskRepository taskRepository;

    @Mock
    private DiagnosisFeedbackRepository feedbackRepository;

    @Test
    void inserts_first_feedback_and_updates_duplicate_session_feedback() {
        DiagnosisTaskEntity task = DiagnosisTaskEntity.pending(AlertAcceptedEvent.create(42L, "checkout"));
        given(taskRepository.selectById(9L)).willReturn(task);
        var service = new DiagnosisFeedbackServiceImpl(taskRepository, feedbackRepository);
        DiagnosisFeedbackEntity existing = DiagnosisFeedbackEntity.create(
            9L,
            "browser-session-1",
            DiagnosisFeedbackEntity.Rating.HELPFUL,
            "命中了根因"
        );
        given(feedbackRepository.selectByDiagnosisTaskIdAndSessionId(9L, "browser-session-1"))
            .willReturn(Optional.empty(), Optional.of(existing));

        service.save(9L, new DiagnosisFeedbackRequest(
            "browser-session-1",
            DiagnosisFeedbackEntity.Rating.HELPFUL,
            "命中了根因"
        ));

        service.save(9L, new DiagnosisFeedbackRequest(
            "browser-session-1",
            DiagnosisFeedbackEntity.Rating.NOT_HELPFUL,
            "证据不够"
        ));

        verify(feedbackRepository).insert(org.mockito.ArgumentMatchers.any(DiagnosisFeedbackEntity.class));
        verify(feedbackRepository).updateById(existing);
        org.assertj.core.api.Assertions.assertThat(existing.rating())
            .isEqualTo(DiagnosisFeedbackEntity.Rating.NOT_HELPFUL);
        org.assertj.core.api.Assertions.assertThat(existing.comment()).isEqualTo("证据不够");
    }
}
