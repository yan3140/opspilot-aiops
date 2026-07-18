package com.opspilot.alert.application;

import com.opspilot.alert.domain.AlertFingerprint;

public interface AlertSuppressionPort {

    AlertSuppressionResult suppress(AlertFingerprint fingerprint);
}
