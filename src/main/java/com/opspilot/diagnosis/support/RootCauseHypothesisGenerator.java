package com.opspilot.diagnosis.support;

import com.opspilot.diagnosis.dto.AgentDiagnosisInput;
import com.opspilot.diagnosis.dto.RootCauseHypothesis;
import com.opspilot.diagnosis.exception.AgentOutputException;
import com.opspilot.diagnosis.exception.AgentOutputValidationException;
import com.opspilot.diagnosis.service.AgentDiagnosisClient;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Component;

/** 候选根因生成阶段：模型只提出候选，不能直接写最终报告。 */
@Component
public class RootCauseHypothesisGenerator {

    private final AgentDiagnosisClient agentClient;
    private final AgentPromptFactory promptFactory;
    private final AgentOutputParser parser;
    private final AgentOutputValidator validator;

    public RootCauseHypothesisGenerator(
        AgentDiagnosisClient agentClient,
        AgentPromptFactory promptFactory,
        AgentOutputParser parser,
        AgentOutputValidator validator
    ) {
        this.agentClient = agentClient;
        this.promptFactory = promptFactory;
        this.parser = parser;
        this.validator = validator;
    }

    public List<RootCauseHypothesis> generate(AgentDiagnosisInput input, Set<String> evidenceIds) {
        var prompt = promptFactory.prepareHypotheses(input, evidenceIds);
        String raw = agentClient.complete(prompt.instructions(), prompt.input());
        try {
            return parseAndValidate(raw, prompt.evidenceIds());
        } catch (AgentOutputException | AgentOutputValidationException exception) {
            var repair = promptFactory.prepareRepair(raw, exception.getMessage(), prompt.evidenceIds());
            String repaired = agentClient.complete(repair.instructions(), repair.input());
            return parseAndValidate(repaired, repair.evidenceIds());
        }
    }

    private List<RootCauseHypothesis> parseAndValidate(String raw, Set<String> evidenceIds) {
        var hypotheses = parser.parseHypotheses(raw);
        validator.validateHypotheses(hypotheses, evidenceIds);
        return hypotheses;
    }
}
