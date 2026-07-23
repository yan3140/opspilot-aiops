package com.opspilot.diagnosis.support;

import com.opspilot.diagnosis.dto.AgentDiagnosisInput;
import com.opspilot.diagnosis.dto.RecommendedAction;
import com.opspilot.diagnosis.dto.ScoredHypothesis;
import com.opspilot.diagnosis.exception.AgentOutputException;
import com.opspilot.diagnosis.exception.AgentOutputValidationException;
import com.opspilot.diagnosis.service.AgentDiagnosisClient;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Component;

/** 生成“人工排查建议”，并通过校验器阻断自动化危险动作。 */
@Component
public class RecommendedActionGenerator {

    private final AgentDiagnosisClient agentClient;
    private final AgentPromptFactory promptFactory;
    private final AgentOutputParser parser;
    private final AgentOutputValidator validator;

    public RecommendedActionGenerator(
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

    public List<RecommendedAction> generate(
        AgentDiagnosisInput input,
        List<ScoredHypothesis> hypotheses,
        Set<String> evidenceIds
    ) {
        String raw = agentClient.complete(
            promptFactory.actionInstructions(evidenceIds),
            promptFactory.actionInput(input, hypotheses)
        );
        try {
            return parseAndValidate(raw, evidenceIds);
        } catch (AgentOutputException | AgentOutputValidationException exception) {
            String repaired = agentClient.complete(
                promptFactory.repairInstructions(evidenceIds),
                promptFactory.repairInput(raw, exception.getMessage())
            );
            return parseAndValidate(repaired, evidenceIds);
        }
    }

    private List<RecommendedAction> parseAndValidate(String raw, Set<String> evidenceIds) {
        var actions = parser.parseActions(raw);
        validator.validateActions(actions, evidenceIds);
        return actions;
    }
}
