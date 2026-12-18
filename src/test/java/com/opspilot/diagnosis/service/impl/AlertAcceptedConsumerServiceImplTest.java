package com.opspilot.diagnosis.service.impl;

import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.times;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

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
    void business_failure_does_not_pre_mark_the_event_and_retry_executes_again() {
        var service = new AlertAcceptedConsumerServiceImpl(diagnosisTaskRepository, progressEventService);
        when(diagnosisTaskRepository.selectBySourceEventId(any())).thenReturn(Optional.empty());
        when(diagnosisTaskRepository.insert(any(DiagnosisTaskEntity.class)))
            .thenThrow(new IllegalStateException("database unavailable")).thenReturn(1);
        var event = new AlertAcceptedEvent(UUID.randomUUID(), 42L, "checkout");

        assertThatThrownBy(() -> service.consume(event)).isInstanceOf(IllegalStateException.class);
        service.consume(event);

        verify(diagnosisTaskRepository, times(2)).insert(any(DiagnosisTaskEntity.class));
        verify(progressEventService).append(any(), eq("DIAGNOSIS_CREATED"), any());
    }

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
