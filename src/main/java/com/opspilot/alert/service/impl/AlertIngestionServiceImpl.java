package com.opspilot.alert.service.impl;

import com.opspilot.alert.dto.AlertIngestionResult;
import com.opspilot.alert.dto.IncomingAlert;
import com.opspilot.alert.entity.AlertEntity;
import com.opspilot.alert.entity.AlertOccurrenceEntity;
import com.opspilot.alert.exception.AlertRateLimitedException;
import com.opspilot.alert.repository.AlertOccurrenceRepository;
import com.opspilot.alert.repository.AlertRepository;
import com.opspilot.alert.service.AlertIngestionService;
import com.opspilot.alert.service.AlertSuppressionService;
import com.opspilot.alert.support.AlertFingerprint;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AlertIngestionServiceImpl implements AlertIngestionService {

    private final AlertSuppressionService alertSuppressionService;
    private final AlertRepository alertRepository;
    private final AlertOccurrenceRepository alertOccurrenceRepository;

    public AlertIngestionServiceImpl(
        AlertSuppressionService alertSuppressionService,
        AlertRepository alertRepository,
        AlertOccurrenceRepository alertOccurrenceRepository
    ) {
        this.alertSuppressionService = alertSuppressionService;
        this.alertRepository = alertRepository;
        this.alertOccurrenceRepository = alertOccurrenceRepository;
    }

    @Override
    @Transactional
    public AlertIngestionResult ingest(IncomingAlert alert) {
        AlertFingerprint fingerprint = AlertFingerprint.from(alert);
        return switch (alertSuppressionService.suppress(fingerprint).decision()) {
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
