package com.opspilot.diagnosis.support;

import com.opspilot.diagnosis.dto.DiagnosisStatus;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;

/** 集中约束诊断状态迁移，避免消费者重试或并发更新造成状态跳跃。 */
@Component
public class DiagnosisStateMachine {

    private static final Map<DiagnosisStatus, Set<DiagnosisStatus>> ALLOWED_TRANSITIONS = Map.of(
        DiagnosisStatus.PENDING, Set.of(
            DiagnosisStatus.COLLECTING_EVIDENCE, DiagnosisStatus.DEGRADED, DiagnosisStatus.FAILED
        ),
        DiagnosisStatus.COLLECTING_EVIDENCE, Set.of(
            DiagnosisStatus.RETRIEVING_KNOWLEDGE, DiagnosisStatus.DEGRADED, DiagnosisStatus.FAILED
        ),
        DiagnosisStatus.RETRIEVING_KNOWLEDGE, Set.of(
            DiagnosisStatus.REASONING, DiagnosisStatus.DEGRADED, DiagnosisStatus.FAILED
        ),
        DiagnosisStatus.REASONING, Set.of(
            DiagnosisStatus.SUCCEEDED, DiagnosisStatus.DEGRADED, DiagnosisStatus.FAILED
        ),
        DiagnosisStatus.SUCCEEDED, Set.of(),
        DiagnosisStatus.DEGRADED, Set.of(),
        DiagnosisStatus.FAILED, Set.of()
    );

    public DiagnosisStatus transition(DiagnosisStatus current, DiagnosisStatus target) {
        if (!ALLOWED_TRANSITIONS.getOrDefault(current, Set.of()).contains(target)) {
            throw new IllegalStateException("非法诊断状态迁移: " + current + " -> " + target);
        }
        return target;
    }
}
