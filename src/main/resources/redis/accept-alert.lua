-- 入口原子脚本：全局限流优先；未超限时按指纹状态 Hash 判定 ACCEPTED(新建 PENDING) / PENDING / DUPLICATE(CONFIRMED)。
-- KEYS: [1]=全局限流 key, [2]=指纹状态 Hash key, [3]=统计计数 Hash key, [4]=统计最近时间 Hash key, [5]=待刷库 dirty Set key
-- ARGV: [1]=每秒限流阈值, [2]=PENDING 租约毫秒数, [3]=租约 token, [4]=当前接收时间 epochMillis
-- 返回固定 6 元字符串数组：{decision, count, ttlMillis, token, alertId, statsRecorded('1'/'0')}。
local global_count = redis.call('INCR', KEYS[1])
if global_count == 1 or redis.call('PTTL', KEYS[1]) < 0 then
    redis.call('EXPIRE', KEYS[1], 1)
end

local global_ttl_ms = redis.call('PTTL', KEYS[1])
if global_count > tonumber(ARGV[1]) then
    return {'RATE_LIMITED', tostring(global_count), tostring(global_ttl_ms), '', '', '1'}
end

local pending_ttl_ms = tonumber(ARGV[2])
local token = ARGV[3]
local state = redis.call('HGET', KEYS[2], 'state')

if not state then
    redis.call('HSET', KEYS[2], 'state', 'PENDING', 'token', token, 'count', '1')
    redis.call('PEXPIRE', KEYS[2], pending_ttl_ms)
    return {'ACCEPTED', '1', tostring(pending_ttl_ms), token, '', '1'}
end

if state == 'CONFIRMED' then
    local alert_id = redis.call('HGET', KEYS[2], 'alertId')
    if alert_id and tonumber(alert_id) then
        -- 已确认命中：不续期 5 分钟窗口，仅维护观察计数并尽力向独立待刷库 key 累加统计。
        local window_count = redis.call('HINCRBY', KEYS[2], 'count', 1)
        local remaining_ttl_ms = redis.call('PTTL', KEYS[2])
        local now_ms = tonumber(ARGV[4])
        local stats_ok = pcall(function()
            redis.call('HINCRBY', KEYS[3], alert_id, 1)
            local prev_ms = tonumber(redis.call('HGET', KEYS[4], alert_id))
            if now_ms and (not prev_ms or now_ms > prev_ms) then
                redis.call('HSET', KEYS[4], alert_id, tostring(now_ms))
            end
            redis.call('SADD', KEYS[5], alert_id)
        end)
        return {'DUPLICATE', tostring(window_count), tostring(remaining_ttl_ms), '', alert_id, stats_ok and '1' or '0'}
    end
    -- 防御损坏状态（state=CONFIRMED 但缺少或非数字 alertId）：重置为新的 PENDING 租约，由幂等查建修复缓存。
    redis.call('DEL', KEYS[2])
    redis.call('HSET', KEYS[2], 'state', 'PENDING', 'token', token, 'count', '1')
    redis.call('PEXPIRE', KEYS[2], pending_ttl_ms)
    return {'ACCEPTED', '1', tostring(pending_ttl_ms), token, '', '1'}
end

if state == 'PENDING' then
    -- 另一请求正持有写库租约：不递增接收计数、不写统计、不暴露 token、不续期，由接入层返回 503。
    local remaining_ttl_ms = redis.call('PTTL', KEYS[2])
    local current_count = redis.call('HGET', KEYS[2], 'count') or '1'
    return {'PENDING', current_count, tostring(remaining_ttl_ms), '', '', '1'}
end

-- 防御未知非法状态：安全接管为新的 PENDING 租约。
redis.call('DEL', KEYS[2])
redis.call('HSET', KEYS[2], 'state', 'PENDING', 'token', token, 'count', '1')
redis.call('PEXPIRE', KEYS[2], pending_ttl_ms)
return {'ACCEPTED', '1', tostring(pending_ttl_ms), token, '', '1'}
