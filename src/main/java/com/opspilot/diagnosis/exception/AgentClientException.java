package com.opspilot.diagnosis.exception;

/** Agent 模型调用失败；retryable 标记由 HTTP 状态或网络错误分类决定。 */
public class AgentClientException extends RuntimeException {

    private final Integer httpStatus;
    private final boolean retryable;

    public AgentClientException(String message, Integer httpStatus, boolean retryable, Throwable cause) {
        super(message, cause);
        this.httpStatus = httpStatus;
        this.retryable = retryable;
    }

    public Integer httpStatus() {
        return httpStatus;
    }

    public boolean retryable() {
        return retryable;
    }
}
