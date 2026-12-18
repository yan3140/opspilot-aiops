package com.opspilot.diagnosis.service.impl;

import com.opspilot.diagnosis.service.AgentDiagnosisClient;
import com.opspilot.observability.support.OpsPilotMetrics;
import java.util.List;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.stereotype.Service;

/** 诊断模型调用入口：通过 Spring AI ChatClient 发送 Prompt，避免业务层直接拼 HTTP 请求。 */

@Service
public class SpringAiAgentDiagnosisClient implements AgentDiagnosisClient {

    private final ChatClient chatClient;
    private final OpsPilotMetrics metrics;
    private final com.opspilot.diagnosis.support.AgentContextBudget budget;

    public SpringAiAgentDiagnosisClient(ChatClient opsPilotAgentChatClient, OpsPilotMetrics metrics) {
        this(opsPilotAgentChatClient, metrics, new com.opspilot.diagnosis.support.AgentContextBudget());
    }

    @org.springframework.beans.factory.annotation.Autowired
    public SpringAiAgentDiagnosisClient(ChatClient opsPilotAgentChatClient, OpsPilotMetrics metrics,
                                        com.opspilot.diagnosis.support.AgentContextBudget budget) {
        this.chatClient = opsPilotAgentChatClient;
        this.metrics = metrics;
        this.budget = budget;
    }

    @Override
    public String complete(String instructions, String input) {
        budget.requireFits(instructions, input);
        return metrics.recordModelCall(() -> chatClient
                .prompt(new Prompt(List.of(new SystemMessage(instructions), new UserMessage(input)),
                    org.springframework.ai.chat.prompt.ChatOptions.builder().maxTokens(budget.outputTokens()).build()))
                .call()
                .content()
        );
    }
}
