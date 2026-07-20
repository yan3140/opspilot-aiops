package com.opspilot.evidence.service.impl;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.serverError;
import static com.github.tomakehurst.wiremock.client.WireMock.status;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import com.opspilot.evidence.dto.EvidenceItem;
import com.opspilot.evidence.dto.EvidenceQuery;
import com.opspilot.evidence.exception.EvidenceCollectionException;
import com.opspilot.evidence.service.LokiEvidenceClient;
import com.opspilot.evidence.service.PrometheusEvidenceClient;
import com.opspilot.evidence.support.QueryTemplateRegistry;
import java.time.Duration;
import java.time.Instant;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

class EvidenceClientTest {

    @RegisterExtension
    static WireMockExtension wireMock = WireMockExtension.newInstance()
        .options(wireMockConfig().dynamicPort())
        .build();

    @Test
    void rejects_a_query_window_longer_than_thirty_minutes_before_network_access() {
        assertThatThrownBy(() -> new EvidenceQuery(
            "checkout", "prod", null,
            Instant.parse("2026-07-20T01:29:59Z"),
            Instant.parse("2026-07-20T02:00:00Z")
        )).isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("30");

        assertThat(wireMock.getAllServeEvents()).isEmpty();
    }

    @Test
    void rejects_blank_service_or_environment_before_network_access() {
        Instant start = Instant.parse("2026-07-20T01:50:00Z");
        Instant end = Instant.parse("2026-07-20T02:00:00Z");

        assertThatThrownBy(() -> new EvidenceQuery(" ", "prod", null, start, end))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("service");
        assertThatThrownBy(() -> new EvidenceQuery("checkout", "", null, start, end))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("environment");
        assertThat(wireMock.getAllServeEvents()).isEmpty();
    }

    @Test
    void collects_prometheus_metrics_only_through_the_registered_query_templates() {
        wireMock.stubFor(get(urlPathEqualTo("/api/v1/query_range"))
            .willReturn(okJson("""
                {
                  "status": "success",
                  "data": {
                    "resultType": "matrix",
                    "result": [{
                      "metric": {"instance": "checkout-01"},
                      "values": [[1784512800, "0.42"]]
                    }]
                  }
                }
                """)));
        QueryTemplateRegistry registry = new QueryTemplateRegistry();
        EvidenceQuery query = new EvidenceQuery(
            "checkout", "prod", null,
            Instant.parse("2026-07-20T01:50:00Z"),
            Instant.parse("2026-07-20T02:00:00Z")
        );
        PrometheusEvidenceClient client = new PrometheusEvidenceClientImpl(wireMock.baseUrl(), registry);

        var evidence = client.collect(query);

        assertThat(registry.prometheusTemplateIds()).containsExactly(
            "http-latency-p95", "http-error-rate", "jvm-heap", "db-pool-pending"
        );
        assertThat(evidence).hasSize(4)
            .extracting(EvidenceItem::templateId)
            .containsExactlyElementsOf(registry.prometheusTemplateIds());
        assertThat(evidence).allSatisfy(item -> {
            assertThat(item.sourceType()).isEqualTo(EvidenceItem.SourceType.PROMETHEUS);
            assertThat(item.observedAt()).isEqualTo(Instant.parse("2026-07-20T02:00:00Z"));
            assertThat(item.content()).isEqualTo("0.42");
            assertThat(item.metadata()).containsEntry("instance", "checkout-01");
        });
        wireMock.verify(4, getRequestedFor(urlPathEqualTo("/api/v1/query_range"))
            .withQueryParam("start", equalTo(query.start().toString()))
            .withQueryParam("end", equalTo(query.end().toString()))
            .withQueryParam("step", equalTo("30s")));
        assertThat(wireMock.getAllServeEvents())
            .extracting(event -> event.getRequest().queryParameter("query").firstValue())
            .containsExactlyInAnyOrderElementsOf(registry.renderPrometheusQueries(query).values());
    }

