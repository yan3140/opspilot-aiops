package com.opspilot.evidence.exception;

import com.opspilot.evidence.dto.EvidenceItem;

/**
 * 证据依赖调用失败。
 * 必须与正常空结果区分，后续编排器据此决定重试、降级或记录依赖故障。
 */
public class EvidenceCollectionException extends RuntimeException {

    private final EvidenceItem.SourceType sourceType;
    private final Integer httpStatus;

    public EvidenceCollectionException(
        EvidenceItem.SourceType sourceType,
        Integer httpStatus,
        String message,
        Throwable cause
    ) {
        super(message, cause);
        this.sourceType = sourceType;
        this.httpStatus = httpStatus;
    }

    public EvidenceItem.SourceType sourceType() {
        return sourceType;
    }

    public Integer httpStatus() {
        return httpStatus;
    }
}
