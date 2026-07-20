package com.opspilot.evidence.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.opspilot.evidence.dto.EvidenceItem;
import com.opspilot.evidence.dto.EvidenceQuery;
import com.opspilot.evidence.exception.EvidenceCollectionException;
import com.opspilot.evidence.service.PrometheusEvidenceClient;
import com.opspilot.evidence.support.QueryTemplateRegistry;
import java.net.http.HttpClient;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.util.UriComponentsBuilder;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.client.ResourceAccessException;

/** Prometheus `query_range` 只读客户端实现。 */
@Service
public class PrometheusEvidenceClientImpl implements PrometheusEvidenceClient {

    private static final int MAX_EVIDENCE_ITEMS = 50;

    private final RestClient restClient;
    private final QueryTemplateRegistry templateRegistry;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public PrometheusEvidenceClientImpl(
        @Value("${opspilot.evidence.prometheus.base-url:http://localhost:9090}") String baseUrl,
        QueryTemplateRegistry templateRegistry
    ) {
        this.restClient = createRestClient(baseUrl);
        this.templateRegistry = templateRegistry;
    }

    @Override
    public List<EvidenceItem> collect(EvidenceQuery query) {
        var evidence = new ArrayList<EvidenceItem>();
        templateRegistry.renderPrometheusQueries(query).forEach((templateId, promql) -> {
            var requestUri = UriComponentsBuilder.fromPath("/api/v1/query_range")
                .queryParam("query", promql)
                .queryParam("start", query.start().toString())
                .queryParam("end", query.end().toString())
                .queryParam("step", "30s")
                .build()
                .encode()
                .toUri();
            String response;
            try {
                response = restClient.get()
                    .uri(requestUri)
                    .retrieve()
                    .body(String.class);
            } catch (RestClientResponseException exception) {
                throw new EvidenceCollectionException(
                    EvidenceItem.SourceType.PROMETHEUS,
                    exception.getStatusCode().value(),
                    "Prometheus 查询失败，HTTP " + exception.getStatusCode().value(),
                    exception
                );
            } catch (ResourceAccessException exception) {
                throw new EvidenceCollectionException(
                    EvidenceItem.SourceType.PROMETHEUS,
                    null,
                    "Prometheus 查询超时或网络不可达",
                    exception
                );
            }
            evidence.addAll(parseMatrix(templateId, response));
        });
        return evidence.stream().limit(MAX_EVIDENCE_ITEMS).toList();
    }

    private List<EvidenceItem> parseMatrix(String templateId, String response) {
        try {
            JsonNode root = objectMapper.readTree(response);
            JsonNode result = root == null ? null : root.path("data").path("result");
            if (root == null || !"success".equals(root.path("status").asText())
                || !"matrix".equals(root.path("data").path("resultType").asText())
                || !result.isArray()) {
                throw new IllegalArgumentException("缺少 success/matrix/data.result");
            }
            var evidence = new ArrayList<EvidenceItem>();
            for (JsonNode series : result) {
                Map<String, String> metadata = fields(series.path("metric"));
                for (JsonNode sample : series.path("values")) {
                    evidence.add(new EvidenceItem(
                        EvidenceItem.SourceType.PROMETHEUS,
                        templateId,
                        Instant.ofEpochSecond(sample.get(0).asLong()),
                        sample.get(1).asText(),
                        metadata
                    ));
                }
            }
            return evidence;
        } catch (Exception exception) {
            throw new EvidenceCollectionException(
                EvidenceItem.SourceType.PROMETHEUS,
                null,
                "Prometheus 响应不符合预期契约",
                exception
            );
        }
    }

    private Map<String, String> fields(JsonNode node) {
        var values = new LinkedHashMap<String, String>();
        node.properties().forEach(entry -> values.put(entry.getKey(), entry.getValue().asText()));
        return values;
    }

    /** 连接超时 1 秒、读取超时 3 秒，避免证据依赖长期占用诊断线程。 */
    private RestClient createRestClient(String baseUrl) {
        HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(1))
            .build();
        var requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(Duration.ofSeconds(3));
        return RestClient.builder()
            .baseUrl(baseUrl)
            .requestFactory(requestFactory)
            .build();
    }
}