    @Test
    void collects_loki_logs_only_through_the_registered_query_templates() {
        wireMock.stubFor(get(urlPathEqualTo("/loki/api/v1/query_range"))
            .willReturn(okJson("""
                {
                  "status": "success",
                  "data": {
                    "resultType": "streams",
                    "result": [{
                      "stream": {"level": "ERROR", "instance": "checkout-01"},
                      "values": [["1784512800000000000", "connection acquisition timeout"]]
                    }]
                  }
                }
                """)));
        QueryTemplateRegistry registry = new QueryTemplateRegistry();
        EvidenceQuery query = new EvidenceQuery(
            "checkout", "prod", "trace-42",
            Instant.parse("2026-07-20T01:50:00Z"),
            Instant.parse("2026-07-20T02:00:00Z")
        );
        LokiEvidenceClient client = new LokiEvidenceClientImpl(wireMock.baseUrl(), registry);

        var evidence = client.collect(query);

        assertThat(registry.lokiTemplateIds()).containsExactly("service-error-logs", "trace-logs");
        assertThat(evidence).hasSize(2)
            .extracting(EvidenceItem::templateId)
            .containsExactlyElementsOf(registry.lokiTemplateIds());
        assertThat(evidence).allSatisfy(item -> {
            assertThat(item.sourceType()).isEqualTo(EvidenceItem.SourceType.LOKI);
            assertThat(item.observedAt()).isEqualTo(Instant.parse("2026-07-20T02:00:00Z"));
            assertThat(item.content()).isEqualTo("connection acquisition timeout");
            assertThat(item.metadata()).containsEntry("level", "ERROR");
        });
        wireMock.verify(2, getRequestedFor(urlPathEqualTo("/loki/api/v1/query_range"))
            .withQueryParam("start", equalTo("1784512200000000000"))
            .withQueryParam("end", equalTo("1784512800000000000"))
            .withQueryParam("limit", equalTo("50")));
        assertThat(wireMock.getAllServeEvents())
            .extracting(event -> event.getRequest().queryParameter("query").firstValue())
            .containsExactlyInAnyOrderElementsOf(registry.renderLokiQueries(query).values());
    }

    @Test
    void skips_the_trace_log_template_when_no_trace_id_is_available() {
        wireMock.stubFor(get(urlPathEqualTo("/loki/api/v1/query_range"))
            .willReturn(okJson("""
                {"status":"success","data":{"resultType":"streams","result":[]}}
                """)));
        QueryTemplateRegistry registry = new QueryTemplateRegistry();
        EvidenceQuery query = new EvidenceQuery(
            "checkout", "prod", null,
            Instant.parse("2026-07-20T01:50:00Z"),
            Instant.parse("2026-07-20T02:00:00Z")
        );
        LokiEvidenceClient client = new LokiEvidenceClientImpl(wireMock.baseUrl(), registry);

        assertThat(client.collect(query)).isEmpty();

        assertThat(registry.renderLokiQueries(query)).containsOnlyKeys("service-error-logs");
        wireMock.verify(1, getRequestedFor(urlPathEqualTo("/loki/api/v1/query_range")));
    }

    @Test
    void returns_empty_lists_for_successful_responses_without_evidence() {
        String emptyPrometheus = """
            {"status":"success","data":{"resultType":"matrix","result":[]}}
            """;
        String emptyLoki = """
            {"status":"success","data":{"resultType":"streams","result":[]}}
            """;
        wireMock.stubFor(get(urlPathEqualTo("/api/v1/query_range"))
            .willReturn(okJson(emptyPrometheus)));
        wireMock.stubFor(get(urlPathEqualTo("/loki/api/v1/query_range"))
            .willReturn(okJson(emptyLoki)));
        QueryTemplateRegistry registry = new QueryTemplateRegistry();
        EvidenceQuery query = new EvidenceQuery(
            "checkout", "prod", null,
            Instant.parse("2026-07-20T01:50:00Z"),
            Instant.parse("2026-07-20T02:00:00Z")
        );

        assertThat(new PrometheusEvidenceClientImpl(wireMock.baseUrl(), registry).collect(query)).isEmpty();
        assertThat(new LokiEvidenceClientImpl(wireMock.baseUrl(), registry).collect(query)).isEmpty();
    }

    @Test
    void caps_each_evidence_source_at_fifty_items() {
        wireMock.stubFor(get(urlPathEqualTo("/api/v1/query_range"))
            .willReturn(okJson(prometheusResponse(20))));
        wireMock.stubFor(get(urlPathEqualTo("/loki/api/v1/query_range"))
            .willReturn(okJson(lokiResponse(30))));
        QueryTemplateRegistry registry = new QueryTemplateRegistry();
        EvidenceQuery query = new EvidenceQuery(
            "checkout", "prod", "trace-42",
            Instant.parse("2026-07-20T01:50:00Z"),
            Instant.parse("2026-07-20T02:00:00Z")
        );

        assertThat(new PrometheusEvidenceClientImpl(wireMock.baseUrl(), registry).collect(query))
            .hasSize(50);
        assertThat(new LokiEvidenceClientImpl(wireMock.baseUrl(), registry).collect(query))
            .hasSize(50);
    }

