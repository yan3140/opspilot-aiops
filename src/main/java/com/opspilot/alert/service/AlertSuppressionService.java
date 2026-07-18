package com.opspilot.alert.service;

import com.opspilot.alert.dto.AlertSuppressionResult;
import com.opspilot.alert.support.AlertFingerprint;

public interface AlertSuppressionService {

    AlertSuppressionResult suppress(AlertFingerprint fingerprint);
}
