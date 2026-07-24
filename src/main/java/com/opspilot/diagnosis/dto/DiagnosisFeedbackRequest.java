package com.opspilot.diagnosis.dto;

import com.opspilot.diagnosis.entity.DiagnosisFeedbackEntity;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/** 用户对一次诊断的反馈；sessionId 用于同一浏览器会话内幂等更新，而不是重复插入。 */
public record DiagnosisFeedbackRequest(
    @NotBlank(message = "会话标识不能为空")
    @Size(max = 128, message = "会话标识不能超过 128 个字符")
    String sessionId,

    @NotNull(message = "反馈类型不能为空")
    DiagnosisFeedbackEntity.Rating rating,

    @Size(max = 500, message = "反馈备注不能超过 500 个字符")
    String comment
) {
}
