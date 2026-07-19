package com.opspilot.progress.repository;

import com.opspilot.progress.entity.ProgressEventEntity;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ProgressEventRepository extends JpaRepository<ProgressEventEntity, Long> {

    long countByDiagnosisTaskId(Long diagnosisTaskId);
}
