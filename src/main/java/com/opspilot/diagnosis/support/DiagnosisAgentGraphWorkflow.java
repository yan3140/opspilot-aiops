package com.opspilot.diagnosis.support;

import static com.alibaba.cloud.ai.graph.action.AsyncNodeAction.node_async;

import com.alibaba.cloud.ai.graph.CompiledGraph;
import com.alibaba.cloud.ai.graph.KeyStrategyFactory;
import com.alibaba.cloud.ai.graph.KeyStrategyFactoryBuilder;
import com.alibaba.cloud.ai.graph.OverAllState;
import com.alibaba.cloud.ai.graph.StateGraph;
import com.alibaba.cloud.ai.graph.exception.GraphStateException;
import com.alibaba.cloud.ai.graph.serializer.plain_text.jackson.JacksonStateSerializer;
import com.alibaba.cloud.ai.graph.state.AgentStateFactory;
import com.alibaba.cloud.ai.graph.state.strategy.ReplaceStrategy;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.opspilot.alert.entity.AlertEntity;
import com.opspilot.diagnosis.dto.AgentDiagnosisInput;
import com.opspilot.diagnosis.dto.AgentDiagnosisOutput;
import com.opspilot.diagnosis.dto.AlertProfile;
import com.opspilot.diagnosis.dto.DiagnosisStatus;
import com.opspilot.diagnosis.dto.EvidenceBundle;
import com.opspilot.diagnosis.dto.IncidentTimeline;
import com.opspilot.diagnosis.dto.RecommendedAction;
import com.opspilot.diagnosis.dto.RootCauseHypothesis;
import com.opspilot.diagnosis.dto.ScoredHypothesis;
import com.opspilot.diagnosis.entity.DiagnosisEvidenceEntity;
import com.opspilot.diagnosis.entity.DiagnosisResultEntity;
import com.opspilot.diagnosis.entity.DiagnosisTaskEntity;
import com.opspilot.diagnosis.exception.AgentClientException;
import com.opspilot.diagnosis.exception.AgentOutputException;
import com.opspilot.diagnosis.exception.AgentOutputValidationException;
import com.opspilot.diagnosis.repository.DiagnosisEvidenceRepository;
import com.opspilot.diagnosis.repository.DiagnosisResultRepository;
import com.opspilot.diagnosis.repository.DiagnosisTaskRepository;
import com.opspilot.diagnosis.tool.DiagnosisToolRegistry;
import com.opspilot.diagnosis.tool.ToolCall;
import com.opspilot.diagnosis.tool.ToolInput;
import com.opspilot.diagnosis.tool.ToolResult;
import com.opspilot.progress.service.ProgressEventService;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * Task 9 的 Spring AI Alibaba Graph 工作流。
 *
 * <p>Graph 只负责编排“先做什么、失败时降级到哪里”，真正的业务规则仍拆在小组件中。
 * 这里有两个不能破坏的边界：第一，模型输出必须经过证据引用校验；第二，建议只能是人工排查步骤，
 * 不能在 Agent 内部升级为自动执行运维命令。</p>
 */

@Component
public class DiagnosisAgentGraphWorkflow {

    private static final String TASK = "task";
    private static final String ALERT = "alert";
    private static final String PROFILE = "profile";
    private static final String TOOL_RESULTS = "toolResults";
    private static final String BUNDLE = "bundle";
    private static final String QUALITY = "quality";
    private static final String SKIP_MODEL = "skipModel";
    private static final String TIMELINE = "timeline";
    private static final String SIGNALS = "signals";
    private static final String INPUT = "input";
    private static final String HYPOTHESES = "hypotheses";
    private static final String SCORED = "scored";
    private static final String ACTIONS = "actions";
    private static final String OUTPUT = "output";

    private final DiagnosisTaskRepository taskRepository;
    private final DiagnosisEvidenceRepository evidenceRepository;
    private final DiagnosisResultRepository resultRepository;
    private final DiagnosisStateMachine stateMachine;
    private final AlertProfileBuilder profileBuilder;
    private final ToolPlanFactory toolPlanFactory;
    private final DiagnosisToolRegistry toolRegistry;
    private final AgentEvidenceRegistry evidenceRegistry;
    private final AgentEvidenceQualityEvaluator qualityEvaluator;
    private final IncidentTimelineBuilder timelineBuilder;
    private final DiagnosticSignalExtractor signalExtractor;
    private final RootCauseHypothesisGenerator hypothesisGenerator;
    private final HypothesisScorer hypothesisScorer;
    private final RecommendedActionGenerator actionGenerator;
    private final AgentOutputValidator outputValidator;
    private final ProgressEventService progressEventService;
    private final CompiledGraph graph;

