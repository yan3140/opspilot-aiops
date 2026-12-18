package com.opspilot.observability.support;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.opspilot.alert.dto.AlertDecision;
import com.opspilot.alert.dto.AlertSuppressionResult;
import com.opspilot.alert.dto.IncomingAlert;
import com.opspilot.alert.entity.AlertEntity;
import com.opspilot.alert.service.AlertPersistenceService;
import com.opspilot.alert.service.AlertStatsBufferService;
import com.opspilot.alert.service.AlertSuppressionService;
import com.opspilot.alert.service.impl.AlertIngestionServiceImpl;
import com.opspilot.alert.support.AlertFingerprint;
import com.opspilot.alert.support.TransientDatabaseRetryExecutor;
import com.opspilot.diagnosis.dto.DiagnosisStatus;
import com.opspilot.diagnosis.entity.DiagnosisEvidenceEntity;
import com.opspilot.diagnosis.entity.DiagnosisResultEntity;
import com.opspilot.diagnosis.entity.DiagnosisTaskEntity;
import com.opspilot.diagnosis.exception.AgentClientException;
import com.opspilot.diagnosis.repository.DiagnosisEvidenceRepository;
import com.opspilot.diagnosis.repository.DiagnosisResultRepository;
import com.opspilot.diagnosis.repository.DiagnosisTaskRepository;
import com.opspilot.diagnosis.service.AgentDiagnosisClient;
import com.opspilot.diagnosis.service.impl.AlertAcceptedConsumerServiceImpl;
import com.opspilot.diagnosis.service.impl.DiagnosisOrchestratorImpl;
import com.opspilot.diagnosis.support.AgentEvidenceQualityEvaluator;
import com.opspilot.diagnosis.support.AgentEvidenceRegistry;
import com.opspilot.diagnosis.support.AgentOutputParser;
import com.opspilot.diagnosis.support.AgentOutputValidator;
import com.opspilot.diagnosis.support.AgentPromptFactory;
import com.opspilot.diagnosis.support.AlertProfileBuilder;
import com.opspilot.diagnosis.support.DiagnosisAgentGraphWorkflow;
import com.opspilot.diagnosis.support.DiagnosisStateMachine;
import com.opspilot.diagnosis.support.DiagnosticSignalExtractor;
import com.opspilot.diagnosis.support.HypothesisScorer;
import com.opspilot.diagnosis.support.IncidentTimelineBuilder;
import com.opspilot.diagnosis.support.RecommendedActionGenerator;
import com.opspilot.diagnosis.support.RootCauseHypothesisGenerator;
import com.opspilot.diagnosis.support.ToolPlanFactory;
import com.opspilot.diagnosis.tool.DiagnosisTool;
import com.opspilot.diagnosis.tool.DiagnosisToolRegistry;
import com.opspilot.diagnosis.tool.ToolInput;
import com.opspilot.diagnosis.tool.ToolResult;
import com.opspilot.event.dto.AlertAcceptedEvent;
import com.opspilot.progress.service.ProgressEventService;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class DependencyFailureTest {

    @Mock
    private AlertSuppressionService alertSuppressionService;

    @Mock
    private AlertPersistenceService alertPersistenceService;

    @Mock
    private AlertStatsBufferService alertStatsBufferService;

    @Mock
    private DiagnosisTaskRepository taskRepository;

    @Mock
    private DiagnosisEvidenceRepository evidenceRepository;

    @Mock
    private DiagnosisResultRepository resultRepository;

    @Mock
    private ProgressEventService progressEventService;

    @Test
    void redis_failure_does_not_touch_database_and_still_counts_received_alert() {
        var metrics = new OpsPilotMetrics(new SimpleMeterRegistry());
        var service = new AlertIngestionServiceImpl(
            alertSuppressionService,
            alertPersistenceService,
            alertStatsBufferService,
            new TransientDatabaseRetryExecutor(),
            metrics
        );
        IncomingAlert alert = IncomingAlert.sample("checkout", "demo", "HighLatency", Map.of("zone", "local"));
        AlertFingerprint fingerprint = AlertFingerprint.from(alert);
        org.mockito.BDDMockito.given(alertSuppressionService.suppress(fingerprint))
            .willThrow(new IllegalStateException("redis unavailable"));

        assertThatThrownBy(() -> service.ingest(alert))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("redis unavailable");

        verifyNoInteractions(alertPersistenceService);
        assertThat(metrics.registry().find("opspilot_alerts_received").counter().count()).isEqualTo(1);
    }

    @Test
    void kafka_duplicate_event_is_idempotent_and_does_not_create_second_task() {
        var consumer = new AlertAcceptedConsumerServiceImpl(taskRepository, progressEventService);
        AlertAcceptedEvent event = new AlertAcceptedEvent(UUID.randomUUID(), 42L, "checkout");
        org.mockito.BDDMockito.given(taskRepository.selectBySourceEventId(event.eventId()))
            .willReturn(Optional.of(DiagnosisTaskEntity.pending(event)));

        consumer.consume(event);

        verify(taskRepository, never()).insert(any(DiagnosisTaskEntity.class));
        verifyNoInteractions(progressEventService);
    }

    @Test
    void model_timeout_degrades_diagnosis_instead_of_faking_success() {
        var metrics = new OpsPilotMetrics(new SimpleMeterRegistry());
        var workflow = workflow(new TimeoutClient());
        var orchestrator = new DiagnosisOrchestratorImpl(workflow, metrics);
        AlertAcceptedEvent event = AlertAcceptedEvent.create(123L, "checkout");
        DiagnosisTaskEntity task = DiagnosisTaskEntity.pending(event);
        AlertEntity alert = new AlertEntity(new AlertFingerprint("abc"), IncomingAlert.sample(
            "checkout", "demo", "HighLatency", Map.of("zone", "local")
        ));

        var output = orchestrator.diagnose(task, alert);

        assertThat(output.degraded()).isTrue();
        assertThat(task.status()).isEqualTo(DiagnosisStatus.DEGRADED);
        verify(resultRepository).insert(any(DiagnosisResultEntity.class));
        verify(evidenceRepository, atLeastOnce()).insert(any(DiagnosisEvidenceEntity.class));
        assertThat(metrics.registry().find("opspilot_diagnosis_duration").tag("status", "DEGRADED").timer().count())
            .isEqualTo(1);
    }

    @Test
    void oversized_essential_context_degrades_without_calling_model() {
        var client = org.mockito.Mockito.mock(AgentDiagnosisClient.class);
        var metrics = new OpsPilotMetrics(new SimpleMeterRegistry());
        var orchestrator = new DiagnosisOrchestratorImpl(workflow(client), metrics);
        var task = DiagnosisTaskEntity.pending(AlertAcceptedEvent.create(123L, "checkout"));
        var alert = new AlertEntity(new AlertFingerprint("budget"), IncomingAlert.sample(
            "checkout", "demo", "HighLatency", Map.of("details", "x".repeat(40000))));

        var output = orchestrator.diagnose(task, alert);

        assertThat(output.degraded()).isTrue();
        assertThat(task.status()).isEqualTo(DiagnosisStatus.DEGRADED);
        verifyNoInteractions(client);
        verify(resultRepository).insert(any(DiagnosisResultEntity.class));
    }

    private DiagnosisAgentGraphWorkflow workflow(AgentDiagnosisClient client) {
        var parser = new AgentOutputParser();
        var validator = new AgentOutputValidator();
        return new DiagnosisAgentGraphWorkflow(
            taskRepository,
            evidenceRepository,
            resultRepository,
            new DiagnosisStateMachine(),
            new AlertProfileBuilder(),
            new ToolPlanFactory(),
            new DiagnosisToolRegistry(List.of(
                new FixedTool("metric.query", com.opspilot.diagnosis.support.AgentTestFixtures.metric("")),
                new FixedTool("log.search", com.opspilot.diagnosis.support.AgentTestFixtures.log("")),
                new FixedTool("knowledge.search", com.opspilot.diagnosis.support.AgentTestFixtures.knowledge(""))
            )),
            new AgentEvidenceRegistry(),
            new AgentEvidenceQualityEvaluator(),
            new IncidentTimelineBuilder(),
            new DiagnosticSignalExtractor(),
            new RootCauseHypothesisGenerator(client, new AgentPromptFactory(), parser, validator),
            new HypothesisScorer(),
            new RecommendedActionGenerator(client, new AgentPromptFactory(), parser, validator),
            validator,
            progressEventService
        );
    }

    private record TimeoutClient() implements AgentDiagnosisClient {

        @Override
        public String complete(String instructions, String input) {
            throw new AgentClientException("model timeout", 504, true, new RuntimeException("timeout"));
        }
    }

    private record FixedTool(
        String name,
        com.opspilot.diagnosis.dto.EvidenceBundle.EvidenceRecord record
    ) implements DiagnosisTool {

        @Override
        public ToolResult execute(ToolInput input) {
            return ToolResult.success(name, List.of(record), Instant.now(), Instant.now());
        }
    }
}
