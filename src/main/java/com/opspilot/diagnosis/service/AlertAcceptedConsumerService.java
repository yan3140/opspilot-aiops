package com.opspilot.diagnosis.service;

import com.opspilot.event.dto.AlertAcceptedEvent;

/** 将首次告警事件幂等转换为待处理诊断任务。 */
public interface AlertAcceptedConsumerService {

    void consume(AlertAcceptedEvent event);
}
