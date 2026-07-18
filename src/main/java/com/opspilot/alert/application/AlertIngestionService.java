package com.opspilot.alert.application;

import com.opspilot.alert.domain.IncomingAlert;
import com.opspilot.alert.domain.AlertEntity;
import com.opspilot.alert.domain.AlertFingerprint;
import com.opspilot.alert.domain.AlertOccurrenceEntity;
import com.opspilot.alert.infra.AlertOccurrenceRepository;
import com.opspilot.alert.infra.AlertRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AlertIngestionService {

    private final AlertSuppressionPort alertSuppressionPort;
    private final AlertRepository alertRepository;
    private final AlertOccurrenceRepository alertOccurrenceRepository;

    public AlertIngestionService(
        AlertSuppressionPort alertSuppressionPort,
        AlertRepository alertRepository,
        AlertOccurrenceRepository alertOccurrenceRepository
    ) {
        this.alertSuppressionPort = alertSuppressionPort;
        this.alertRepository = alertRepository;
        this.alertOccurrenceRepository = alertOccurrenceRepository;
    }

    @Transactional
    public AlertIngestionResult ingest(IncomingAlert alert) {
        AlertFingerprint fingerprint = AlertFingerprint.from(alert);
        return switch (alertSuppressionPort.suppress(fingerprint).decision()) {
            case ACCEPTED -> saveAcceptedAlert(fingerprint, alert);
            case DUPLICATE -> recordDuplicate(fingerprint, alert);
            case RATE_LIMITED -> throw new AlertRateLimitedException();
        };
    }

    private AlertIngestionResult saveAcceptedAlert(AlertFingerprint fingerprint, IncomingAlert alert) {
        AlertEntity savedAlert = alertRepository.save(new AlertEntity(fingerprint, alert));
        return AlertIngestionResult.accepted(savedAlert.id());
    }

    private AlertIngestionResult recordDuplicate(AlertFingerprint fingerprint, IncomingAlert alert) {
        AlertEntity existingAlert = alertRepository.findByFingerprint(fingerprint.value())
            .orElseThrow(() -> new IllegalStateException("Redis accepted a duplicate without a persisted alert"));
        existingAlert.recordDuplicate();
        alertOccurrenceRepository.save(new AlertOccurrenceEntity(existingAlert, alert));
        return AlertIngestionResult.accepted(existingAlert.id());
    }
}
