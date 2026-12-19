-- Local Redis subset. No server handle, transport, or command fallback.
local function number(v)
    local n = tonumber(v)
    assert(n and tostring(v):match('^%-?%d+$') and math.abs(n) <= 9007199254740991, 'invalid or unsafe integer')
    return n
end

local function glob(s)
    assert(not s:find('[%[%]\\]'), 'HSCAN supports only * and ? wildcards')
    return '^' .. s:gsub('([%.%+%-%^%$%(%)%%])','%%%1'):gsub('%*','.*'):gsub('%?','.') .. '$'
end

return function(db, now)
    local mutations, logs = {}, {}
    local api = {LOG_DEBUG=0, LOG_VERBOSE=1, LOG_NOTICE=2, LOG_WARNING=3}
    function api.log(_, ...)
        local values = {}
        for i=1,select('#',...) do values[i] = tostring(select(i,...)) end
        if #logs < 100 then logs[#logs+1] = table.concat(values, ' '):sub(1,1000) end
    end
    local function entry(k) return assert(db[k], 'undeclared key: '..tostring(k)) end
    local function clear(e) e.ttl, e.fields, e.value = -2, {}, nil end
    local function touch(e) if e.ttl == -2 then e.ttl = -1 end end
    function api.call(command, key, ...)
        local cmd, e = command:upper(), entry(key)
        local args = {...}
        for i=1,select('#',...) do
            local v = args[i]
            assert(type(v)=='number' or type(v)=='string', 'expected a Redis string or number')
            args[i] = type(v)=='number' and ('%.17g'):format(v) or v
        end
        local function changed(n)
            mutations[cmd] = (mutations[cmd] or 0)+1
            return n
        end
        local field, fields = args[1], e.fields
        if cmd=='DEL' or cmd=='EXISTS' then
            local n=0
            for _,k in ipairs({key,unpack(args)}) do
                local item=entry(k)
                if item.ttl~=-2 then n=n+1 end
                if cmd=='DEL' then clear(item) end
            end
            if cmd=='DEL' then return changed(n) end
            return n
        elseif cmd=='TYPE' then
            return {ok=e.ttl==-2 and 'none' or e.value and 'string' or 'hash'}
        elseif cmd=='TTL' or cmd=='PTTL' then
            return (e.ttl<0 or cmd=='PTTL') and e.ttl or math.floor((e.ttl+500)/1000)
        elseif cmd=='PERSIST' then
            if e.ttl<0 then return 0 end
            e.ttl=-1
            return changed(1)
        elseif cmd=='EXPIRE' or cmd=='PEXPIRE' or cmd=='EXPIREAT' or cmd=='PEXPIREAT' then
            assert(#args==1, 'expiry options unsupported')
            if e.ttl==-2 then return 0 end
            e.ttl=number(field) * (cmd:sub(1,1)=='P' and 1 or 1000)
            if cmd:sub(-2)=='AT' then e.ttl=e.ttl-now end
            if e.ttl<=0 then clear(e) end
            return changed(1)
        elseif cmd=='SET' or cmd=='SETNX' then
            assert(field, 'missing SET value')
            local ttl, i = -1, 2
            if cmd=='SETNX' and e.ttl~=-2 then return 0 end
            while i<=#args do
                local flag=args[i]:upper()
                if flag=='NX' or flag=='XX' then
                    if (flag=='NX')==(e.ttl~=-2) then return false end
                elseif flag=='EX' or flag=='PX' then
                    i=i+1
                    ttl=number(args[i])*(flag=='EX' and 1000 or 1)
                    assert(ttl>0,'invalid expiry')
                else error('unsupported SET option '..flag) end
                i=i+1
            end
            e.value,e.fields,e.ttl=field,{},ttl
            return changed(cmd=='SETNX' and 1 or {ok='OK'})
        elseif cmd=='GET' then
            assert(e.ttl==-2 or e.value,'WRONGTYPE')
            return e.value or false
        elseif cmd=='INCR' or cmd=='DECR' or cmd=='INCRBY' or cmd=='DECRBY' or cmd=='HINCRBY' then
            local hash=cmd=='HINCRBY'
            assert(e.ttl==-2 or hash==(e.value==nil),'WRONGTYPE')
            local current=hash and fields[field] or e.value
            local delta=cmd:sub(-2)=='BY' and number(args[hash and 2 or 1]) or 1
            local sum=number(current or '0')+(cmd:sub(1,1)=='D' and -delta or delta)
            assert(math.abs(sum)<=9007199254740991,'unsafe integer')
            if hash then fields[field]=('%.0f'):format(sum) else e.value=('%.0f'):format(sum) end
            touch(e)
            return changed(sum)
        end
        assert(not e.value,'WRONGTYPE')
        if cmd=='HGET' then return fields[field] or false end
        if cmd=='HMGET' then
            for i,k in ipairs(args) do args[i]=fields[k] or false end
            return args
        elseif cmd=='HEXISTS' then return fields[field] and 1 or 0
        elseif cmd=='HSET' or cmd=='HMSET' or cmd=='HSETNX' then
            assert(#args>=2 and #args%2==0,'expected field/value pairs')
            if cmd=='HSETNX' and fields[field] then return 0 end
            local n=0
            for i=1,#args,2 do
                if not fields[args[i]] then n=n+1 end
                fields[args[i]]=args[i+1]
            end
            touch(e)
            return changed(cmd=='HMSET' and {ok='OK'} or n)
        elseif cmd=='HDEL' then
            local n=0
            for _,k in ipairs(args) do if fields[k] then fields[k],n=nil,n+1 end end
            if not next(fields) then clear(e) end
            return changed(n)
        elseif cmd=='HGETALL' or cmd=='HLEN' or cmd=='HKEYS' or cmd=='HVALS' or cmd=='HSCAN' then
            local pattern, out = '.*', {}
            if cmd=='HSCAN' then
                assert(field=='0','local HSCAN uses one page')
                for i=2,#args,2 do
                    local opt=args[i]:upper()
                    if opt=='MATCH' then pattern=glob(args[i+1]) else assert(opt=='COUNT','unsupported HSCAN option') end
                end
            end
            for k,v in pairs(fields) do
                if k:match(pattern) then
                    out[#out+1]=cmd=='HVALS' and v or k
                    if cmd=='HGETALL' or cmd=='HSCAN' then out[#out+1]=v end
                end
            end
            if cmd=='HSCAN' then return {'0',out} end
            if cmd=='HLEN' then return #out end
            return out
        end
        error('unsupported local command: '..cmd)
    end
    function api.pcall(...)
        local ok,result=pcall(api.call,...)
        if ok then return result end
        return {err=tostring(result)}
    end
    return api,mutations,logs
end
