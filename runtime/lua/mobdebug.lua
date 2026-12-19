-- 复用 EmmyLua 提供的调试器。只在插件自己的 Lua 进程内调整首次握手。
-- 不从 package.path 推断安装目录：EmmyLua 1.4.26 拼接的反斜杠路径
-- 在执行 -e 时已被 Lua 当作转义处理。会话文件同时兼容新旧 EmmyLua。
local config = assert(io.open('mobdebug-path','r'), 'EmmyLua MobDebug path file not found')
local path = config:read('*l')
config:close()
assert(path and path ~= '', 'EmmyLua MobDebug path is empty')
local mob = assert(loadfile((path:gsub('\\','/'))))('mobdebug')
local connect = mob.connect
local socket = require('socket')
function mob.connect(...)
    local peer, err = connect(...)
    if not peer then return nil, err end

    -- 首行钩子会在进入命令循环前轮询一个字节。此时若 DELB 已到达，
    -- MobDebug 会按运行中的异步断点处理，不回复 EmmyLua 正在等待的 200 OK。
    -- 让第一次阻塞读取直接交给命令循环，握手后保持原来的轮询行为。
    local starting = true
    local firstStack = true
    local startupStack = false
    return {
        receive = function(_, size, ...)
            if starting and size == 1 then return nil, 'timeout' end
            if starting then
                starting = false
                -- EmmyLua 1.4.23 先发送 DELB 再登记等待响应的命令。
                -- 仅首次握手给发送线程留出登记时间，避免本机立即返回的确认被丢弃。
                socket.sleep(0.05)
            end
            local data, failure, partial = peer:receive(size, ...)
            if firstStack and data and (data == 'STACK' or data:match('^STACK%s')) then
                firstStack = false
                startupStack = true
            end
            return data, failure, partial
        end,
        settimeout = function(_, ...) return peer:settimeout(...) end,
        send = function(_, data, ...)
            -- 1.4.23 的发送线程先写命令，再登记等待响应。
            -- 本机确认过快会丢失响应，影响初始化以及 OVER/STACK 等后续命令。
            if data:match('^200 OK') then socket.sleep(0.05) end
            if startupStack and data:match('^200 OK ') then
                startupStack = false
                -- 初次调用栈仅用于展示启动入口。先确认空调用栈，
                -- EmmyLua 注册完断点后发送 RUN。后续业务暂停使用原始调用栈。
                return peer:send('200 OK return {}\n')
            end
            return peer:send(data, ...)
        end,
        close = function() return peer:close() end
    }
end
return mob
