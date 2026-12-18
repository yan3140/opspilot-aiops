package com.opspilot.diagnosis.service.impl;

import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.status;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import com.opspilot.diagnosis.config.AgentModelProperties;
import com.opspilot.diagnosis.exception.AgentClientException;
import com.opspilot.diagnosis.support.AgentRetryExecutor;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.prompt.Prompt;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

class WenwenResponsesAgentClientTest {

    @RegisterExtension
    static WireMockExtension wireMock = WireMockExtension.newInstance()
        .options(wireMockConfig().dynamicPort())
        .build();

    @Test
    void adapts_responses_api_to_spring_ai_chat_model() {
        wireMock.stubFor(post(urlEqualTo("/v1/responses"))
            .willReturn(okJson("""
                {"output_text":"{\\"ok\\":true}"}
                """)));
        ChatModel model = model();

        String text = model.call(new Prompt(List.of(new SystemMessage("instructions"), new UserMessage("input"))))
            .getResult()
            .getOutput()
            .getText();

        assertThat(text).isEqualTo("{\"ok\":true}");
        wireMock.verify(postRequestedFor(urlEqualTo("/v1/responses"))
            .withRequestBody(com.github.tomakehurst.wiremock.client.WireMock.matchingJsonPath("$.max_output_tokens", equalTo("1024")))
            .withHeader("Authorization", equalTo("Bearer test-key"))
            .withHeader("User-Agent", equalTo("curl/8.9.1")));
    }

    @Test
    void rejectsOversizedRequestBeforeHttpOrRetry() {
        assertThatThrownBy(() -> model().call(new Prompt(List.of(new SystemMessage("s"),
            new UserMessage("异常".repeat(10000))))))
            .isInstanceOfSatisfying(AgentClientException.class, e -> {
                assertThat(e.retryable()).isFalse();
                assertThat(e.getMessage()).contains("CONTEXT_BUDGET_EXCEEDED");
            });
        wireMock.verify(0, postRequestedFor(urlEqualTo("/v1/responses")));
    }

    @Test
    void retries_429_and_does_not_retry_403() {
        wireMock.stubFor(post(urlEqualTo("/v1/responses"))
            .inScenario("retry")
            .whenScenarioStateIs(com.github.tomakehurst.wiremock.stubbing.Scenario.STARTED)
            .willReturn(status(429))
            .willSetStateTo("ok"));
        wireMock.stubFor(post(urlEqualTo("/v1/responses"))
            .inScenario("retry")
            .whenScenarioStateIs("ok")
            .willReturn(okJson("{\"output_text\":\"done\"}")));

        assertThat(model()
            .call(new Prompt(List.of(new SystemMessage("i"), new UserMessage("x"))))
            .getResult()
            .getOutput()
            .getText()
        ).isEqualTo("done");

        wireMock.resetAll();
        wireMock.stubFor(post(urlEqualTo("/v1/responses")).willReturn(status(403)));
        assertThatThrownBy(() -> model()
            .call(new Prompt(List.of(new SystemMessage("i"), new UserMessage("x")))))
            .isInstanceOfSatisfying(AgentClientException.class, exception -> {
                assertThat(exception.httpStatus()).isEqualTo(403);
                assertThat(exception.retryable()).isFalse();
            });
    }

    private AgentModelProperties properties() {
        return new AgentModelProperties(
            "test-key",
            wireMock.baseUrl() + "/v1/responses",
            "gpt-5.4",
            "instructions",
            "medium",
            false,
            false,
            "curl/8.9.1",
            Duration.ofSeconds(1),
            Duration.ofSeconds(1)
        );
    }

    private WenwenResponsesChatModel model() {
        var properties = properties();
        return new WenwenResponsesChatModel(
            properties,
            retryWithoutSleep(),
            RestClient.builder()
                .baseUrl(properties.responsesUrl())
                .requestFactory(new SimpleClientHttpRequestFactory())
                .build()
        );
    }

    private AgentRetryExecutor retryWithoutSleep() {
        List<Duration> sleeps = new ArrayList<>();
        return new AgentRetryExecutor(List.of(Duration.ZERO, Duration.ZERO, Duration.ZERO), sleeps::add);
    }
}
