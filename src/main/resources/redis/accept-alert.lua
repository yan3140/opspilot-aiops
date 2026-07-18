local global_count = redis.call('INCR', KEYS[1])
if global_count == 1 then
    redis.call('EXPIRE', KEYS[1], 1)
end

local global_ttl = redis.call('TTL', KEYS[1])
if global_count > tonumber(ARGV[1]) then
    return {'RATE_LIMITED', global_count, global_ttl}
end

local fingerprint_count = redis.call('INCR', KEYS[2])
if fingerprint_count == 1 then
    redis.call('EXPIRE', KEYS[2], tonumber(ARGV[2]))
    return {'ACCEPTED', fingerprint_count, tonumber(ARGV[2])}
end

return {'DUPLICATE', fingerprint_count, redis.call('TTL', KEYS[2])}
