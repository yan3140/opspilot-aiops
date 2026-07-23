package com.opspilot.diagnosis.tool;

import com.opspilot.diagnosis.dto.AlertProfile;

/** Tool 的统一输入，目前只暴露告警画像，避免工具层拿到不必要的上下文。 */
public record ToolInput(AlertProfile alertProfile) {
}
