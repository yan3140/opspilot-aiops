package com.opspilot.alert.infra;

import com.opspilot.alert.domain.AlertOccurrenceEntity;
import org.springframework.data.jpa.repository.JpaRepository;

public interface AlertOccurrenceRepository extends JpaRepository<AlertOccurrenceEntity, Long> {
}
