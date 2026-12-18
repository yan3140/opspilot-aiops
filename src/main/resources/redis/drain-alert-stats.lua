-- 原子弹出并取走最多 ARGV[1] 个待刷库 alertId 的累计增量与最近时间。
-- 彻底消除 HGETALL -> DB -> DEL 之间的读删间隙，同时保证多实例后台刷库不会重复领取同一批增量。
-- KEYS: [1]=统计计数 Hash key, [2]=统计最近时间 Hash key, [3]=待刷库 dirty Set key
-- ARGV: [1]=batchSize
-- 返回扁平字符串数组：{alertId1, delta1, lastSeenMillis1, alertId2, delta2, lastSeenMillis2, ...}
local batch_size = tonumber(ARGV[1])
if not batch_size or batch_size <= 0 then
    return {}
end

local alert_ids = redis.call('SPOP', KEYS[3], batch_size)
if not alert_ids or #alert_ids == 0 then
    return {}
end

local drained = {}
for _, alert_id in ipairs(alert_ids) do
    local delta = redis.call('HGET', KEYS[1], alert_id)
    local last_seen = redis.call('HGET', KEYS[2], alert_id)
    redis.call('HDEL', KEYS[1], alert_id)
    redis.call('HDEL', KEYS[2], alert_id)
    local numeric_delta = tonumber(delta)
    if numeric_delta and numeric_delta > 0 then
        table.insert(drained, tostring(alert_id))
        table.insert(drained, tostring(numeric_delta))
        table.insert(drained, tostring(last_seen or '0'))
    end
end

return drained
