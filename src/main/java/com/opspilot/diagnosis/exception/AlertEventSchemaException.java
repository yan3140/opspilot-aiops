package com.opspilot.diagnosis.exception;

/** Kafka 告警事件无法按稳定契约解析时抛出；该错误重试不会恢复，应直接进入 DLT。 */
public class AlertEventSchemaException extends RuntimeException {

    public AlertEventSchemaException(String message) {
        super(message);
    }

    public AlertEventSchemaException(String message, Throwable cause) {
        super(message, cause);
    }
}
