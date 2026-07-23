package com.opspilot.diagnosis.exception;

/** 模型输出不是可解析 JSON，或 JSON 形态与当前阶段契约不匹配。 */
public class AgentOutputException extends RuntimeException {

    public AgentOutputException(String message, Throwable cause) {
        super(message, cause);
    }

    public AgentOutputException(String message) {
        super(message);
    }
}
