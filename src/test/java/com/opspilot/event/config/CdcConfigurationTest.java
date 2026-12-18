package com.opspilot.event.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.opspilot.event.repository.OutboxEventRepository;
import com.opspilot.event.service.impl.OutboxPublisherServiceImpl;
import com.opspilot.event.support.DebeziumHealthIndicator;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.FileSystemResource;
import org.springframework.kafka.core.KafkaTemplate;

class CdcConfigurationTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
        .withBean(OutboxEventRepository.class, () -> mock(OutboxEventRepository.class))
        .withBean(KafkaTemplate.class, () -> mock(KafkaTemplate.class))
        .withUserConfiguration(OutboxPublisherServiceImpl.class);

    @Test
    void cdc_profile_has_valid_yaml_and_preserves_the_original_consumer_contract() throws Exception {
        var source = new YamlPropertySourceLoader()
            .load("cdc", new ClassPathResource("application-cdc.yml")).getFirst();
        assertThat(source.getProperty("opspilot.event.publisher-mode")).isEqualTo("cdc");
        assertThat(source.getProperty("spring.kafka.consumer.enable-auto-commit")).isEqualTo(false);
        assertThat(source.getProperty("spring.kafka.consumer.group-id")).isNull();
        assertThat(source.getProperty("spring.kafka.listener.ack-mode")).isEqualTo("record");
        var defaults = new YamlPropertySourceLoader()
            .load("defaults", new ClassPathResource("application.yml")).getFirst();
        assertThat(defaults.getProperty("opspilot.event.publisher-mode")).isEqualTo("cdc");
    }

    @Test
    void cdc_does_not_register_a_polling_publisher() {
        runner.withPropertyValues("opspilot.event.publisher-mode=cdc")
            .run(context -> assertThat(context).doesNotHaveBean(OutboxPublisherServiceImpl.class));
    }

    @Test
    void explicit_polling_mode_keeps_the_rollback_publisher() {
        runner.withPropertyValues("opspilot.event.publisher-mode=polling")
            .run(context -> assertThat(context).hasSingleBean(OutboxPublisherServiceImpl.class));
    }

    @Test
    void rollback_to_polling_does_not_require_a_paused_cdc_connector_to_be_healthy() {
        new ApplicationContextRunner().withUserConfiguration(DebeziumHealthIndicator.class)
            .withPropertyValues("opspilot.event.publisher-mode=polling", "opspilot.event.cdc.health-enabled=true")
            .run(context -> assertThat(context).doesNotHaveBean(DebeziumHealthIndicator.class));
    }

    @Test
    void cdc_mode_registers_its_health_indicator_when_enabled() {
        new ApplicationContextRunner().withUserConfiguration(DebeziumHealthIndicator.class)
            .withPropertyValues("opspilot.event.publisher-mode=cdc", "opspilot.event.cdc.health-enabled=true",
                "opspilot.event.cdc.connect-url=http://localhost:8083")
            .run(context -> assertThat(context).hasSingleBean(DebeziumHealthIndicator.class));
    }

    @Test
    void connector_captures_the_business_outbox_and_emits_the_existing_payload_contract() throws Exception {
        var config = new ObjectMapper().readTree(Files.readString(Path.of("deploy/cdc/connector.json")));
        assertThat(config.path("table.include.list").asText()).isEqualTo("public.outbox_event");
        assertThat(config.path("transforms.outbox.table.field.event.id").asText()).isEqualTo("event_id");
        assertThat(config.path("transforms.outbox.table.expand.json.payload").asBoolean()).isTrue();
        assertThat(config.path("transforms.outbox.route.by.field").asText()).isEqualTo("event_type");
        assertThat(config.path("transforms.key.fields").asText()).isEqualTo("service");
        assertThat(config.path("transforms.extract.field").asText()).isEqualTo("service");
        assertThat(config.path("database.password").asText()).startsWith("${file:");
        assertThat(config.has("heartbeat.action.query")).isFalse();
    }

    @Test
    void deployment_yaml_is_valid_and_uses_service_loader_with_the_correct_plugin_root() throws Exception {
        var loader = new YamlPropertySourceLoader();
        var connect = loader.load("connect", new FileSystemResource("deploy/cdc/compose.yaml")).getFirst();
        assertThat(connect.getProperty("services.kafka-connect.environment.CONNECT_PLUGIN_DISCOVERY")).isEqualTo("service_load");
        assertThat(connect.getProperty("services.kafka-connect.environment.CONNECT_PLUGIN_PATH"))
            .isEqualTo("/kafka/connect");
        assertThat(connect.getProperty("services.kafka-connect.network_mode")).isNull();
        assertThat(connect.getProperty("services.kafka-connect.depends_on")).isNull();
        var root = loader.load("root", new FileSystemResource("compose.yaml")).getFirst();
        assertThat(root.getProperty("services.opspilot.environment.SPRING_PROFILES_ACTIVE")).isEqualTo("local,cdc");
        assertThat(root.getProperty("services.postgres.command[2]")).isEqualTo("wal_level=logical");
    }
}