    @Test
    void exposes_rate_limits_and_server_failures_instead_of_returning_fake_empty_evidence() {
        wireMock.stubFor(get(urlPathEqualTo("/api/v1/query_range"))
            .willReturn(status(429)));
        wireMock.stubFor(get(urlPathEqualTo("/loki/api/v1/query_range"))
            .willReturn(serverError()));
        QueryTemplateRegistry registry = new QueryTemplateRegistry();
        EvidenceQuery query = new EvidenceQuery(
            "checkout", "prod", null,
            Instant.parse("2026-07-20T01:50:00Z"),
            Instant.parse("2026-07-20T02:00:00Z")
        );

        assertThatThrownBy(() -> new PrometheusEvidenceClientImpl(wireMock.baseUrl(), registry).collect(query))
            .isInstanceOfSatisfying(EvidenceCollectionException.class, exception -> {
                assertThat(exception.sourceType()).isEqualTo(EvidenceItem.SourceType.PROMETHEUS);
                assertThat(exception.httpStatus()).isEqualTo(429);
            });
        assertThatThrownBy(() -> new LokiEvidenceClientImpl(wireMock.baseUrl(), registry).collect(query))
            .isInstanceOfSatisfying(EvidenceCollectionException.class, exception -> {
                assertThat(exception.sourceType()).isEqualTo(EvidenceItem.SourceType.LOKI);
                assertThat(exception.httpStatus()).isEqualTo(500);
            });
    }

    @Test
    void times_out_slow_prometheus_and_loki_calls_after_three_seconds() {
        wireMock.stubFor(get(urlPathEqualTo("/api/v1/query_range"))
            .willReturn(aResponse().withFixedDelay(3_500).withBody("{}")));
        wireMock.stubFor(get(urlPathEqualTo("/loki/api/v1/query_range"))
            .willReturn(aResponse().withFixedDelay(3_500).withBody("{}")));
        QueryTemplateRegistry registry = new QueryTemplateRegistry();
        EvidenceQuery query = new EvidenceQuery(
            "checkout", "prod", null,
            Instant.parse("2026-07-20T01:50:00Z"),
            Instant.parse("2026-07-20T02:00:00Z")
        );

        assertTimesOut(
            () -> new PrometheusEvidenceClientImpl(wireMock.baseUrl(), registry).collect(query),
            EvidenceItem.SourceType.PROMETHEUS
        );
        assertTimesOut(
            () -> new LokiEvidenceClientImpl(wireMock.baseUrl(), registry).collect(query),
            EvidenceItem.SourceType.LOKI
        );
    }

    @Test
    void rejects_malformed_success_responses_instead_of_treating_them_as_no_evidence() {
        wireMock.stubFor(get(urlPathEqualTo("/api/v1/query_range"))
            .willReturn(okJson("{}")));
        wireMock.stubFor(get(urlPathEqualTo("/loki/api/v1/query_range"))
            .willReturn(okJson("{}")));
        QueryTemplateRegistry registry = new QueryTemplateRegistry();
        EvidenceQuery query = new EvidenceQuery(
            "checkout", "prod", null,
            Instant.parse("2026-07-20T01:50:00Z"),
            Instant.parse("2026-07-20T02:00:00Z")
        );

        assertContractFailure(
            () -> new PrometheusEvidenceClientImpl(wireMock.baseUrl(), registry).collect(query),
            EvidenceItem.SourceType.PROMETHEUS
        );
        assertContractFailure(
            () -> new LokiEvidenceClientImpl(wireMock.baseUrl(), registry).collect(query),
            EvidenceItem.SourceType.LOKI
        );
    }

    private void assertContractFailure(Runnable call, EvidenceItem.SourceType sourceType) {
        assertThatThrownBy(call::run)
            .isInstanceOfSatisfying(EvidenceCollectionException.class, exception -> {
                assertThat(exception.sourceType()).isEqualTo(sourceType);
                assertThat(exception.httpStatus()).isNull();
            });
    }

    private void assertTimesOut(Runnable call, EvidenceItem.SourceType sourceType) {
        long startedAt = System.nanoTime();
        assertThatThrownBy(call::run)
            .isInstanceOfSatisfying(EvidenceCollectionException.class, exception -> {
                assertThat(exception.sourceType()).isEqualTo(sourceType);
                assertThat(exception.httpStatus()).isNull();
            });
        assertThat(Duration.ofNanos(System.nanoTime() - startedAt))
            .isLessThan(Duration.ofSeconds(4));
    }

    private String prometheusResponse(int sampleCount) {
        String values = IntStream.range(0, sampleCount)
            .mapToObj(index -> "[1784512800,\"" + index + "\"]")
            .collect(Collectors.joining(","));
        return """
            {"status":"success","data":{"resultType":"matrix","result":[
              {"metric":{"instance":"checkout-01"},"values":[%s]}
            ]}}
            """.formatted(values);
    }

    private String lokiResponse(int entryCount) {
        String values = IntStream.range(0, entryCount)
            .mapToObj(index -> "[\"1784512800000000000\",\"error-" + index + "\"]")
            .collect(Collectors.joining(","));
        return """
            {"status":"success","data":{"resultType":"streams","result":[
              {"stream":{"level":"ERROR"},"values":[%s]}
            ]}}
            """.formatted(values);
    }
}
