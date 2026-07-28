package com.opspilot.diagnosis.service.impl;

import com.opspilot.alert.entity.AlertEntity;
import com.opspilot.alert.repository.AlertRepository;
import com.opspilot.diagnosis.dto.DiagnosisDetailResponse;
import com.opspilot.diagnosis.entity.DiagnosisEvidenceEntity;
import com.opspilot.diagnosis.entity.DiagnosisResultEntity;
import com.opspilot.diagnosis.repository.DiagnosisEvidenceRepository;
import com.opspilot.diagnosis.repository.DiagnosisResultRepository;
import com.opspilot.diagnosis.repository.DiagnosisTaskRepository;
import com.opspilot.diagnosis.service.DiagnosisQueryService;
import com.opspilot.progress.entity.ProgressEventEntity;
import com.opspilot.progress.repository.ProgressEventRepository;
import com.opspilot.shared.api.ResourceNotFoundException;
import org.springframework.stereotype.Service;

/** 诊断详情查询实现；只组装展示视图，不暴露模型 prompt、密钥或原始内部工具参数。 */
@Service
public class DiagnosisQueryServiceImpl implements DiagnosisQueryService {

    private final DiagnosisTaskRepository taskRepository;
    private final AlertRepository alertRepository;
    private final DiagnosisResultRepository resultRepository;
    private final DiagnosisEvidenceRepository evidenceRepository;
    private final ProgressEventRepository progressEventRepository;

    public DiagnosisQueryServiceImpl(
        DiagnosisTaskRepository taskRepository,
        AlertRepository alertRepository,
        DiagnosisResultRepository resultRepository,
        DiagnosisEvidenceRepository evidenceRepository,
        ProgressEventRepository progressEventRepository
    ) {
        this.taskRepository = taskRepository;
        this.alertRepository = alertRepository;
        this.resultRepository = resultRepository;
        this.evidenceRepository = evidenceRepository;
        this.progressEventRepository = progressEventRepository;
    }

    @Override
    public DiagnosisDetailResponse detail(Long diagnosisTaskId) {
        var task = taskRepository.selectById(diagnosisTaskId);
        if (task == null) {
            throw new ResourceNotFoundException("诊断任务不存在: " + diagnosisTaskId);
        }
        AlertEntity alert = alertRepository.selectById(task.alertId());
        if (alert == null) {
            throw new ResourceNotFoundException("诊断关联告警不存在: " + task.alertId());
        }
        return new DiagnosisDetailResponse(
            task.id(),
            task.status(),
            task.failureReason(),
            new DiagnosisDetailResponse.AlertView(
                alert.id(),
                alert.service(),
                alert.environment(),
                alert.ruleName(),
                alert.fingerprint(),
                alert.occurrenceCount(),
                alert.createdAt(),
                alert.lastSeenAt(),
                alert.labels()
            ),
            resultRepository.selectByDiagnosisTaskId(task.id()).map(this::resultView).orElse(null),
            evidenceRepository.selectByDiagnosisTaskId(task.id()).stream().map(this::evidenceView).toList(),
            progressEventRepository.selectByDiagnosisTaskId(task.id()).stream().map(this::progressView).toList()
        );
    }

    private DiagnosisDetailResponse.ResultView resultView(DiagnosisResultEntity result) {
        return new DiagnosisDetailResponse.ResultView(
            result.summary(),
            result.confidence(),
            result.rootCauses(),
            result.evidenceIds(),
            result.actions(),
            result.citations()
        );
    }

    private DiagnosisDetailResponse.EvidenceView evidenceView(DiagnosisEvidenceEntity evidence) {
        return new DiagnosisDetailResponse.EvidenceView(
            evidence.sequenceNumber(),
            evidence.sourceType(),
            evidence.sourceReference(),
            evidence.content(),
            evidence.createdAt()
        );
    }

    private DiagnosisDetailResponse.ProgressView progressView(ProgressEventEntity event) {
        return new DiagnosisDetailResponse.ProgressView(
            event.sequenceNumber(),
            event.eventType(),
            event.payload(),
            event.createdAt()
        );
    }
}
