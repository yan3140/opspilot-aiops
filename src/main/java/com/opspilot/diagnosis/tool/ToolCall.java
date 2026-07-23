package com.opspilot.diagnosis.tool;

/** 固定取证计划中的一步调用；toolName 必须来自注册表。 */
public record ToolCall(String toolName, ToolInput input) {
}
