-- 数据库持久化失败耗尽后调用：仅删除当前 token 持有的 PENDING 占位。
-- 绝不删除已被其他请求接管的 PENDING，也绝不删除已 CONFIRMED 的缓存。
local state = redis.call('HGET', KEYS[1], 'state')
local token = redis.call('HGET', KEYS[1], 'token')
if state ~= 'PENDING' or token ~= ARGV[1] then
    return 0
end

redis.call('DEL', KEYS[1])
return 1
