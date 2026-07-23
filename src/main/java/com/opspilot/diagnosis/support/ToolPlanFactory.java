package com.opspilot.diagnosis.support;

import com.opspilot.diagnosis.dto.AlertProfile;
import com.opspilot.diagnosis.tool.ToolCall;
import com.opspilot.diagnosis.tool.ToolInput;
import com.opspilot.diagnosis.tool.ToolPlan;
import com.opspilot.diagnosis.tool.impl.KnowledgeSearchTool;
import com.opspilot.diagnosis.tool.impl.LogEvidenceTool;
import com.opspilot.diagnosis.tool.impl.MetricEvidenceTool;
import java.util.List;
import org.springframework.stereotype.Component;

/** 固定生成 metric -> log -> knowledge 的取证顺序，模型不能改变这个顺序。 */
@Component
public class ToolPlanFactory {

    public ToolPlan create(AlertProfile alertProfile) {
        var input = new ToolInput(alertProfile);
        return new ToolPlan(List.of(
            new ToolCall(MetricEvidenceTool.NAME, input),
            new ToolCall(LogEvidenceTool.NAME, input),
            new ToolCall(KnowledgeSearchTool.NAME, input)
        ));
    }
}
