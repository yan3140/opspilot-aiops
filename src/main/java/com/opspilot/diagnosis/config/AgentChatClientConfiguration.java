package com.opspilot.diagnosis.config;

import com.opspilot.diagnosis.service.impl.WenwenResponsesChatModel;
import com.opspilot.diagnosis.support.AgentRetryExecutor;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Spring AI ChatClient 配置；业务层只依赖 Spring AI 客户端，不直接拼 HTTP 请求。 */
@Configuration
@EnableConfigurationProperties(AgentModelProperties.class)
public class AgentChatClientConfiguration {

    @Bean
    ChatModel opsPilotAgentChatModel(AgentModelProperties properties, AgentRetryExecutor retryExecutor,
                                    com.opspilot.diagnosis.support.AgentContextBudget budget) {
        return new WenwenResponsesChatModel(properties, retryExecutor, budget);
    }

    @Bean
    ChatClient opsPilotAgentChatClient(ChatModel opsPilotAgentChatModel) {
        return ChatClient.create(opsPilotAgentChatModel);
    }
}
