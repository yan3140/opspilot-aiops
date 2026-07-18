package com.opspilot.alert.entity;

import com.opspilot.alert.dto.IncomingAlert;
import com.opspilot.alert.support.AlertFingerprint;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.Map;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "alert")
public class AlertEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, unique = true, length = 64)
    private String fingerprint;

    @Column(nullable = false, length = 128)
    private String service;

    @Column(nullable = false, length = 64)
    private String environment;

    @Column(name = "rule_name", nullable = false, length = 256)
    private String ruleName;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false, columnDefinition = "jsonb")
    private Map<String, String> labels;

    @Column(name = "occurrence_count", nullable = false)
    private long occurrenceCount;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "last_seen_at", nullable = false)
    private Instant lastSeenAt;

    protected AlertEntity() {
    }

    public AlertEntity(AlertFingerprint fingerprint, IncomingAlert alert) {
        this.fingerprint = fingerprint.value();
        this.service = alert.service();
        this.environment = alert.environment();
        this.ruleName = alert.rule();
        this.labels = Map.copyOf(alert.labels());
        this.createdAt = Instant.now();
        this.lastSeenAt = createdAt;
        this.occurrenceCount = 1;
    }

    public Long id() {
        return id;
    }

    public String fingerprint() {
        return fingerprint;
    }

    public void recordDuplicate() {
        occurrenceCount++;
        lastSeenAt = Instant.now();
    }
}
