package com.opspilot.workbench.dto;

/** Mapper XML 返回的首页统计行；与列表分开查询，避免把统计逻辑塞进模板。 */
public record WorkbenchOverviewStats(
    Long totalToday,
    Long runningCount,
    Long succeededCount,
    Long degradedCount,
    Long failedCount
) {
}
