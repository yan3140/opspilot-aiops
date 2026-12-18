-- 独立记录一次已确认/缓存重建命中既有告警的重复增量与单调最近时间，供后台任务异步刷库。
-- KEYS: [1]=统计计数 Hash key, [2]=统计最近时间 Hash key, [3]=待刷库 dirty Set key
-- ARGV: [1]=alertId, [2]=nowEpochMillis
local alert_id = ARGV[1]
local now_ms = tonumber(ARGV[2])

local new_delta = redis.call('HINCRBY', KEYS[1], alert_id, 1)
local prev_ms = tonumber(redis.call('HGET', KEYS[2], alert_id))
if now_ms and (not prev_ms or now_ms > prev_ms) then
    redis.call('HSET', KEYS[2], alert_id, tostring(now_ms))
end
redis.call('SADD', KEYS[3], alert_id)

return new_delta
