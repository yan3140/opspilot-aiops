package com.opspilot.diagnosis.tool;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * Tool 注册表是 Agent 的权限边界。
 *
 * <p>编排器只能执行已注册工具；未知工具直接失败，不能静默跳过。
 * 这个约束为后续 MCP 接入留下扩展点，同时避免模型绕过业务规则调用外部系统。</p>
 */
@Component
public class DiagnosisToolRegistry {

    private final Map<String, DiagnosisTool> tools;

    public DiagnosisToolRegistry(List<DiagnosisTool> tools) {
        var indexed = new LinkedHashMap<String, DiagnosisTool>();
        tools.forEach(tool -> {
            DiagnosisTool previous = indexed.putIfAbsent(tool.name(), tool);
            if (previous != null) {
                throw new IllegalArgumentException("重复注册诊断工具: " + tool.name());
            }
        });
        this.tools = Map.copyOf(indexed);
    }

    public ToolResult execute(ToolCall call) {
        DiagnosisTool tool = tools.get(call.toolName());
        if (tool == null) {
            throw new IllegalArgumentException("未注册诊断工具: " + call.toolName());
        }
        return tool.execute(call.input());
    }

    public List<String> registeredNames() {
        return tools.keySet().stream().toList();
    }
}
