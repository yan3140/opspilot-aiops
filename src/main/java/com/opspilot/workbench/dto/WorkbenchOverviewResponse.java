package com.opspilot.workbench.dto;

import java.util.List;

/** 工作台首页聚合视图；统计与队列一起返回，保证首页首屏一次渲染完成。 */
public record WorkbenchOverviewResponse(
    Long totalToday,
    Long runningCount,
    Long succeededCount,
    Long degradedCount,
    Long failedCount,
    List<DiagnosisListItemResponse> items,
    DiagnosisListItemResponse selected
) {

    public WorkbenchOverviewResponse {
        items = List.copyOf(items == null ? List.of() : items);
        selected = selected == null && !items.isEmpty() ? items.getFirst() : selected;
    }
}
