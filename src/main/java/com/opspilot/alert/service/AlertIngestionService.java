package com.opspilot.alert.service;

import com.opspilot.alert.dto.AlertIngestionResult;
import com.opspilot.alert.dto.IncomingAlert;

public interface AlertIngestionService {

    AlertIngestionResult ingest(IncomingAlert alert);
}