    public DiagnosisAgentGraphWorkflow(
        DiagnosisTaskRepository taskRepository,
        DiagnosisEvidenceRepository evidenceRepository,
        DiagnosisResultRepository resultRepository,
        DiagnosisStateMachine stateMachine,
        AlertProfileBuilder profileBuilder,
        ToolPlanFactory toolPlanFactory,
        DiagnosisToolRegistry toolRegistry,
        AgentEvidenceRegistry evidenceRegistry,
        AgentEvidenceQualityEvaluator qualityEvaluator,
        IncidentTimelineBuilder timelineBuilder,
        DiagnosticSignalExtractor signalExtractor,
        RootCauseHypothesisGenerator hypothesisGenerator,
        HypothesisScorer hypothesisScorer,
        RecommendedActionGenerator actionGenerator,
        AgentOutputValidator outputValidator,
        ProgressEventService progressEventService
    ) {
        this.taskRepository = taskRepository;
        this.evidenceRepository = evidenceRepository;
        this.resultRepository = resultRepository;
        this.stateMachine = stateMachine;
        this.profileBuilder = profileBuilder;
        this.toolPlanFactory = toolPlanFactory;
        this.toolRegistry = toolRegistry;
        this.evidenceRegistry = evidenceRegistry;
        this.qualityEvaluator = qualityEvaluator;
        this.timelineBuilder = timelineBuilder;
        this.signalExtractor = signalExtractor;
        this.hypothesisGenerator = hypothesisGenerator;
        this.hypothesisScorer = hypothesisScorer;
        this.actionGenerator = actionGenerator;
        this.outputValidator = outputValidator;
        this.progressEventService = progressEventService;
        this.graph = compileGraph();
    }

    /**
     * MVC serviceImpl 调用的唯一入口。
     *
     * <p>事务由 serviceImpl 包裹；Graph 中每个节点共享同一个事务上下文，使任务状态、证据和结果不会半写入。</p>
     */
    public AgentDiagnosisOutput run(DiagnosisTaskEntity task, AlertEntity alert) {
        try {
            return graph.invoke(Map.of(TASK, task, ALERT, alert))
                .flatMap(this::outputFromState)
                .orElseThrow(() -> new IllegalStateException("Spring AI Graph 未产出诊断结果"));
        } catch (AgentClientException | AgentOutputException | AgentOutputValidationException exception) {
            return finishDegraded(task, AgentDiagnosisOutput.degraded(
                "Agent 模型阶段失败，已降级为证据摘要。",
                exception.getMessage(),
                List.of("需要检查模型网关连通性、响应格式或证据引用约束")
            ));
        } catch (RuntimeException exception) {
            throw exception;
        } catch (Exception exception) {
            throw new IllegalStateException("Spring AI Graph 执行失败", exception);
        }
    }

    public String mermaid() {
        return """
            flowchart TD
              START --> profile
              profile --> planTools
              planTools --> callTools
              callTools --> registerEvidence
              registerEvidence --> qualityGate
              qualityGate --> buildTimeline
              buildTimeline --> extractSignals
              extractSignals --> generateHypotheses
              generateHypotheses --> scoreHypotheses
              scoreHypotheses --> generateActions
              generateActions --> validateAndComplete
              validateAndComplete --> END
            """;
    }

    private CompiledGraph compileGraph() {
        try {
            return new StateGraph("opsPilotDiagnosisAgent", keyStrategies(), new GraphJacksonStateSerializer())
                .addNode("profile", node_async(this::profileNode))
                .addNode("planTools", node_async(this::planToolsNode))
                .addNode("callTools", node_async(this::callToolsNode))
                .addNode("registerEvidence", node_async(this::registerEvidenceNode))
                .addNode("qualityGate", node_async(this::qualityGateNode))
                .addNode("buildTimeline", node_async(this::buildTimelineNode))
                .addNode("extractSignals", node_async(this::extractSignalsNode))
                .addNode("generateHypotheses", node_async(this::generateHypothesesNode))
                .addNode("scoreHypotheses", node_async(this::scoreHypothesesNode))
                .addNode("generateActions", node_async(this::generateActionsNode))
                .addNode("validateAndComplete", node_async(this::validateAndCompleteNode))
                .addEdge(StateGraph.START, "profile")
                .addEdge("profile", "planTools")
                .addEdge("planTools", "callTools")
                .addEdge("callTools", "registerEvidence")
                .addEdge("registerEvidence", "qualityGate")
                .addEdge("qualityGate", "buildTimeline")
                .addEdge("buildTimeline", "extractSignals")
                .addEdge("extractSignals", "generateHypotheses")
                .addEdge("generateHypotheses", "scoreHypotheses")
                .addEdge("scoreHypotheses", "generateActions")
                .addEdge("generateActions", "validateAndComplete")
                .addEdge("validateAndComplete", StateGraph.END)
                .compile();
        } catch (GraphStateException exception) {
            throw new IllegalStateException("Spring AI Graph 编译失败", exception);
        }
    }

