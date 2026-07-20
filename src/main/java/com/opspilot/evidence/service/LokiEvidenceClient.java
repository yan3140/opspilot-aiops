package com.opspilot.evidence.service;

import com.opspilot.evidence.dto.EvidenceItem;
import com.opspilot.evidence.dto.EvidenceQuery;
import java.util.List;

/** 通过固定 LogQL 模板采集日志证据。 */
public interface LokiEvidenceClient {

    List<EvidenceItem> collect(EvidenceQuery query);
}
