-- Only a random one-time loopback ticket is read from the working directory.
local socket = require('socket')
local json = require('cjson')
local base = arg[0]:gsub('\\','/'):match('^(.*)/')
local adapter = dofile(base..'/redis_local.lua')
local ticket = assert(io.open('ticket','r'))
local port, secret = ticket:read('*l','*l')
ticket:close()
local link = assert(socket.connect('127.0.0.1',tonumber(port)))
link:settimeout(30)
assert(link:send(secret..'\n'))
local message = assert(link:receive('*l'))
local request = json.decode(message)
message = nil
local db, input = request.db, request.input
local redis, writes, logs = adapter(db,os.time()*1000)
if request.live then
    -- 真实读写通过 Java 连接执行，Lua 进程只持有本机通道。
    function redis.call(command, ...)
        local args = {tostring(command)}
        for i=1,select('#',...) do
            local value = select(i,...)
            assert(type(value)=='string' or type(value)=='number','Redis 参数必须为字符串或数值')
            args[#args+1] = type(value)=='number' and ('%.17g'):format(value) or value
        end
        assert(link:send(json.encode({redis=args})..'\n'))
        local response = assert(link:receive('*l'))
        local answer = json.decode(response)
        if answer.error then error(answer.error,2) end
        local cmd = args[1]:upper()
        writes[cmd] = (writes[cmd] or 0) + 1
        return answer.result
    end
    function redis.pcall(...)
        local ok, value = pcall(redis.call,...)
        if ok then return value end
        return {err=tostring(value)}
    end
end
local env = {
    KEYS=input.keys, ARGV=input.argv, redis=redis, cjson=json,
    math=math, table=table, string=string, tostring=tostring, tonumber=tonumber,
    type=type, pairs=pairs, ipairs=ipairs, select=select, next=next, unpack=unpack,
    assert=assert, error=error, pcall=pcall, xpcall=xpcall, setmetatable=setmetatable,
    print=function(...) redis.log(0,...) end
}
local modules={}
local function run(path)
    local unit=assert(request.sources[path],'missing source '..path)
    assert(unit.text:byte(1)~=27,'binary Lua chunks are disabled')
    local chunk=assert(loadstring(unit.text,'@'..unit.path))
    return setfenv(chunk,env)()
end
function env.require(name)
    local path=assert(request.modules[name],'module not in static imports: '..name)
    if modules[name]==nil then
        modules[name]=true
        modules[name]=run(path) or true
    end
    return modules[name]
end
local dbgHandle = nil
local dbgTicket = io.open('debug-ticket', 'r')
if dbgTicket then
    local dbgPort, dbgSecret = dbgTicket:read('*l', '*l')
    dbgTicket:close()
    if dbgPort and dbgSecret then
        local debugger = dofile(base .. '/debugger.lua')
        dbgHandle = debugger.attach(
            tonumber(dbgPort),
            dbgSecret,
            request.breakpoints,
            { base .. '/launch.lua', base .. '/redis_local.lua', base .. '/debugger.lua' },
            request.sources,
            env
        )
        -- 实时将 print / redis.log 输出同步到 IDEA Debug Console
        local origLog = redis.log
        function redis.log(level, ...)
            origLog(level, ...)
            local parts = {}
            for i = 1, select('#', ...) do parts[i] = tostring(select(i, ...)) end
            dbgHandle.output('stdout', table.concat(parts, ' '))
        end
    end
end
local function on_error(err)
    local tb = debug.traceback(err, 2)
    if dbgHandle then dbgHandle.onError(err, tb) end
    return tb
end
local ok,result=xpcall(function() return run(input.script) end, on_error)
if dbgHandle then dbgHandle.close() end
local encoded,payload=pcall(json.encode,{success=ok,result=result,writes=writes,logs=logs,db=db})
if not encoded then payload=json.encode({success=false,result=tostring(payload)}) end
assert(link:send(payload..'\n'))
link:close()
