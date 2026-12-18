package com.opspilot.diagnosis.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.opspilot.diagnosis.config.AgentModelProperties;
import com.opspilot.diagnosis.exception.AgentClientException;
import com.opspilot.diagnosis.support.AgentRetryExecutor;
import java.net.http.HttpClient;
import java.util.List;
import java.util.Map;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

/**
 * Spring AI ChatModel 适配器：把中转站 Responses API 包装成 Spring AI 模型实现。
 *
 * <p>这样上层仍然使用 Spring AI 的 ChatClient/Graph/Prompt 能力；
 * HTTP 细节只停留在模型适配层，后续更换 OpenAI-compatible provider 时不影响诊断业务流。</p>
 */
public class WenwenResponsesChatModel implements ChatModel {

    private final AgentModelProperties properties;
    private final AgentRetryExecutor retryExecutor;
    private final RestClient restClient;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final com.opspilot.diagnosis.support.AgentContextBudget budget;

    public WenwenResponsesChatModel(AgentModelProperties properties, AgentRetryExecutor retryExecutor) {
        this(properties, retryExecutor, createRestClient(properties));
    }

    public WenwenResponsesChatModel(AgentModelProperties properties, AgentRetryExecutor retryExecutor,
                                    com.opspilot.diagnosis.support.AgentContextBudget budget) {
        this(properties, retryExecutor, createRestClient(properties), budget);
    }

    WenwenResponsesChatModel(AgentModelProperties properties, AgentRetryExecutor retryExecutor, RestClient restClient) {
        this(properties, retryExecutor, restClient, new com.opspilot.diagnosis.support.AgentContextBudget());
    }

    WenwenResponsesChatModel(AgentModelProperties properties, AgentRetryExecutor retryExecutor, RestClient restClient,
                            com.opspilot.diagnosis.support.AgentContextBudget budget) {
        this.properties = properties;
        this.retryExecutor = retryExecutor;
        this.restClient = restClient;
        this.budget = budget;
    }

    @Override
    public ChatResponse call(Prompt prompt) {
        // 在重试器外拒绝预算错误，避免不可恢复请求重复发送。
        budget.requireFits(systemText(prompt), userText(prompt));
        String content = retryExecutor.execute(() -> doComplete(prompt));
        return new ChatResponse(
            List.of(new Generation(new AssistantMessage(content))),
            ChatResponseMetadata.builder().model(properties.model()).build()
        );
    }

    private String doComplete(Prompt prompt) {
        try {
            Map<String, Object> body = Map.of(
                "model", properties.model(),
                "instructions", systemText(prompt),
                "input", userText(prompt),
                "max_output_tokens", budget.outputTokens(),
                "reasoning", Map.of("effort", properties.reasoningEffort()),
                "stream", properties.stream(),
                "store", properties.store()
            );
            String response = restClient.post()
                .contentType(MediaType.APPLICATION_JSON)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + properties.apiKey())
                .header(HttpHeaders.USER_AGENT, properties.userAgent())
                .body(body)
                .retrieve()
                .body(String.class);
            return extractText(response);
        } catch (RestClientResponseException exception) {
            int status = exception.getStatusCode().value();
            throw new AgentClientException("Agent HTTP 调用失败: " + status, status, isRetryable(status), exception);
        } catch (ResourceAccessException exception) {
            throw new AgentClientException("Agent 网络访问失败", null, true, exception);
        }
    }

    private String systemText(Prompt prompt) {
        return prompt.getSystemMessage() == null ? properties.instructions() : prompt.getSystemMessage().getText();
    }

    private String userText(Prompt prompt) {
        return prompt.getUserMessage() == null ? prompt.getContents() : prompt.getUserMessage().getText();
    }

    private String extractText(String response) {
        try {
            JsonNode root = objectMapper.readTree(response);
            if (root.hasNonNull("output_text")) {
                return root.path("output_text").asText();
            }
            JsonNode output = root.path("output");
            if (output.isArray()) {
                for (JsonNode item : output) {
                    JsonNode content = item.path("content");
                    if (!content.isArray()) {
                        continue;
                    }
                    for (JsonNode part : content) {
                        if (part.hasNonNull("text")) {
                            return part.path("text").asText();
                        }
                    }
                }
            }
            throw new AgentClientException("Agent 响应缺少 output_text", null, false, null);
        } catch (AgentClientException exception) {
            throw exception;
        } catch (RuntimeException | java.io.IOException exception) {
            throw new AgentClientException("Agent 响应 JSON 解析失败", null, false, exception);
        }
    }

    private static boolean isRetryable(int status) {
        return status == 429 || status == 500 || status == 502 || status == 503 || status == 504;
    }

    private static RestClient createRestClient(AgentModelProperties properties) {
        HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(properties.connectTimeout())
            .build();
        var requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(properties.readTimeout());
        return RestClient.builder()
            .baseUrl(properties.responsesUrl())
            .requestFactory(requestFactory)
            .build();
    }
}
