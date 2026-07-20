package com.opspilot.evidence.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.opspilot.evidence.dto.EvidenceItem;
import com.opspilot.evidence.dto.EvidenceQuery;
import com.opspilot.evidence.exception.EvidenceCollectionException;
import com.opspilot.evidence.service.LokiEvidenceClient;
import com.opspilot.evidence.support.QueryTemplateRegistry;
import java.math.BigInteger;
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
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.util.UriComponentsBuilder;

/** Loki `query_range` 只读客户端实现。 */
@Service
public class LokiEvidenceClientImpl implements LokiEvidenceClient {

    private static final BigInteger NANOS_PER_SECOND = BigInteger.valueOf(1_000_000_000L);
    private static final int MAX_EVIDENCE_ITEMS = 50;

    private final RestClient restClient;
    private final QueryTemplateRegistry templateRegistry;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public LokiEvidenceClientImpl(
        @Value("${opspilot.evidence.loki.base-url:http://localhost:3100}") String baseUrl,
        QueryTemplateRegistry templateRegistry
    ) {
        this.restClient = createRestClient(baseUrl);
        this.templateRegistry = templateRegistry;
    }

    @Override
    public List<EvidenceItem> collect(EvidenceQuery query) {
        var evidence = new ArrayList<EvidenceItem>();
        templateRegistry.renderLokiQueries(query).forEach((templateId, logql) -> {
            var requestUri = UriComponentsBuilder.fromPath("/loki/api/v1/query_range")
                .queryParam("query", logql)
                .queryParam("start", toNanoseconds(query.start()))
                .queryParam("end", toNanoseconds(query.end()))
                .queryParam("limit", 50)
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
                    EvidenceItem.SourceType.LOKI,
                    exception.getStatusCode().value(),
                    "Loki 查询失败，HTTP " + exception.getStatusCode().value(),
                    exception
                );
            } catch (ResourceAccessException exception) {
                throw new EvidenceCollectionException(
                    EvidenceItem.SourceType.LOKI,
                    null,
                    "Loki 查询超时或网络不可达",
                    exception
                );
            }
            evidence.addAll(parseStreams(templateId, response));
        });
        return evidence.stream().limit(MAX_EVIDENCE_ITEMS).toList();
    }

    private List<EvidenceItem> parseStreams(String templateId, String response) {
        try {
            JsonNode root = objectMapper.readTree(response);
            JsonNode result = root == null ? null : root.path("data").path("result");
            if (root == null || !"success".equals(root.path("status").asText())
                || !"streams".equals(root.path("data").path("resultType").asText())
                || !result.isArray()) {
                throw new IllegalArgumentException("缺少 success/streams/data.result");
            }
            var evidence = new ArrayList<EvidenceItem>();
            for (JsonNode stream : result) {
                Map<String, String> metadata = fields(stream.path("stream"));
                for (JsonNode entry : stream.path("values")) {
                    evidence.add(new EvidenceItem(
                        EvidenceItem.SourceType.LOKI,
                        templateId,
                        fromNanoseconds(entry.get(0).asText()),
                        entry.get(1).asText(),
                        metadata
                    ));
                }
            }
            return evidence;
        } catch (Exception exception) {
            throw new EvidenceCollectionException(
                EvidenceItem.SourceType.LOKI,
                null,
                "Loki 响应不符合预期契约",
                exception
            );
        }
    }

    private Map<String, String> fields(JsonNode node) {
        var values = new LinkedHashMap<String, String>();
        node.properties().forEach(entry -> values.put(entry.getKey(), entry.getValue().asText()));
        return values;
    }

    private String toNanoseconds(Instant instant) {
        return BigInteger.valueOf(instant.getEpochSecond())
            .multiply(NANOS_PER_SECOND)
            .add(BigInteger.valueOf(instant.getNano()))
            .toString();
    }

    private Instant fromNanoseconds(String value) {
        BigInteger[] secondsAndNanos = new BigInteger(value).divideAndRemainder(NANOS_PER_SECOND);
        return Instant.ofEpochSecond(secondsAndNanos[0].longValueExact(), secondsAndNanos[1].longValueExact());
    }

    /** 连接超时 1 秒、读取超时 3 秒，防止 Loki 故障拖住诊断线程。 */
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
