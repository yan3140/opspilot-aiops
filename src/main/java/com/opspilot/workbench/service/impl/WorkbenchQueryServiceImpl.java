package com.opspilot.workbench.service.impl;

import com.opspilot.workbench.dto.DiagnosisListQuery;
import com.opspilot.workbench.dto.WorkbenchOverviewResponse;
import com.opspilot.workbench.dto.WorkbenchOverviewStats;
import com.opspilot.workbench.repository.WorkbenchQueryRepository;
import com.opspilot.workbench.service.WorkbenchQueryService;
import org.springframework.stereotype.Service;

/** 工作台查询实现；只做页面视图聚合，不参与诊断状态推进，避免展示层反向污染业务链路。 */
@Service
public class WorkbenchQueryServiceImpl implements WorkbenchQueryService {

    private final WorkbenchQueryRepository repository;

    public WorkbenchQueryServiceImpl(WorkbenchQueryRepository repository) {
        this.repository = repository;
    }

    @Override
    public WorkbenchOverviewResponse overview(DiagnosisListQuery query) {
        WorkbenchOverviewStats stats = repository.selectOverviewStats(query);
        var items = repository.selectRecentDiagnoses(query);
        return new WorkbenchOverviewResponse(
            stats == null ? 0L : safe(stats.totalToday()),
            stats == null ? 0L : safe(stats.runningCount()),
            stats == null ? 0L : safe(stats.succeededCount()),
            stats == null ? 0L : safe(stats.degradedCount()),
            stats == null ? 0L : safe(stats.failedCount()),
            items,
            items.isEmpty() ? null : items.getFirst()
        );
    }

    private long safe(Long value) {
        return value == null ? 0L : value;
    }
}
