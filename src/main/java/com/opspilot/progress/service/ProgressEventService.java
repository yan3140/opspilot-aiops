package com.opspilot.progress.service;

import com.opspilot.progress.entity.ProgressEventEntity;
import java.util.List;
import java.util.Map;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/** 诊断进度事件服务：统一负责“先持久化、再推送”，保证 SSE 断线后可从 PostgreSQL 恢复。 */
public interface ProgressEventService {

    SseEmitter subscribe(Long diagnosisTaskId, Long lastEventId);

    ProgressEventEntity append(Long diagnosisTaskId, String eventType, Map<String, ?> payload);

    List<ProgressEventEntity> listAfter(Long diagnosisTaskId, Long lastEventId);
}
