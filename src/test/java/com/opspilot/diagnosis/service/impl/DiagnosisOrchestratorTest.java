package com.opspilot.diagnosis.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.verify;

import com.opspilot.alert.dto.IncomingAlert;
import com.opspilot.alert.entity.AlertEntity;
import com.opspilot.alert.support.AlertFingerprint;
import com.opspilot.diagnosis.dto.DiagnosisStatus;
import com.opspilot.diagnosis.entity.DiagnosisEvidenceEntity;
import com.opspilot.diagnosis.entity.DiagnosisResultEntity;
import com.opspilot.diagnosis.entity.DiagnosisTaskEntity;
import com.opspilot.diagnosis.repository.DiagnosisEvidenceRepository;
import com.opspilot.diagnosis.repository.DiagnosisResultRepository;
import com.opspilot.diagnosis.repository.DiagnosisTaskRepository;
import com.opspilot.diagnosis.support.AgentEvidenceQualityEvaluator;
import com.opspilot.diagnosis.support.AgentEvidenceRegistry;
import com.opspilot.diagnosis.support.AgentOutputParser;
import com.opspilot.diagnosis.support.AgentOutputValidator;
import com.opspilot.diagnosis.support.AgentPromptFactory;
import com.opspilot.diagnosis.support.AlertProfileBuilder;
import com.opspilot.diagnosis.support.DiagnosticSignalExtractor;
import com.opspilot.diagnosis.support.DiagnosisAgentGraphWorkflow;
import com.opspilot.diagnosis.support.DiagnosisStateMachine;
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
import com.opspilot.observability.support.OpsPilotMetrics;
import com.opspilot.progress.service.ProgressEventService;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class DiagnosisOrchestratorTest {

    @Mock
    private DiagnosisTaskRepository taskRepository;

    @Mock
    private DiagnosisEvidenceRepository evidenceRepository;

    @Mock
    private DiagnosisResultRepository resultRepository;

    @Mock
    private ProgressEventService progressEventService;

    @Test
    void persists_evidence_scores_hypotheses_and_marks_task_succeeded() {
        var replies = new ArrayDeque<String>();
        replies.add("""
            {"hypotheses":[{"title":"Redis 连接池耗尽","reasoning":"指标、日志和知识库一致","supportingEvidenceRefs":["metric:M1","log:L1","knowledge:K1"],"contradictingEvidenceRefs":[],"missingEvidence":[],"initialConfidence":0.7}]}
            """);
        replies.add("""
            {"recommendedActions":[{"title":"人工检查 Redis 连接池","description":"查看 checkout 实例的 Redis 连接池等待队列和最大连接数配置","riskLevel":"LOW","hypothesisTitle":"Redis 连接池耗尽","evidenceRefs":["metric:M1","log:L1"]}]}
            """);
        var parser = new AgentOutputParser();
        var validator = new AgentOutputValidator();
        var client = new FakeClient(replies);
        var knowledgeInput = new AtomicReference<ToolInput>();
        DiagnosisTool knowledgeTool = new DiagnosisTool() {
            @Override
            public String name() {
                return "knowledge.search";
            }

            @Override
            public ToolResult execute(ToolInput input) {
                knowledgeInput.set(input);
                return ToolResult.success(
                    name(),
                    List.of(com.opspilot.diagnosis.support.AgentTestFixtures.knowledge("")),
                    Instant.now(),
                    Instant.now()
                );
            }
        };
        var workflow = new DiagnosisAgentGraphWorkflow(
            taskRepository,
            evidenceRepository,
            resultRepository,
            new DiagnosisStateMachine(),
            new AlertProfileBuilder(),
            new ToolPlanFactory(),
            new DiagnosisToolRegistry(List.of(
                new FixedTool("metric.query", com.opspilot.diagnosis.support.AgentTestFixtures.metric("")),
                new FixedTool("log.search", com.opspilot.diagnosis.support.AgentTestFixtures.log("")),
                knowledgeTool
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
        var orchestrator = new DiagnosisOrchestratorImpl(workflow, new OpsPilotMetrics(new SimpleMeterRegistry()));
        var task = DiagnosisTaskEntity.pending(AlertAcceptedEvent.create(123L, "checkout"));
        var alert = new AlertEntity(new AlertFingerprint("abc"), new IncomingAlert(
            "checkout", "prod", "HighLatency", Map.of("trace_id", "trace-42")
        ));

        var output = orchestrator.diagnose(task, alert);

        assertThat(output.degraded()).isFalse();
        assertThat(output.rootCauses()).hasSize(1);
        assertThat(task.status()).isEqualTo(DiagnosisStatus.SUCCEEDED);
        assertThat(workflow.mermaid()).contains("START --> profile");
        assertThat(knowledgeInput.get().priorResults())
            .extracting(ToolResult::toolName)
            .containsExactly("metric.query", "log.search");
        verify(evidenceRepository, atLeastOnce()).insert(org.mockito.ArgumentMatchers.any(DiagnosisEvidenceEntity.class));
        verify(resultRepository).insert(org.mockito.ArgumentMatchers.any(DiagnosisResultEntity.class));
    }

    private record FakeClient(ArrayDeque<String> replies) implements com.opspilot.diagnosis.service.AgentDiagnosisClient {

        @Override
        public String complete(String instructions, String input) {
            return replies.removeFirst();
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