    private KeyStrategyFactory keyStrategies() {
        var replace = new ReplaceStrategy();
        return new KeyStrategyFactoryBuilder()
            .addStrategy(TASK, replace)
            .addStrategy(ALERT, replace)
            .addStrategy(PROFILE, replace)
            .addStrategy(TOOL_RESULTS, replace)
            .addStrategy(BUNDLE, replace)
            .addStrategy(QUALITY, replace)
            .addStrategy(SKIP_MODEL, replace)
            .addStrategy(TIMELINE, replace)
            .addStrategy(SIGNALS, replace)
            .addStrategy(INPUT, replace)
            .addStrategy(HYPOTHESES, replace)
            .addStrategy(SCORED, replace)
            .addStrategy(ACTIONS, replace)
            .addStrategy(OUTPUT, replace)
            .build();
    }

    /**
     * Graph checkpoint 会序列化工作流状态；这里显式注册 JavaTimeModule，保证 Instant 等时间字段可被克隆。
     */
    private static final class GraphJacksonStateSerializer extends JacksonStateSerializer {

        private GraphJacksonStateSerializer() {
            super(agentStateFactory(), graphObjectMapper());
        }

        private static AgentStateFactory<OverAllState> agentStateFactory() {
            return OverAllState::new;
        }

        private static ObjectMapper graphObjectMapper() {
            return new ObjectMapper()
                .registerModule(new JavaTimeModule())
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        }
    }

    private java.util.Optional<AgentDiagnosisOutput> outputFromState(OverAllState state) {
        return state.value(OUTPUT)
            .map(value -> {
                if (value instanceof AgentDiagnosisOutput output) {
                    return output;
                }
                return GraphJacksonStateSerializer.graphObjectMapper()
                    .convertValue(value, AgentDiagnosisOutput.class);
            });
    }

    private Map<String, Object> profileNode(OverAllState state) {
        var task = task(state);
        task.transitionTo(DiagnosisStatus.COLLECTING_EVIDENCE, stateMachine, null);
        taskRepository.updateById(task);
        appendProgress(task, "COLLECTING_EVIDENCE", "正在采集指标和日志证据");
        return Map.of(PROFILE, profileBuilder.build(alert(state)));
    }

    private Map<String, Object> planToolsNode(OverAllState state) {
        return Map.of("toolPlan", toolPlanFactory.create(value(state, PROFILE, AlertProfile.class)));
    }

    private Map<String, Object> callToolsNode(OverAllState state) {
        var results = new ArrayList<ToolResult>();
        var plan = toolPlanFactory.create(value(state, PROFILE, AlertProfile.class));
        var task = task(state);
        for (var call : plan.calls()) {
            ToolCall effectiveCall = call;
            if ("knowledge.search".equals(call.toolName())) {
                task.transitionTo(DiagnosisStatus.RETRIEVING_KNOWLEDGE, stateMachine, null);
                taskRepository.updateById(task);
                appendProgress(task, "RETRIEVING_KNOWLEDGE", "正在检索 RAG 知识库");
                effectiveCall = new ToolCall(
                    call.toolName(),
                    new ToolInput(call.input().alertProfile(), results)
                );
            }
            results.add(toolRegistry.execute(effectiveCall));
        }
        return Map.of(TOOL_RESULTS, results);
    }

    private Map<String, Object> registerEvidenceNode(OverAllState state) {
        var bundle = evidenceRegistry.register(value(state, PROFILE, AlertProfile.class), list(state, TOOL_RESULTS));
        long sequence = 1;
        for (var record : bundle.evidence()) {
            evidenceRepository.insert(DiagnosisEvidenceEntity.from(task(state).id(), sequence, record));
            sequence++;
        }
        return Map.of(BUNDLE, bundle);
    }

    private Map<String, Object> qualityGateNode(OverAllState state) {
        var bundle = value(state, BUNDLE, EvidenceBundle.class);
        var quality = qualityEvaluator.evaluate(bundle);
        task(state).transitionTo(DiagnosisStatus.REASONING, stateMachine, null);
        taskRepository.updateById(task(state));
        appendProgress(task(state), "REASONING", "Agent 正在基于证据生成诊断结论");
        if (quality == EvidenceQuality.INSUFFICIENT) {
            return Map.of(
                QUALITY, quality,
                SKIP_MODEL, true,
                OUTPUT, AgentDiagnosisOutput.degraded(
                    "证据不足，未调用模型生成根因结论。",
                    "缺少指标、日志或知识库中的有效证据",
                    List.of("需要补充 Prometheus 指标、Loki 日志和 RAG 知识库证据")
                )
            );
        }
        return Map.of(QUALITY, quality, SKIP_MODEL, false);
    }

