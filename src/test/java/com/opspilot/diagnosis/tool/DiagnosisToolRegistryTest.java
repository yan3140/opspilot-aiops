package com.opspilot.diagnosis.tool;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

class DiagnosisToolRegistryTest {

    @Test
    void executes_only_registered_tools_and_rejects_unknown_names() {
        DiagnosisTool tool = new FixedTool("metric.query");
        var registry = new DiagnosisToolRegistry(List.of(tool));

        assertThat(registry.registeredNames()).containsExactly("metric.query");
        assertThat(registry.execute(new ToolCall("metric.query", null)).status()).isEqualTo(ToolResult.Status.SUCCEEDED);
        assertThatThrownBy(() -> registry.execute(new ToolCall("unknown", null)))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("未注册");
    }

    private record FixedTool(String name) implements DiagnosisTool {

        @Override
        public ToolResult execute(ToolInput input) {
            return ToolResult.success(name, List.of(), Instant.now(), Instant.now());
        }
    }
}
