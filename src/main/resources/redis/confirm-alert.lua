-- 数据库事务提交后调用：仅当状态仍为 PENDING 且 token 匹配时切换为 CONFIRMED，写入 alertId 并替换为确认窗口 TTL。
-- 防止租约过期后迟到恢复的慢请求覆盖新请求建立的状态。
local state = redis.call('HGET', KEYS[1], 'state')
local token = redis.call('HGET', KEYS[1], 'token')
if state ~= 'PENDING' or token ~= ARGV[1] then
    return 0
end

redis.call('HSET', KEYS[1], 'state', 'CONFIRMED', 'alertId', ARGV[2])
redis.call('PEXPIRE', KEYS[1], tonumber(ARGV[3]))
return 1
