package com.opspilot.progress.service.impl;

import com.opspilot.progress.entity.ProgressEventEntity;
import com.opspilot.progress.repository.ProgressEventRepository;
import com.opspilot.progress.service.ProgressEventService;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * MVC 下的 SSE 进度实现。
 *
 * <p>不可破坏的顺序是“先写 progress_event，再发送给在线 emitter”。这样浏览器断线、刷新或后端重启后，
 * 都能根据 Last-Event-ID 从 PostgreSQL 补发遗漏事件，而不是依赖易丢失的内存状态。</p>
 */
@Service
public class ProgressEventServiceImpl implements ProgressEventService {

    private static final long EMITTER_TIMEOUT_MILLIS = TimeUnit.MINUTES.toMillis(30);
    private static final Set<String> TERMINAL_EVENTS = Set.of("SUCCEEDED", "DEGRADED", "FAILED");

    private final ProgressEventRepository repository;
    private final Map<Long, CopyOnWriteArrayList<SseEmitter>> emitters = new ConcurrentHashMap<>();
    private final ScheduledExecutorService heartbeatExecutor;

    @Autowired
    public ProgressEventServiceImpl(ProgressEventRepository repository) {
        this(repository, true);
    }

    public ProgressEventServiceImpl(ProgressEventRepository repository, boolean heartbeatEnabled) {
        this.repository = repository;
        this.heartbeatExecutor = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "opspilot-sse-heartbeat");
            thread.setDaemon(true);
            return thread;
        });
        if (heartbeatEnabled) {
            heartbeatExecutor.scheduleAtFixedRate(this::sendHeartbeat, 15, 15, TimeUnit.SECONDS);
        }
    }

    @Override
    public SseEmitter subscribe(Long diagnosisTaskId, Long lastEventId) {
        SseEmitter emitter = new SseEmitter(EMITTER_TIMEOUT_MILLIS);
        List<ProgressEventEntity> missedEvents = listAfter(diagnosisTaskId, lastEventId);
        boolean terminalReplayed = false;
        for (ProgressEventEntity event : missedEvents) {
            sendEvent(emitter, event);
            terminalReplayed = terminalReplayed || isTerminal(event);
        }
        if (terminalReplayed) {
            emitter.complete();
            return emitter;
        }
        register(diagnosisTaskId, emitter);
        return emitter;
    }

    @Override
    @Transactional
    public ProgressEventEntity append(Long diagnosisTaskId, String eventType, Map<String, ?> payload) {
        long nextSequence = repository.selectLatestByDiagnosisTaskId(diagnosisTaskId)
            .map(ProgressEventEntity::sequenceNumber)
            .orElse(0L) + 1L;
        ProgressEventEntity event = ProgressEventEntity.of(diagnosisTaskId, nextSequence, eventType, payload);
        repository.insert(event);
        for (SseEmitter emitter : emitters.getOrDefault(diagnosisTaskId, new CopyOnWriteArrayList<>())) {
            sendEvent(emitter, event);
            if (isTerminal(event)) {
                emitter.complete();
            }
        }
        if (isTerminal(event)) {
            emitters.remove(diagnosisTaskId);
        }
        return event;
    }

    @Override
    public List<ProgressEventEntity> listAfter(Long diagnosisTaskId, Long lastEventId) {
        return repository.selectByDiagnosisTaskIdAfter(diagnosisTaskId, lastEventId == null ? 0L : lastEventId);
    }

    @PreDestroy
    void stopHeartbeat() {
        heartbeatExecutor.shutdownNow();
    }

    private void register(Long diagnosisTaskId, SseEmitter emitter) {
        emitters.computeIfAbsent(diagnosisTaskId, ignored -> new CopyOnWriteArrayList<>()).add(emitter);
        Runnable cleanup = () -> emitters.computeIfPresent(diagnosisTaskId, (ignored, list) -> {
            list.remove(emitter);
            return list.isEmpty() ? null : list;
        });
        emitter.onCompletion(cleanup);
        emitter.onTimeout(() -> {
            cleanup.run();
            emitter.complete();
        });
        emitter.onError(ignored -> cleanup.run());
    }

    private void sendEvent(SseEmitter emitter, ProgressEventEntity event) {
        try {
            emitter.send(SseEmitter.event()
                .id(String.valueOf(event.sequenceNumber()))
                .name("diagnosis-progress")
                .data(Map.of(
                    "sequenceNumber", event.sequenceNumber(),
                    "eventType", event.eventType(),
                    "payload", event.payload(),
                    "createdAt", event.createdAt()
                )));
        } catch (IOException | IllegalStateException exception) {
            emitter.completeWithError(exception);
        }
    }

    private void sendHeartbeat() {
        for (CopyOnWriteArrayList<SseEmitter> list : emitters.values()) {
            for (SseEmitter emitter : list) {
                try {
                    emitter.send(SseEmitter.event()
                        .comment("heartbeat")
                        .data(Map.of("type", "heartbeat", "at", Instant.now().toString())));
                } catch (IOException | IllegalStateException exception) {
                    emitter.completeWithError(exception);
                }
            }
        }
    }

    private boolean isTerminal(ProgressEventEntity event) {
        return TERMINAL_EVENTS.contains(event.eventType());
    }
}
