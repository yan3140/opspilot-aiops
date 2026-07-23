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

            异常信号：
            %s
            """.formatted(input.alertProfile(), hypotheses, input.signals());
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
