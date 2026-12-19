-- @title Cart · add items locally
-- KEYS[1] = cart:{customer}
-- ARGV[1] = item         Product code
-- ARGV[2] = quantity     Units to add
-- ARGV[3] = ttl          Lifetime in seconds
local cart = KEYS[1]
local item = ARGV[1]
local amount = tonumber(ARGV[2])
local before = tonumber(redis.call('HGET', cart, item)) or 0
local after = redis.call('HINCRBY', cart, item, amount)
redis.call('EXPIRE', cart, ARGV[3])
return {before, after}
