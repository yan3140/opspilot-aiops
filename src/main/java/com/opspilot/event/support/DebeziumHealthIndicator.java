package com.opspilot.event.support;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.http.HttpClient;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestOperations;
import org.springframework.web.client.RestTemplate;

/** Connector RUNNING 不代表任务健康；把真实 CDC 故障暴露给 Actuator 而非仅记录日志。 */
@Component("debeziumHealthIndicator")
@ConditionalOnProperty(name = "opspilot.event.publisher-mode", havingValue = "cdc")
@ConditionalOnProperty(name = "opspilot.event.cdc.health-enabled", havingValue = "true")
public class DebeziumHealthIndicator implements HealthIndicator {

    private final RestOperations client;
    private final String statusUrl;
    private final ObjectMapper mapper = new ObjectMapper();

    @Autowired
    public DebeziumHealthIndicator(
        @Value("${opspilot.event.cdc.connect-url}") String baseUrl,
        @Value("${opspilot.event.cdc.connector-name:opspilot-outbox-cdc}") String name
    ) {
        this(boundedClient(), baseUrl, name);
    }

    DebeziumHealthIndicator(RestOperations client, String baseUrl, String name) {
        this.client = client;
        this.statusUrl = baseUrl.replaceAll("/+$", "") + "/connectors/" + name + "/status";
    }

    @Override
    public Health health() {
        try {
            var body = mapper.readTree(client.getForObject(statusUrl, String.class));
            if (body == null || !"RUNNING".equals(body.path("connector").path("state").asText())) {
                return Health.down().withDetail("reason", "connector_not_running").build();
            }
            var tasks = body.path("tasks");
            if (!tasks.isArray() || tasks.isEmpty()) {
                return Health.down().withDetail("reason", "no_running_tasks").build();
            }
            for (var task : tasks) {
                if (!"RUNNING".equals(task.path("state").asText())) {
                    return Health.down().withDetail("reason", "task_not_running")
                        .withDetail("task", task.path("id").asInt()).build();
                }
            }
            return Health.up().withDetail("tasks", tasks.size()).build();
        } catch (Exception exception) {
            // Connect 返回的 trace 可能含内部连接信息，不把原始响应或异常消息公开给健康端点。
            return Health.down().withDetail("reason", "connect_unavailable_or_invalid_response").build();
        }
    }

    private static RestOperations boundedClient() {
        var http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
        var factory = new JdkClientHttpRequestFactory(http);
        factory.setReadTimeout(Duration.ofSeconds(3));
        return new RestTemplate(factory);
    }
}
