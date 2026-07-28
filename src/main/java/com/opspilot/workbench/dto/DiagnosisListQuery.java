package com.opspilot.workbench.dto;

import com.opspilot.diagnosis.dto.DiagnosisStatus;

/** 首页诊断队列查询条件；Controller 只负责组装条件，具体多表查询由 Mapper XML 执行。 */
public record DiagnosisListQuery(
    String service,
    String environment,
    DiagnosisStatus status,
    String keyword,
    int limit,
    int offset
) {

    private static final int DEFAULT_LIMIT = 24;
    private static final int MAX_LIMIT = 100;

    public DiagnosisListQuery {
        service = blankToNull(service);
        environment = blankToNull(environment);
        keyword = blankToNull(keyword);
        limit = Math.min(Math.max(limit <= 0 ? DEFAULT_LIMIT : limit, 1), MAX_LIMIT);
        offset = Math.max(offset, 0);
    }

    public static DiagnosisListQuery of(
        String service,
        String environment,
        DiagnosisStatus status,
        String keyword,
        Integer limit,
        Integer offset
    ) {
        return new DiagnosisListQuery(
            service,
            environment,
            status,
            keyword,
            limit == null ? DEFAULT_LIMIT : limit,
            offset == null ? 0 : offset
        );
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
