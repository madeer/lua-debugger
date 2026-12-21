-- Built-in Lua 5.1 debugger for Lua Snapshot Debugger (no external plugin required).
local socket = require('socket')
local json = require('cjson')

local M = {}

local function norm(path)
    if not path then return '' end
    path = tostring(path):gsub('^@', ''):gsub('\\', '/')
    if path:match('^%a:/') then path = path:lower() end
    return path
end

local function safe_tostring(v)
    local ok, s = pcall(tostring, v)
    if ok then return s end
    return '<tostring error>'
end

local function is_finite_number(n)
    return type(n) == 'number' and n == n and n ~= math.huge and n ~= -math.huge
end

local function quote_string(s, limit)
    limit = limit or 256
    local truncated = #s > limit
    local slice = truncated and s:sub(1, limit) or s
    slice = slice:gsub('\\', '\\\\'):gsub('"', '\\"'):gsub('\n', '\\n'):gsub('\r', '\\r'):gsub('\t', '\\t')
    slice = slice:gsub('[%z\1-\31\127]', function(c) return ('\\x%02x'):format(c:byte()) end)
    if truncated then
        return '"' .. slice .. '…" (' .. #s .. ' bytes)'
    end
    return '"' .. slice .. '"'
end

local function format_table_preview(tbl)
    local count = 0
    local parts = {}
    local totalLen = 0
    local arrayLen = #tbl
    local seen = {}
    for i = 1, arrayLen do
        local v = rawget(tbl, i)
        if v ~= nil then
            seen[i] = true
            count = count + 1
            if totalLen < 72 and #parts < 6 then
                local item = type(v) == 'string' and quote_string(v, 24)
                    or type(v) == 'table' and '{…}'
                    or safe_tostring(v)
                parts[#parts + 1] = item
                totalLen = totalLen + #item + 2
            end
        end
    end
    for k, v in pairs(tbl) do
        if not seen[k] then
            count = count + 1
            if totalLen < 72 and #parts < 6 then
                local ks = type(k) == 'string' and k or ('[' .. safe_tostring(k) .. ']')
                local vs = type(v) == 'string' and quote_string(v, 24)
                    or type(v) == 'table' and '{…}'
                    or safe_tostring(v)
                local entry = ks .. '=' .. vs
                parts[#parts + 1] = entry
                totalLen = totalLen + #entry + 2
            end
        end
    end
    if count == 0 then return '{}' end
    local suffix = count > #parts and ', …' or ''
    return '{' .. table.concat(parts, ', ') .. suffix .. '} (' .. count .. ')'
end

local function format_short_arg(v)
    local t = type(v)
    if t == 'string' then return quote_string(v, 24) end
    if t == 'table' then return '{…}' end
    if t == 'function' then return 'fn' end
    return safe_tostring(v)
end

local function format_function(fn)
    local info = debug.getinfo(fn, 'S')
    if info and info.what == 'Lua' then
        local src = (info.source or ''):gsub('^@', ''):gsub('\\', '/')
        local short = src:match('([^/]+)$') or src
        return ('function (%s:%d)'):format(short, info.linedefined or 0)
    end
    return safe_tostring(fn)
end

local function split_lines(text)
    local lines = {}
    if type(text) ~= 'string' then return lines end
    local pos = 1
    while true do
        local nl = text:find('\n', pos, true)
        if not nl then
            lines[#lines + 1] = text:sub(pos):gsub('\r$', '')
            break
        end
        lines[#lines + 1] = text:sub(pos, nl - 1):gsub('\r$', '')
        pos = nl + 1
    end
    return lines
end

local function extract_param_names(lines, lineNum)
    if not lines or not lineNum or lineNum < 1 or lineNum > #lines then return nil end
    local snippet = lines[lineNum] or ''
    if not snippet:find(')', 1, true) and lines[lineNum + 1] then
        snippet = snippet .. ' ' .. lines[lineNum + 1]
    end
    local raw = snippet:match('function[^%(]*%(([^%)]*)%)')
    if not raw then return nil end
    local names = {}
    for token in raw:gmatch('[^,]+') do
        local name = token:match('^%s*(.-)%s*$')
        if name ~= '' and name ~= '...' then
            names[#names + 1] = name
        end
    end
    return names
end

local function child_eval_path(parentPath, key)
    if not parentPath or parentPath == '' then return nil end
    local t = type(key)
    if t == 'number' then
        return parentPath .. '[' .. tostring(key) .. ']'
    elseif t == 'string' then
        if key:match('^[%a_][%w_]*$') then
            return parentPath .. '.' .. key
        end
        return parentPath .. '[' .. quote_string(key, 256) .. ']'
    elseif t == 'boolean' then
        return parentPath .. '[' .. (key and 'true' or 'false') .. ']'
    end
    return nil
end

local STDLIB_KEYS = {
    math = true, table = true, string = true, tostring = true, tonumber = true,
    type = true, pairs = true, ipairs = true, select = true, next = true, unpack = true,
    assert = true, error = true, pcall = true, xpcall = true, setmetatable = true,
    print = true, require = true, cjson = true, redis = true
}

function M.attach(port, token, initialBreakpoints, internalFiles, sources, scriptEnv)
    local peer = assert(socket.connect('127.0.0.1', tonumber(port)), 'failed to connect to IDE debugger')
    peer:settimeout(30)
    assert(peer:send(token .. '\n'))

    local internal = {}
    for _, p in ipairs(internalFiles or {}) do
        internal[norm(p)] = true
    end
    local canonical = {}
    local sourceLines = {}
    for _, unit in pairs(sources or {}) do
        if unit and unit.path then
            local key = norm(unit.path)
            canonical[key] = unit.path:gsub('\\', '/')
            if unit.text then
                sourceLines[key] = split_lines(unit.text)
            end
        end
    end

    local function send_msg(obj)
        local ok, payload = pcall(json.encode, obj)
        if not ok then
            payload = json.encode({ error = tostring(payload) })
        end
        peer:settimeout(30)
        local sent = peer:send(payload .. '\n')
        return sent ~= nil
    end

    local breakpoints = {}
    local breakOnError = false
    local function set_breakpoints(items, notifyVerified)
        breakpoints = {}
        local verified = {}
        if type(items) == 'table' then
            for _, bp in ipairs(items) do
                if bp.path and bp.line then
                    local lineNo = math.floor(tonumber(bp.line) or 0)
                    local npath = norm(bp.path)
                    local key = npath .. ':' .. tostring(lineNo)
                    local cond = bp.condition
                    if type(cond) ~= 'string' or cond:match('^%s*$') then cond = nil end
                    local logExpr = bp.logExpr
                    if type(logExpr) ~= 'string' or logExpr:match('^%s*$') then logExpr = nil end
                    breakpoints[key] = {
                        path = bp.path,
                        line = lineNo,
                        condition = cond,
                        suspend = (bp.suspend ~= false),
                        logExpr = logExpr,
                        logMessage = not not bp.logMessage,
                        temporary = not not bp.temporary
                    }
                    local lines = sourceLines[npath]
                    if lines and lineNo >= 1 and lineNo <= #lines then
                        verified[#verified + 1] = { path = canonical[npath] or bp.path, line = lineNo }
                    end
                end
            end
        end
        if notifyVerified and #verified > 0 then
            send_msg({ event = 'verified', items = verified })
        end
    end
    set_breakpoints(initialBreakpoints, false)

    local mode = 'run'       -- 'run' | 'into' | 'over' | 'out'
    local targetDepth = 0
    local runToTarget = nil
    local pollCounter = 0
    local stopped = false
    local varRefs = {}
    local varFrames = {}
    local varPaths = {}
    local varKeyCache = {}
    local nextRef = 1
    local varEditors = {}
    local nextEdit = 1
    local fullRefs = {}
    local nextFull = 1

    local function reset_refs()
        varRefs = {}
        varFrames = {}
        varPaths = {}
        varKeyCache = {}
        nextRef = 1
        varEditors = {}
        nextEdit = 1
        fullRefs = {}
        nextFull = 1
    end

    local function register_editor(spec)
        if not spec or not spec.frame then return nil end
        local id = nextEdit
        nextEdit = nextEdit + 1
        varEditors[id] = spec
        return id
    end

    -- Called directly from pause_loop (same stack depth as collect_frames(4) and collect_frame_vars).
    local function apply_editor(editor, newVal)
        if editor.kind == 'local' then
            local name = debug.setlocal(editor.frame._level, editor.index, newVal)
            if not name then return false, 'local slot unavailable' end
            return true
        elseif editor.kind == 'upvalue' then
            local name = debug.setupvalue(editor.frame._func, editor.index, newVal)
            if not name then return false, 'upvalue slot unavailable' end
            return true
        elseif editor.kind == 'global' then
            return pcall(function() scriptEnv[editor.key] = newVal end)
        elseif editor.kind == 'table' then
            return pcall(function() editor.tbl[editor.key] = newVal end)
        end
        return false, 'unsupported variable kind'
    end

    local function editable_literal(v)
        local t = type(v)
        if t == 'nil' then return 'nil' end
        if t == 'boolean' then return v and 'true' or 'false' end
        if t == 'number' then return safe_tostring(v) end
        if t == 'string' then return quote_string(v, 4096) end
        return nil
    end

    local function encode_value(name, v, frame, editId, evalPath)
        local t = type(v)
        local item = { name = tostring(name), type = t, hasChildren = false }
        if evalPath and evalPath ~= '' then
            item.evalPath = evalPath
        end
        if editId then
            item.editId = editId
            local lit = editable_literal(v)
            if lit then item.editText = lit end
        end
        if t == 'nil' then
            item.value = 'nil'
        elseif t == 'boolean' then
            item.value = v and 'true' or 'false'
        elseif t == 'number' then
            item.value = is_finite_number(v) and safe_tostring(v) or tostring(v)
        elseif t == 'string' then
            item.value = quote_string(v, 256)
            if #v > 200 or v:find('\n', 1, true) then
                local fref = nextFull
                nextFull = nextFull + 1
                fullRefs[fref] = v
                item.fullRef = fref
                item.fullLen = #v
            end
        elseif t == 'table' then
            item.value = format_table_preview(v)
            local hasEntries = next(v) ~= nil
            local hasMeta = type(getmetatable(v)) == 'table'
            if hasEntries or hasMeta then
                local ref = nextRef
                nextRef = nextRef + 1
                varRefs[ref] = v
                varFrames[ref] = frame
                varPaths[ref] = evalPath
                item.ref = ref
                item.hasChildren = true
            end
        elseif t == 'function' then
            item.value = format_function(v)
        else
            item.value = safe_tostring(v)
        end
        return item
    end

    local function is_user_info(info)
        if not info or info.what == 'C' then return false end
        local src = info.source or ''
        if src:sub(1, 1) ~= '@' then return false end
        local n = norm(src)
        return not internal[n]
    end

    local function format_frame_params(level, info, normSrc)
        if info.what ~= 'Lua' or not info.linedefined or info.linedefined <= 0 then return '' end
        local paramNames = extract_param_names(sourceLines[normSrc], info.linedefined)
        if not paramNames or #paramNames == 0 then return '' end
        local parts = {}
        for idx, pname in ipairs(paramNames) do
            -- +1 because format_frame_params is one stack frame deeper than collect_frames.
            local k, v = debug.getlocal(level + 1, idx)
            if k == pname then
                parts[#parts + 1] = pname .. '=' .. format_short_arg(v)
            else
                parts[#parts + 1] = pname
            end
            if #parts >= 6 then
                if #paramNames > 6 then parts[#parts + 1] = '…' end
                break
            end
        end
        return table.concat(parts, ', ')
    end

    -- Collect user stack frames starting at `startLevel` (in caller's stack numbering).
    local function collect_frames(startLevel)
        local frames = {}
        local level = startLevel
        while true do
            local info = debug.getinfo(level, 'nSluf')
            if not info then break end
            if is_user_info(info) then
                local src = (info.source or ''):gsub('^@', ''):gsub('\\', '/')
                local n = norm(src)
                local file = canonical[n] or src
                local fname = info.name
                if not fname or fname == '' then
                    if info.what == 'main' then
                        fname = file:match('([^/]+)$') or '<main>'
                    else
                        fname = ('<anonymous:%d>'):format(info.linedefined or 0)
                    end
                end
                local params = format_frame_params(level, info, n)
                frames[#frames + 1] = {
                    id = #frames,
                    name = fname,
                    params = params,
                    file = file,
                    line = info.currentline or 1,
                    _level = level,
                    _func = info.func
                }
            end
            level = level + 1
        end
        return frames
    end

    local function user_depth(startLevel)
        local d = 0
        local level = startLevel
        while true do
            local info = debug.getinfo(level, 'S')
            if not info then break end
            if is_user_info(info) then d = d + 1 end
            level = level + 1
        end
        return d
    end

    local function serialize_frames(frames)
        local out = {}
        for i, f in ipairs(frames) do
            out[i] = { id = f.id, name = f.name, params = f.params, file = f.file, line = f.line }
        end
        return out
    end

    local function collect_frame_vars(frame)
        local localsList = {}
        local inputsList = {}
        local upvaluesList = {}
        local globalsList = {}

        -- 1. Locals (later index shadows earlier local of same name)
        local localOrder = {}
        local localSlots = {}
        local i = 1
        while true do
            local k, v = debug.getlocal(frame._level, i)
            if not k then break end
            if k:sub(1, 1) ~= '(' then
                if localSlots[k] == nil then localOrder[#localOrder + 1] = k end
                localSlots[k] = { index = i, value = v }
            end
            i = i + 1
        end
        for _, k in ipairs(localOrder) do
            local slot = localSlots[k]
            local editId = register_editor({ kind = 'local', frame = frame, index = slot.index })
            localsList[#localsList + 1] = encode_value(k, slot.value, frame, editId, k)
        end

        -- 2. Upvalues
        if frame._func then
            local u = 1
            while true do
                local k, v = debug.getupvalue(frame._func, u)
                if not k then break end
                if k:sub(1, 1) ~= '(' then
                    local editId = register_editor({ kind = 'upvalue', frame = frame, index = u })
                    upvaluesList[#upvaluesList + 1] = encode_value(k, v, frame, editId, k)
                end
                u = u + 1
            end
        end

        -- 3. Redis script inputs (KEYS, ARGV) + user globals + built-ins in scriptEnv
        if type(scriptEnv) == 'table' then
            for _, special in ipairs({ 'KEYS', 'ARGV' }) do
                if scriptEnv[special] ~= nil then
                    local editId = register_editor({ kind = 'global', frame = frame, key = special })
                    inputsList[#inputsList + 1] = encode_value(special, scriptEnv[special], frame, editId, special)
                end
            end
            local userGlobals = {}
            local builtins = {}
            for k in pairs(scriptEnv) do
                if type(k) == 'string' and k ~= 'KEYS' and k ~= 'ARGV' then
                    if STDLIB_KEYS[k] then
                        builtins[#builtins + 1] = k
                    else
                        userGlobals[#userGlobals + 1] = k
                    end
                end
            end
            table.sort(userGlobals)
            table.sort(builtins)
            for _, k in ipairs(userGlobals) do
                local editId = register_editor({ kind = 'global', frame = frame, key = k })
                globalsList[#globalsList + 1] = encode_value(k, scriptEnv[k], frame, editId, k)
            end
            for _, k in ipairs(builtins) do
                globalsList[#globalsList + 1] = encode_value(k, scriptEnv[k], frame, nil, k)
            end
        end

        return {
            locals = localsList,
            inputs = inputsList,
            upvalues = upvaluesList,
            globals = globalsList
        }
    end

    local function build_table_entries(refId, tbl)
        local cached = varKeyCache[refId]
        if cached then return cached end
        local entries = {}
        local arrayLen = #tbl
        local seen = {}
        for i = 1, arrayLen do
            local v = rawget(tbl, i)
            if v ~= nil then
                seen[i] = true
                entries[#entries + 1] = { key = i, display = '[' .. i .. ']', isMeta = false }
            end
        end
        local otherKeys = {}
        for k in pairs(tbl) do
            if not seen[k] then otherKeys[#otherKeys + 1] = k end
        end
        table.sort(otherKeys, function(a, b) return safe_tostring(a) < safe_tostring(b) end)
        for _, k in ipairs(otherKeys) do
            local display = type(k) == 'string' and k or ('[' .. safe_tostring(k) .. ']')
            entries[#entries + 1] = { key = k, display = display, isMeta = false }
        end
        local mt = getmetatable(tbl)
        if type(mt) == 'table' then
            entries[#entries + 1] = { key = nil, display = '<metatable>', isMeta = true }
        end
        varKeyCache[refId] = entries
        return entries
    end

    local function collect_children(refId, startOffset, pageCount)
        local tbl = varRefs[refId]
        local frame = varFrames[refId]
        local parentPath = varPaths[refId]
        if type(tbl) ~= 'table' then return {}, 0, 0 end
        local entries = build_table_entries(refId, tbl)
        local total = #entries
        local startIdx = math.max(1, math.floor(tonumber(startOffset) or 0) + 1)
        local limit = math.max(1, math.min(500, math.floor(tonumber(pageCount) or 100)))
        local endIdx = math.min(total, startIdx + limit - 1)
        local items = {}
        for i = startIdx, endIdx do
            local entry = entries[i]
            if entry.isMeta then
                items[#items + 1] = encode_value('<metatable>', getmetatable(tbl), frame, nil, nil)
            else
                local editId = register_editor({ kind = 'table', frame = frame, tbl = tbl, key = entry.key })
                local cpath = child_eval_path(parentPath, entry.key)
                items[#items + 1] = encode_value(entry.display, tbl[entry.key], frame, editId, cpath)
            end
        end
        return items, total, endIdx
    end

    local hook -- forward declaration

    local function eval_in_frame(frame, expr)
        local NIL = {}
        local locals = {}
        local i = 1
        while true do
            local k, v = debug.getlocal(frame._level, i)
            if not k then break end
            if k:sub(1, 1) ~= '(' then
                locals[k] = (v == nil) and NIL or v
            end
            i = i + 1
        end
        local upvalues = {}
        if frame._func then
            local u = 1
            while true do
                local k, v = debug.getupvalue(frame._func, u)
                if not k then break end
                if k:sub(1, 1) ~= '(' and upvalues[k] == nil then
                    upvalues[k] = (v == nil) and NIL or v
                end
                u = u + 1
            end
        end
        local evalEnv = setmetatable({}, {
            __index = function(_, key)
                local lv = locals[key]
                if lv ~= nil then return lv == NIL and nil or lv end
                local uv = upvalues[key]
                if uv ~= nil then return uv == NIL and nil or uv end
                if scriptEnv then return scriptEnv[key] end
                return nil
            end
        })
        local fn, err = loadstring('return ' .. expr, '=eval')
        if not fn then
            local fn2, err2 = loadstring(expr, '=eval')
            if fn2 then fn, err = fn2, nil else err = err or err2 end
        end
        if not fn then return false, err end
        setfenv(fn, evalEnv)
        local ok, res = pcall(fn)
        return ok, res
    end

    local function poll_running_commands()
        local readable = socket.select({ peer }, nil, 0)
        while readable and #readable > 0 do
            peer:settimeout(5)
            local line, err = peer:receive('*l')
            if not line then
                if err == 'closed' then
                    stopped = true
                    debug.sethook()
                end
                return
            end
            local ok, msg = pcall(json.decode, line)
            if ok and type(msg) == 'table' then
                if msg.cmd == 'breakpoints' then
                    set_breakpoints(msg.items, true)
                elseif msg.cmd == 'config' then
                    if msg.breakOnError ~= nil then breakOnError = not not msg.breakOnError end
                elseif msg.cmd == 'pause' then
                    mode = 'into'
                elseif msg.cmd == 'stop' then
                    stopped = true
                    debug.sethook()
                    error('调试已停止', 0)
                end
            end
            readable = socket.select({ peer }, nil, 0)
        end
    end

    -- Enter pause command loop.
    -- Call stack inside collect_frames(4), collect_frame_vars(f), eval_in_frame(f), and apply_editor:
    --   1 = helper, 2 = pause_loop, 3 = caller (hook or onError), 4+ = user frames (internal skipped).
    local function pause_loop(reason, curDepth, errorMessage)
        reset_refs()
        local frames = collect_frames(4)
        if #frames == 0 then return end
        local event = { event = 'paused', reason = reason, frames = serialize_frames(frames) }
        if errorMessage then event.error = tostring(errorMessage) end
        if not send_msg(event) then
            stopped = true
            debug.sethook()
            return
        end
        while true do
            peer:settimeout(3600)
            local line, err = peer:receive('*l')
            if not line then
                stopped = true
                debug.sethook()
                return
            end
            local ok, msg = pcall(json.decode, line)
            if ok and type(msg) == 'table' then
                local cmd = msg.cmd
                if cmd == 'continue' then
                    mode = 'run'
                    runToTarget = nil
                    reset_refs()
                    return
                elseif cmd == 'runTo' then
                    mode = 'run'
                    runToTarget = norm(msg.path) .. ':' .. tostring(math.floor(tonumber(msg.line) or 0))
                    reset_refs()
                    return
                elseif cmd == 'stepOver' then
                    mode = 'over'
                    runToTarget = nil
                    targetDepth = curDepth
                    reset_refs()
                    return
                elseif cmd == 'stepInto' then
                    mode = 'into'
                    runToTarget = nil
                    reset_refs()
                    return
                elseif cmd == 'stepOut' then
                    mode = 'out'
                    runToTarget = nil
                    targetDepth = curDepth - 1
                    reset_refs()
                    return
                elseif cmd == 'breakpoints' then
                    set_breakpoints(msg.items, true)
                    if msg.id then send_msg({ id = msg.id, ok = true }) end
                elseif cmd == 'config' then
                    if msg.breakOnError ~= nil then breakOnError = not not msg.breakOnError end
                    if msg.id then send_msg({ id = msg.id, ok = true }) end
                elseif cmd == 'vars' then
                    local f = frames[(tonumber(msg.frame) or 0) + 1]
                    local grouped = f and collect_frame_vars(f) or { locals = {}, inputs = {}, upvalues = {}, globals = {} }
                    send_msg({
                        id = msg.id,
                        ok = true,
                        locals = grouped.locals,
                        inputs = grouped.inputs,
                        upvalues = grouped.upvalues,
                        globals = grouped.globals
                    })
                elseif cmd == 'children' then
                    local children, total, nextOffset = collect_children(tonumber(msg.ref) or 0, msg.start, msg.count)
                    send_msg({ id = msg.id, ok = true, children = children, total = total, nextOffset = nextOffset })
                elseif cmd == 'fullValue' then
                    local text = fullRefs[tonumber(msg.fullRef) or 0]
                    if type(text) == 'string' then
                        if #text > 2 * 1024 * 1024 then
                            text = text:sub(1, 2 * 1024 * 1024) .. '\n... (truncated at 2 MiB)'
                        end
                        send_msg({ id = msg.id, ok = true, text = text })
                    else
                        send_msg({ id = msg.id, ok = false, error = 'full value unavailable' })
                    end
                elseif cmd == 'eval' then
                    local f = frames[(tonumber(msg.frame) or 0) + 1]
                    if not f then
                        send_msg({ id = msg.id, ok = false, error = 'stack frame not found' })
                    else
                        local exprStr = tostring(msg.expr or '')
                        local eok, eres = eval_in_frame(f, exprStr)
                        if eok then
                            send_msg({ id = msg.id, ok = true, value = encode_value(exprStr, eres, f, nil, exprStr) })
                        else
                            send_msg({ id = msg.id, ok = false, error = safe_tostring(eres) })
                        end
                    end
                elseif cmd == 'setVar' then
                    local editor = varEditors[tonumber(msg.editId) or 0]
                    if not editor then
                        send_msg({ id = msg.id, ok = false, error = 'variable is not editable' })
                    else
                        local eok, eres = eval_in_frame(editor.frame, tostring(msg.expr or ''))
                        if not eok then
                            send_msg({ id = msg.id, ok = false, error = safe_tostring(eres) })
                        else
                            local sok, serr = apply_editor(editor, eres)
                            if sok then
                                send_msg({ id = msg.id, ok = true })
                            else
                                send_msg({ id = msg.id, ok = false, error = safe_tostring(serr) })
                            end
                        end
                    end
                elseif cmd == 'stop' then
                    stopped = true
                    debug.sethook()
                    error('调试已停止', 0)
                end
            end
        end
    end

    -- Wait for initial handshake ("go" + latest breakpoints + config) from IDE before installing hook.
    while true do
        peer:settimeout(30)
        local line = assert(peer:receive('*l'), 'IDE debugger closed during handshake')
        local msg = json.decode(line)
        if msg.cmd == 'breakpoints' then
            set_breakpoints(msg.items, false)
        elseif msg.cmd == 'config' then
            if msg.breakOnError ~= nil then breakOnError = not not msg.breakOnError end
        elseif msg.cmd == 'go' then
            if msg.breakpoints then set_breakpoints(msg.breakpoints, true) else set_breakpoints(initialBreakpoints, true) end
            if msg.breakOnError ~= nil then breakOnError = not not msg.breakOnError end
            break
        elseif msg.cmd == 'stop' then
            stopped = true
            peer:close()
            error('调试已取消', 0)
        end
    end

    hook = function(_, line)
        if stopped then return end
        local info = debug.getinfo(2, 'S')
        if not is_user_info(info) then return end

        pollCounter = pollCounter + 1
        if pollCounter >= 16 then
            pollCounter = 0
            poll_running_commands()
            if stopped then return end
        end

        local npath = norm(info.source)
        local key = npath .. ':' .. tostring(line)
        local bp = breakpoints[key]
        local hitReason = nil

        if runToTarget and key == runToTarget then
            runToTarget = nil
            hitReason = 'step'
        end

        if bp then
            local matched = true
            local topInfo = nil
            if bp.condition then
                topInfo = debug.getinfo(2, 'nSluf')
                local condFrame = { _level = 3, _func = topInfo and topInfo.func }
                local ok, val = eval_in_frame(condFrame, bp.condition)
                matched = ok and not not val
            end
            if matched then
                if bp.logMessage then
                    local file = canonical[npath] or (info.source or ''):gsub('^@', ''):gsub('\\', '/')
                    send_msg({ event = 'output', stream = 'stdout', text = 'Breakpoint reached at ' .. file .. ':' .. tostring(line) })
                end
                if bp.logExpr then
                    if not topInfo then topInfo = debug.getinfo(2, 'nSluf') end
                    local logFrame = { _level = 3, _func = topInfo and topInfo.func }
                    local ok, val = eval_in_frame(logFrame, bp.logExpr)
                    if ok then
                        send_msg({ event = 'output', stream = 'stdout', text = safe_tostring(val) })
                    else
                        send_msg({ event = 'output', stream = 'stderr', text = 'Logpoint error: ' .. safe_tostring(val) })
                    end
                end
                if bp.temporary then
                    breakpoints[key] = nil
                    local file = canonical[npath] or bp.path
                    send_msg({ event = 'bpHitOnce', path = file, line = line })
                end
                if bp.suspend then
                    hitReason = 'breakpoint'
                end
            end
        end

        local curDepth = nil
        if not hitReason and mode ~= 'run' then
            if mode == 'into' then
                hitReason = 'step'
            elseif mode == 'over' or mode == 'out' then
                curDepth = user_depth(3)
                if curDepth <= targetDepth then
                    hitReason = 'step'
                end
            end
        end

        if hitReason then
            if not curDepth then curDepth = user_depth(3) end
            pause_loop(hitReason, curDepth, nil)
        end
    end

    debug.sethook(hook, 'l')

    return {
        output = function(stream, text)
            if stopped then return end
            pcall(send_msg, { event = 'output', stream = stream or 'stdout', text = tostring(text) })
        end,
        onError = function(err, tb)
            if stopped then return end
            pcall(send_msg, { event = 'output', stream = 'stderr', text = 'Lua error: ' .. tostring(tb or err) })
            if breakOnError then
                debug.sethook()
                pause_loop('exception', 0, tostring(err))
            end
        end,
        close = function()
            stopped = true
            debug.sethook()
            pcall(send_msg, { event = 'stopped' })
            pcall(function() peer:close() end)
        end
    }
end

return M
