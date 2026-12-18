package com.opspilot.diagnosis.support;

import com.opspilot.diagnosis.dto.AgentDiagnosisInput;
import com.opspilot.diagnosis.dto.ScoredHypothesis;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

/**
 * 生成窄 Prompt：每个模型调用只完成一个小任务。
 *
 * <p>业务流程、状态推进和安全校验都在本地代码完成；Prompt 只描述当前阶段的输入、输出 JSON 结构和证据引用约束。
 * 这样比“一次性大 Prompt”更容易测试，也能降低模型幻觉和越权建议风险。</p>
 */
@Component
public class AgentPromptFactory {

    private final AgentContextBudget budget;

    @org.springframework.beans.factory.annotation.Autowired
    public AgentPromptFactory(AgentContextBudget budget) {
        this.budget = budget;
    }

    public AgentPromptFactory() {
        this(new AgentContextBudget());
    }

    public PreparedPrompt prepareHypotheses(AgentDiagnosisInput input, Set<String> evidenceIds) {
        return select(input, evidenceIds, Set.of(), this::hypothesisInstructions, this::hypothesisInput);
    }

    public PreparedPrompt prepareActions(AgentDiagnosisInput input, List<ScoredHypothesis> hypotheses,
                                         Set<String> evidenceIds) {
        // 已生成根因引用的证据不能删除，否则建议阶段只看到结论而失去依据。
        var required = hypotheses.stream().flatMap(h -> java.util.stream.Stream.concat(
            h.hypothesis().supportingEvidenceRefs().stream(), h.hypothesis().contradictingEvidenceRefs().stream()))
            .collect(Collectors.toSet());
        return select(input, evidenceIds, required, this::actionInstructions, selected -> actionInput(selected, hypotheses));
    }

    public PreparedPrompt prepareRepair(String raw, String error, Set<String> evidenceIds) {
        var prompt = new PreparedPrompt(repairInstructions(evidenceIds), repairInput(raw, error), Set.copyOf(evidenceIds));
        // 格式修复不能靠截断原始 JSON 蒙混过关；过长时终止本轮，异常不可重试。
        budget.requireFits(prompt.instructions(), prompt.input());
        return prompt;
    }

    private PreparedPrompt select(AgentDiagnosisInput input, Set<String> allowed, Set<String> required,
        java.util.function.Function<Set<String>, String> instructions,
        java.util.function.Function<AgentDiagnosisInput, String> body) {
        var entries = input.timeline().entries().stream().filter(e -> allowed.contains(e.evidenceId())).toList();
        var available = entries.stream().map(e -> e.evidenceId()).collect(Collectors.toSet());
        if (!available.containsAll(required)) {
            throw new com.opspilot.diagnosis.exception.AgentOutputValidationException("候选根因引用的证据不在本轮上下文中");
        }
        var selected = new java.util.ArrayList<com.opspilot.diagnosis.dto.IncidentTimeline.TimelineEntry>();
        entries.stream().filter(e -> required.contains(e.evidenceId())).forEach(selected::add);
        var initial = render(input, selected, instructions, body);
        budget.requireFits(initial.instructions(), initial.input());
        var ranked = entries.stream().sorted(java.util.Comparator
            .comparingInt((com.opspilot.diagnosis.dto.IncidentTimeline.TimelineEntry e) -> priority(e))
            .thenComparing(java.util.Comparator.comparingDouble(
                (com.opspilot.diagnosis.dto.IncidentTimeline.TimelineEntry e) -> strength(e, input)).reversed()))
            .toList();
        for (var entry : ranked) {
            if (selected.stream().anyMatch(e -> e.evidenceId().equals(entry.evidenceId())
                || e.source() == entry.source() && e.description().equals(entry.description()))) continue;
            selected.add(entry);
            var candidate = render(input, selected, instructions, body);
            if (!budget.fits(candidate.instructions(), candidate.input())) selected.removeLast();
        }
        // 有现场证据时至少保留一条现场证据，不能只靠通用手册替代故障事实。
        boolean onsiteExists = entries.stream().anyMatch(this::onsite);
        boolean enough = onsiteExists ? selected.stream().anyMatch(this::onsite)
            : selected.stream().anyMatch(e -> e.source() == com.opspilot.diagnosis.dto.EvidenceBundle.EvidenceSource.KNOWLEDGE_BASE);
        if (!enough) throw budget.exceeded();
        var result = render(input, selected, instructions, body);
        budget.requireFits(result.instructions(), result.input());
        return result;
    }

