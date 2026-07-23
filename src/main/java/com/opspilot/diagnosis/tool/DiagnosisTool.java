package com.opspilot.diagnosis.tool;

/** 诊断取证工具的内部 SPI，未来 MCP 也只能作为这个接口的适配器接入。 */
public interface DiagnosisTool {

    String name();

    ToolResult execute(ToolInput input);
}