    private Map<String, Object> buildTimelineNode(OverAllState state) {
        if (skipModel(state)) {
            return Map.of();
        }
        return Map.of(TIMELINE, timelineBuilder.build(value(state, BUNDLE, EvidenceBundle.class)));
    }

    private Map<String, Object> extractSignalsNode(OverAllState state) {
        if (skipModel(state)) {
            return Map.of();
        }
        return Map.of(SIGNALS, signalExtractor.extract(value(state, TIMELINE, IncidentTimeline.class)));
    }

    private Map<String, Object> generateHypothesesNode(OverAllState state) {
        if (skipModel(state)) {
            return Map.of();
        }
        var input = new AgentDiagnosisInput(
            value(state, PROFILE, AlertProfile.class),
            value(state, TIMELINE, IncidentTimeline.class),
            list(state, SIGNALS)
        );
        return Map.of(
            INPUT, input,
            HYPOTHESES, hypothesisGenerator.generate(input, value(state, BUNDLE, EvidenceBundle.class).evidenceIds())
        );
    }

    private Map<String, Object> scoreHypothesesNode(OverAllState state) {
        if (skipModel(state)) {
            return Map.of();
        }
        return Map.of(SCORED, hypothesisScorer.score(list(state, HYPOTHESES), value(state, BUNDLE, EvidenceBundle.class)));
    }

    private Map<String, Object> generateActionsNode(OverAllState state) {
        if (skipModel(state)) {
            return Map.of();
        }
        return Map.of(ACTIONS, actionGenerator.generate(
            value(state, INPUT, AgentDiagnosisInput.class),
            list(state, SCORED),
            value(state, BUNDLE, EvidenceBundle.class).evidenceIds()
        ));
    }

    private Map<String, Object> validateAndCompleteNode(OverAllState state) {
        AgentDiagnosisOutput output = state.value(OUTPUT, AgentDiagnosisOutput.class)
            .orElseGet(() -> finalOutput(state));
        outputValidator.validateOutput(output, value(state, BUNDLE, EvidenceBundle.class).evidenceIds());
        if (output.degraded()) {
            return Map.of(OUTPUT, finishDegraded(task(state), output));
        }
        task(state).transitionTo(DiagnosisStatus.SUCCEEDED, stateMachine, null);
        taskRepository.updateById(task(state));
        resultRepository.insert(DiagnosisResultEntity.from(task(state).id(), output));
        appendProgress(task(state), "SUCCEEDED", "诊断完成");
        return Map.of(OUTPUT, output);
    }

    private AgentDiagnosisOutput finalOutput(OverAllState state) {
        List<ScoredHypothesis> scored = list(state, SCORED);
        List<RecommendedAction> actions = list(state, ACTIONS);
        var quality = value(state, QUALITY, EvidenceQuality.class);
        double confidence = scored.isEmpty() ? 0 : scored.getFirst().score();
        return new AgentDiagnosisOutput(
            scored.isEmpty() ? "未形成稳定根因假设" : "最可能根因：" + scored.getFirst().hypothesis().title(),
            scored,
            confidence,
            actions,
            quality == EvidenceQuality.PARTIAL ? List.of("部分取证工具失败或证据来源不足") : List.of(),
            quality == EvidenceQuality.PARTIAL,
            quality == EvidenceQuality.PARTIAL ? "证据不完整，结论仅作为人工排查参考" : null
        );
    }

    private AgentDiagnosisOutput finishDegraded(DiagnosisTaskEntity task, AgentDiagnosisOutput output) {
        task.transitionTo(DiagnosisStatus.DEGRADED, stateMachine, output.degradationReason());
        taskRepository.updateById(task);
        resultRepository.insert(DiagnosisResultEntity.from(task.id(), output));
        appendProgress(task, "DEGRADED", "诊断已降级：" + output.degradationReason());
        return output;
    }

    private void appendProgress(DiagnosisTaskEntity task, String eventType, String message) {
        progressEventService.append(task.id(), eventType, Map.of(
            "status", task.status().name(),
            "message", message
        ));
    }

    private DiagnosisTaskEntity task(OverAllState state) {
        return value(state, TASK, DiagnosisTaskEntity.class);
    }

    private AlertEntity alert(OverAllState state) {
        return value(state, ALERT, AlertEntity.class);
    }

    private boolean skipModel(OverAllState state) {
        return state.value(SKIP_MODEL, Boolean.class).orElse(false);
    }

    private <T> T value(OverAllState state, String key, Class<T> type) {
        return state.value(key, type)
            .orElseThrow(() -> new IllegalStateException("Spring AI Graph 缺少状态: " + key));
    }

    @SuppressWarnings("unchecked")
    private <T> List<T> list(OverAllState state, String key) {
        return (List<T>) state.value(key, List.class)
            .orElseThrow(() -> new IllegalStateException("Spring AI Graph 缺少列表状态: " + key));
    }
}