    private PreparedPrompt render(AgentDiagnosisInput original,
        List<com.opspilot.diagnosis.dto.IncidentTimeline.TimelineEntry> entries,
        java.util.function.Function<Set<String>, String> instructions,
        java.util.function.Function<AgentDiagnosisInput, String> body) {
        var ids = entries.stream().map(e -> e.evidenceId()).collect(Collectors.toUnmodifiableSet());
        var timeline = new com.opspilot.diagnosis.dto.IncidentTimeline(entries.stream()
            .sorted(java.util.Comparator.comparing(e -> e.observedAt())).toList());
        var signals = original.signals().stream().filter(s -> !s.evidenceRefs().isEmpty()
            && ids.containsAll(s.evidenceRefs())).distinct().toList();
        return new PreparedPrompt(instructions.apply(ids),
            body.apply(new AgentDiagnosisInput(original.alertProfile(), timeline, signals)), ids);
    }

    private boolean onsite(com.opspilot.diagnosis.dto.IncidentTimeline.TimelineEntry entry) {
        return entry.source() == com.opspilot.diagnosis.dto.EvidenceBundle.EvidenceSource.PROMETHEUS
            || entry.source() == com.opspilot.diagnosis.dto.EvidenceBundle.EvidenceSource.LOKI;
    }

    private int priority(com.opspilot.diagnosis.dto.IncidentTimeline.TimelineEntry entry) {
        if (entry.source() == com.opspilot.diagnosis.dto.EvidenceBundle.EvidenceSource.ALERT) return 0;
        if (onsite(entry)) return 1;
        if (entry.source() == com.opspilot.diagnosis.dto.EvidenceBundle.EvidenceSource.TOOL_ERROR) return 2;
        return 3;
    }

    private double strength(com.opspilot.diagnosis.dto.IncidentTimeline.TimelineEntry entry, AgentDiagnosisInput input) {
        if (!onsite(entry)) return entry.relevance();
        return input.signals().stream().filter(s -> s.evidenceRefs().contains(entry.evidenceId()))
            .mapToDouble(s -> s.strength()).max().orElse(0);
    }

    public record PreparedPrompt(String instructions, String input, Set<String> evidenceIds) { }

    public String hypothesisInstructions(Set<String> evidenceIds) {
        return """
            你是 OpsPilot 的告警诊断助手。请只根据给定证据生成 1 到 3 个候选根因。
            必须遵守：
            1. 只能引用 evidenceRefs 集合中的证据编号：%s。
            2. 不允许编造不存在的指标、日志、链路或知识库内容。
            3. 证据不足时，把缺口写入 missingEvidence，不要硬猜。
            4. 只输出纯 JSON，不要 Markdown，不要代码块，不要解释性前后缀。
            JSON 格式：
            {"hypotheses":[{"title":"","reasoning":"","supportingEvidenceRefs":[],"contradictingEvidenceRefs":[],"missingEvidence":[],"initialConfidence":0.0}]}
            """.formatted(String.join(",", evidenceIds));
    }

    public String hypothesisInput(AgentDiagnosisInput input) {
        return """
            告警画像：
            %s

            事件时间线：
            %s

            已抽取异常信号：
            %s
            """.formatted(input.alertProfile(), input.timeline().entries(), input.signals());
    }

    public String actionInstructions(Set<String> evidenceIds) {
        return """
            你是 OpsPilot 的运维诊断助手。请根据候选根因生成“人工排查建议”。
            必须遵守：
            1. 只能建议人工检查、确认、对比或观察，不允许自动执行 SSH、kubectl delete、rm -rf、delete from 或直接修改配置。
            2. 每条建议必须绑定一个候选根因，并引用 evidenceRefs 集合中的证据编号：%s。
            3. 只输出纯 JSON，不要 Markdown，不要代码块，不要解释性前后缀。
            JSON 格式：
            {"recommendedActions":[{"title":"","description":"","riskLevel":"LOW|MEDIUM|HIGH","hypothesisTitle":"","evidenceRefs":[]}]}
            """.formatted(String.join(",", evidenceIds));
    }

    public String actionInput(AgentDiagnosisInput input, List<ScoredHypothesis> hypotheses) {
        return """
            告警画像：
            %s

            已评分候选根因：
            %s

            本轮保留的证据：
            %s

            异常信号：
            %s
            """.formatted(input.alertProfile(), hypotheses, input.timeline().entries(), input.signals());
    }

    public String repairInstructions(Set<String> evidenceIds) {
        return """
            你只负责修复上一轮输出的 JSON 格式或字段约束，不要增加新证据或新结论。
            evidenceRefs 只能来自：%s。
            只输出修复后的纯 JSON。
            """.formatted(evidenceIds.stream().sorted().collect(Collectors.joining(",")));
    }

    public String repairInput(String brokenOutput, String validationError) {
        return """
            上一轮模型输出：
            %s

            本地校验错误：
            %s

            请修复为满足约束的 JSON。
            """.formatted(brokenOutput, validationError);
    }
}
