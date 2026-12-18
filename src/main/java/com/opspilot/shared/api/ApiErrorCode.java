package com.opspilot.shared.api;

import org.springframework.http.HttpStatus;

public enum ApiErrorCode {
    INVALID_REQUEST("INVALID_REQUEST", "请求参数不合法", HttpStatus.BAD_REQUEST),
    NOT_FOUND("NOT_FOUND", "请求的资源不存在", HttpStatus.NOT_FOUND),
    KNOWLEDGE_DOCUMENT_INVALID("KNOWLEDGE_DOCUMENT_INVALID", "知识文档不合法", HttpStatus.BAD_REQUEST),
    ALERT_RATE_LIMITED("ALERT_RATE_LIMITED", "告警接入速率超过限制", HttpStatus.TOO_MANY_REQUESTS),
    ALERT_INGESTION_PENDING("ALERT_INGESTION_PENDING", "告警正在处理中，请稍后重试", HttpStatus.SERVICE_UNAVAILABLE),
    INTERNAL_ERROR("INTERNAL_ERROR", "系统内部错误", HttpStatus.INTERNAL_SERVER_ERROR);

    private final String code;
    private final String message;
    private final HttpStatus status;

    ApiErrorCode(String code, String message, HttpStatus status) {
        this.code = code;
        this.message = message;
        this.status = status;
    }

    public String code() {
        return code;
    }

    public String message() {
        return message;
    }

    public HttpStatus status() {
        return status;
    }
}
