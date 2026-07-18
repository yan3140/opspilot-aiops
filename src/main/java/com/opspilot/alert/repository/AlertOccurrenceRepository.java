package com.opspilot.alert.repository;

import com.opspilot.alert.entity.AlertOccurrenceEntity;
import org.springframework.data.jpa.repository.JpaRepository;

public interface AlertOccurrenceRepository extends JpaRepository<AlertOccurrenceEntity, Long> {
}
