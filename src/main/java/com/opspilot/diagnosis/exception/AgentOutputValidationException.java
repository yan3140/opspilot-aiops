package com.opspilot.diagnosis.exception;

/** 模型输出虽然能解析，但违反 evidenceRefs、置信度或安全动作约束。 */
public class AgentOutputValidationException extends RuntimeException {

    public AgentOutputValidationException(String message) {
        super(message);
    }
}
