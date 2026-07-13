package com.opspilot.alert.infra;

import com.opspilot.alert.domain.AlertEntity;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface AlertRepository extends JpaRepository<AlertEntity, Long> {

    Optional<AlertEntity> findByFingerprint(String fingerprint);
}
