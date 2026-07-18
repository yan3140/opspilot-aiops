package com.opspilot.alert.repository;

import com.opspilot.alert.entity.AlertEntity;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface AlertRepository extends JpaRepository<AlertEntity, Long> {

    Optional<AlertEntity> findByFingerprint(String fingerprint);
}
