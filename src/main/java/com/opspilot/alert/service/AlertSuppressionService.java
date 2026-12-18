package com.opspilot.alert.service;

import com.opspilot.alert.dto.AlertSuppressionResult;
import com.opspilot.alert.support.AlertFingerprint;

/** Redis 告警限流、写库租约与确认缓存接口。 */
public interface AlertSuppressionService {

    /** 原子执行全局限流与指纹状态判断；缺 key 时建立 PENDING 短租约并返回 leaseToken。 */
    AlertSuppressionResult suppress(AlertFingerprint fingerprint);

    /**
     * 在 PostgreSQL 事务提交后回填 CONFIRMED 与真实 alertId。
     * 仅当状态仍为 PENDING 且 leaseToken 匹配时生效，并将短租约替换为确认缓存窗口。
     */
    boolean confirm(AlertFingerprint fingerprint, String leaseToken, Long alertId);

    /**
     * 在数据库尝试耗尽后尽力清理当前请求持有的 PENDING 占位。
     * 仅当状态为 PENDING 且 leaseToken 匹配时删除，绝不误删他人租约或已 CONFIRMED 的缓存。
     */
    boolean rollback(AlertFingerprint fingerprint, String leaseToken);
}
