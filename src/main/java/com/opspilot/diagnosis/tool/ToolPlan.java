package com.opspilot.diagnosis.tool;

import java.util.List;

/** 程序生成的固定工具调用计划；Task 9 阶段模型没有自由选工具的权限。 */
public record ToolPlan(List<ToolCall> calls) {

    public ToolPlan {
        calls = List.copyOf(calls);
    }
}
