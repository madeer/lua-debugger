-- @title Counter · one String key
-- KEYS[1] = visits:{page}
-- ARGV[1] = step  Increment
local count = redis.call('INCRBY', KEYS[1], ARGV[1])
return count
