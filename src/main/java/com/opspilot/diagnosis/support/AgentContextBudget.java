package com.opspilot.diagnosis.support;

import com.opspilot.diagnosis.exception.AgentClientException;
import com.opspilot.knowledge.core.port.TokenCounter;
import com.opspilot.knowledge.core.retrieval.ContextBudget;
import com.opspilot.knowledge.support.OpsPilotTokenCounter;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** 与 RAG 使用同一配置和计数器；每次实际请求独立预留输出与协议误差。 */
@Component
public class AgentContextBudget {
    private final TokenCounter counter;
    private final ContextBudget budget;

    @Autowired
    public AgentContextBudget(TokenCounter counter,
        @Value("${opspilot.knowledge.retrieval.max-input-tokens:8192}") long total,
        @Value("${opspilot.knowledge.retrieval.reserved-output-tokens:1024}") long output,
        @Value("${opspilot.knowledge.retrieval.safety-margin-tokens:512}") long safety) {
        this.counter = counter;
        this.budget = new ContextBudget(total, output, safety);
        if (output < 1 || output > Integer.MAX_VALUE) throw new IllegalArgumentException("模型输出预算必须为正整数");
    }

    public AgentContextBudget() {
        this(new OpsPilotTokenCounter(), 8192, 1024, 512);
    }

    public long tokens(String instructions, String input) {
        return counter.countTokens(instructions) + counter.countTokens(input) + 16;
    }

    public boolean fits(String instructions, String input) {
        return tokens(instructions, input) <= budget.availableInputTokens();
    }

    public void requireFits(String instructions, String input) {
        if (!fits(instructions, input)) throw exceeded();
    }

    public int outputTokens() {
        return Math.toIntExact(budget.reservedOutputTokens());
    }

    public AgentClientException exceeded() {
        return new AgentClientException("CONTEXT_BUDGET_EXCEEDED: 必要指令、告警或证据无法放入上下文预算", null, false, null);
    }
}
