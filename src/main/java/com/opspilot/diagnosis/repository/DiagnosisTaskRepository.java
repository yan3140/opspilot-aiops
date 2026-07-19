package com.opspilot.diagnosis.repository;

import com.opspilot.diagnosis.entity.DiagnosisTaskEntity;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface DiagnosisTaskRepository extends JpaRepository<DiagnosisTaskEntity, Long> {

    Optional<DiagnosisTaskEntity> findBySourceEventId(UUID sourceEventId);

    long countBySourceEventId(UUID sourceEventId);
}
