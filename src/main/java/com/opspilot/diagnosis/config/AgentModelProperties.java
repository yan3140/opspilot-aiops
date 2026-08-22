package com.opspilot.diagnosis.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Agent 模型调用配置。
 *
 * <p>这里单独建配置类，是为了把 Task 8 的 Zhipu Embedding 和 Task 9 的诊断模型彻底隔离：
 * Embedding 只负责向量化，Agent 只负责证据约束下的推理生成，两者的密钥和接口不能混用。</p>
 */

@ConfigurationProperties(prefix = "opspilot.ai.agent")
public record AgentModelProperties(
    String apiKey,
    String responsesUrl,
    String model,
    String instructions,
    String reasoningEffort,
    boolean stream,
    boolean store,
    String userAgent,
    Duration connectTimeout,
    Duration readTimeout
) {

    public AgentModelProperties {
        responsesUrl = defaultValue(responsesUrl, "https://api.wenwenai.org/v1/responses");
        model = defaultValue(model, "gpt-5.4");
        instructions = defaultValue(instructions, "You are an OpsPilot AI diagnosis assistant.");
        reasoningEffort = defaultValue(reasoningEffort, "medium");
        userAgent = defaultValue(userAgent, "curl/8.9.1");
        connectTimeout = connectTimeout == null ? Duration.ofSeconds(10) : connectTimeout;
        readTimeout = readTimeout == null ? Duration.ofSeconds(120) : readTimeout;
    }

    private static String defaultValue(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }
}
