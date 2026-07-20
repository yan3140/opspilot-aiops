package com.opspilot.evidence.service;

import com.opspilot.evidence.dto.EvidenceItem;
import com.opspilot.evidence.dto.EvidenceQuery;
import java.util.List;

/** 通过固定 PromQL 模板采集指标证据。 */
public interface PrometheusEvidenceClient {

    List<EvidenceItem> collect(EvidenceQuery query);
}
