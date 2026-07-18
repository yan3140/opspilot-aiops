package com.opspilot.event.service;

/** 发布待处理 Outbox 事件的业务能力。 */
public interface OutboxPublisherService {

    void publishPending();
}
