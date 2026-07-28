package com.opspilot.workbench.service;

import com.opspilot.workbench.dto.DiagnosisListQuery;
import com.opspilot.workbench.dto.WorkbenchOverviewResponse;

public interface WorkbenchQueryService {

    WorkbenchOverviewResponse overview(DiagnosisListQuery query);
}
