package com.opspilot.alert.exception;

/** 同一稳定指纹的首条告警尚在落库租约期（Redis 为 PENDING），返回可重试的 503 防止并发穿透数据库。 */
public class AlertIngestionPendingException extends RuntimeException {

    public AlertIngestionPendingException() {
        super("Alert ingestion for this fingerprint is currently pending");
    }
}
