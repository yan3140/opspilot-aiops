package com.opspilot.alert.entity;

import com.opspilot.alert.dto.IncomingAlert;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.Map;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "alert_occurrence")
public class AlertOccurrenceEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "alert_id", nullable = false)
    private AlertEntity alert;

    @Column(name = "observed_at", nullable = false)
    private Instant observedAt;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false, columnDefinition = "jsonb")
    private Map<String, String> payload;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected AlertOccurrenceEntity() {
    }

    public AlertOccurrenceEntity(AlertEntity alert, IncomingAlert incomingAlert) {
        this.alert = alert;
        this.observedAt = Instant.now();
        this.payload = Map.copyOf(incomingAlert.labels());
        this.createdAt = observedAt;
    }
}
