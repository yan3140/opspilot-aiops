package com.opspilot.diagnosis.tool;

import com.opspilot.diagnosis.dto.AlertProfile;
import java.util.List;
import java.util.Objects;

/** Tool 的统一输入；知识检索只额外看到已完成的前序取证结果，不接触整个 Graph 状态。 */
public record ToolInput(AlertProfile alertProfile, List<ToolResult> priorResults) {

    public ToolInput {
        Objects.requireNonNull(alertProfile, "alertProfile must not be null");
        priorResults = List.copyOf(priorResults == null ? List.of() : priorResults);
    }

    /** 保留原构造方式，指标和日志工具仍只需要告警画像。 */
    public ToolInput(AlertProfile alertProfile) {
        this(alertProfile, List.of());
    }
}
