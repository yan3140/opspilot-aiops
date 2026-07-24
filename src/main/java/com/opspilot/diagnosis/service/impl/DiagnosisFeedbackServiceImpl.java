package com.opspilot.diagnosis.service.impl;

import com.opspilot.diagnosis.dto.DiagnosisFeedbackRequest;
import com.opspilot.diagnosis.entity.DiagnosisFeedbackEntity;
import com.opspilot.diagnosis.repository.DiagnosisFeedbackRepository;
import com.opspilot.diagnosis.repository.DiagnosisTaskRepository;
import com.opspilot.diagnosis.service.DiagnosisFeedbackService;
import com.opspilot.shared.api.ResourceNotFoundException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 用户反馈写入实现；唯一约束由数据库兜底，应用层先查后更新提升普通路径可读性。 */
@Service
public class DiagnosisFeedbackServiceImpl implements DiagnosisFeedbackService {

    private final DiagnosisTaskRepository taskRepository;
    private final DiagnosisFeedbackRepository feedbackRepository;

    public DiagnosisFeedbackServiceImpl(
        DiagnosisTaskRepository taskRepository,
        DiagnosisFeedbackRepository feedbackRepository
    ) {
        this.taskRepository = taskRepository;
        this.feedbackRepository = feedbackRepository;
    }

    @Override
    @Transactional
    public DiagnosisFeedbackEntity save(Long diagnosisTaskId, DiagnosisFeedbackRequest request) {
        if (taskRepository.selectById(diagnosisTaskId) == null) {
            throw new ResourceNotFoundException("诊断任务不存在: " + diagnosisTaskId);
        }
        return feedbackRepository.selectByDiagnosisTaskIdAndSessionId(diagnosisTaskId, request.sessionId())
            .map(existing -> {
                existing.update(request.rating(), request.comment());
                feedbackRepository.updateById(existing);
                return existing;
            })
            .orElseGet(() -> {
                DiagnosisFeedbackEntity created = DiagnosisFeedbackEntity.create(
                    diagnosisTaskId,
                    request.sessionId(),
                    request.rating(),
                    request.comment()
                );
                feedbackRepository.insert(created);
                return created;
            });
    }
}
