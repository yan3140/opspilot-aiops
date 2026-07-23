package com.opspilot.diagnosis.support;

/** 证据充分度会决定是否进入模型：不足时直接本地降级，避免让模型硬猜。 */
public enum EvidenceQuality {
    SUFFICIENT,
    PARTIAL,
    INSUFFICIENT
}
