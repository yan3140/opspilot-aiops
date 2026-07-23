package com.opspilot.support;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.core.env.PropertiesPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.EncodedResource;

class AiEmbeddingLocalConfigurationTest {

    @Test
    void localProfileShouldSeparateZhipuEmbeddingAndAgentResponsesModel() throws IOException {
        StandardEnvironment environment = new StandardEnvironment();
        environment.getPropertySources()
            .addFirst(new PropertiesPropertySource("test-env", mapProperties(Map.of(
                "ZHIPU_KEY", "test-zhipu-key",
                "OPENAI_API_KEY", "test-agent-key"
            ))));
        addYaml(environment, "application-local.yml");
        addYaml(environment, "application.yml");

        assertThat(environment.getProperty("spring.ai.model.embedding")).isEqualTo("openai");
        assertThat(environment.getProperty("spring.ai.vectorstore.type")).isEqualTo("pgvector");
        assertThat(environment.getProperty("spring.ai.openai.embedding.api-key")).isEqualTo("test-zhipu-key");
        assertThat(environment.getProperty("spring.ai.openai.embedding.base-url"))
            .isEqualTo("https://open.bigmodel.cn/api/paas/v4/");
        assertThat(environment.getProperty("spring.ai.openai.embedding.model")).isEqualTo("embedding-3");
        assertThat(environment.getProperty("spring.ai.openai.embedding.dimensions")).isEqualTo("1536");

        assertThat(environment.getProperty("opspilot.ai.agent.api-key")).isEqualTo("test-agent-key");
        assertThat(environment.getProperty("opspilot.ai.agent.responses-url"))
            .isEqualTo("https://api.wenwenai.org/v1/responses");
        assertThat(environment.getProperty("opspilot.ai.agent.model")).isEqualTo("gpt-5.6");
        assertThat(environment.getProperty("opspilot.ai.agent.reasoning-effort")).isEqualTo("medium");
        assertThat(environment.getProperty("opspilot.ai.agent.stream")).isEqualTo("false");
        assertThat(environment.getProperty("opspilot.ai.agent.store")).isEqualTo("false");
        assertThat(environment.getProperty("opspilot.ai.agent.user-agent")).isEqualTo("curl/8.9.1");
    }

    private static java.util.Properties mapProperties(Map<String, String> values) {
        java.util.Properties properties = new java.util.Properties();
        properties.putAll(values);
        return properties;
    }

    private static void addYaml(StandardEnvironment environment, String path) throws IOException {
        Resource resource = new ClassPathResource(path);
        YamlPropertiesFactoryBean factory = new YamlPropertiesFactoryBean();
        factory.setResources(new EncodedResource(resource, "UTF-8").getResource());
        java.util.Properties properties = factory.getObject();
        environment.getPropertySources().addLast(new PropertiesPropertySource(path, properties));
    }
}
