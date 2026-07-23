package com.opspilot.diagnosis.support;

import com.opspilot.alert.entity.AlertEntity;
import com.opspilot.diagnosis.dto.AlertProfile;
import java.time.Duration;
import java.time.Instant;
import org.springframework.stereotype.Component;

/** 把告警聚合裁剪成诊断画像，并固定最多 30 分钟的取证窗口。 */
@Component
public class AlertProfileBuilder {

    private static final Duration LOOK_BACK = Duration.ofMinutes(10);
    private static final Duration LOOK_FORWARD = Duration.ofMinutes(2);

    public AlertProfile build(AlertEntity alert) {
        Instant anchor = alert.lastSeenAt() == null ? Instant.now() : alert.lastSeenAt();
        return new AlertProfile(
            alert.id(),
            alert.service(),
            alert.environment(),
            alert.ruleName(),
            alert.labels(),
            anchor.minus(LOOK_BACK),
            anchor.plus(LOOK_FORWARD)
        );
    }
}
