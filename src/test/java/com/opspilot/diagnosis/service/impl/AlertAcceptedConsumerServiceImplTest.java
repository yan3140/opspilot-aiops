package com.opspilot.diagnosis.service.impl;

import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;

import com.opspilot.diagnosis.repository.DiagnosisTaskRepository;
import com.opspilot.diagnosis.entity.DiagnosisTaskEntity;
import com.opspilot.event.dto.AlertAcceptedEvent;
import com.opspilot.progress.service.ProgressEventService;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class AlertAcceptedConsumerServiceImplTest {

    @Mock
    private DiagnosisTaskRepository diagnosisTaskRepository;

    @Mock
    private ProgressEventService progressEventService;

    @Test
    void creates_initial_progress_event_through_progress_service() {
        var service = new AlertAcceptedConsumerServiceImpl(diagnosisTaskRepository, progressEventService);
        org.mockito.BDDMockito.given(diagnosisTaskRepository.selectBySourceEventId(org.mockito.ArgumentMatchers.any()))
            .willReturn(Optional.empty());

        service.consume(new AlertAcceptedEvent(UUID.randomUUID(), 42L, "checkout"));

        verify(diagnosisTaskRepository).insert(org.mockito.ArgumentMatchers.any(DiagnosisTaskEntity.class));
        verify(progressEventService).append(
            org.mockito.ArgumentMatchers.any(),
            eq("DIAGNOSIS_CREATED"),
            org.mockito.ArgumentMatchers.argThat(payload -> "诊断任务已创建".equals(payload.get("message")))
        );
    }
}
