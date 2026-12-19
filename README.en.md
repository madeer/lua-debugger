# Lua Snapshot Debugger

Debug Redis Lua scripts in IntelliJ IDEA. The plugin generates a form for `KEYS` and `ARGV`, lets you set breakpoints in the original Lua source, and shows return values and data changes.

Version 0.2.10 is a Windows x64 preview release targeting IntelliJ IDEA 2024.2 through 2026.2 (builds 242–262, JBR 21 or newer). Marketplace Plugin Verifier reported compatibility for 0.2.9 from IntelliJ IDEA 2024.2.6 through 2026.2.7; the full matrix has not been rerun for 0.2.10. Build and functional tests use IntelliJ IDEA 2025.3.1 with EmmyLua 1.4.23 and 1.4.26, tested separately. The plugin depends on EmmyLua's debugger API; other EmmyLua versions require separate validation. IntelliJ IDEA 2026.3 is not declared yet because the EmmyLua dependency has not passed verification there. The distribution includes Lua 5.1, LuaSocket, and lua-cjson, so it does not require Python, Docker, an external Lua installation, or a Java project.

## Install and run the first script

1. Install or enable **EmmyLua** (plugin ID `com.tang`) in **Settings → Plugins**.
2. Choose **Install Plugin from Disk** from the plugin gear menu and select `lua-snapshot-debugger-0.2.10.zip`.
3. Open the [examples](examples) directory as an IDEA project. In [cart.lua](examples/cart.lua), set a breakpoint on the `local after = ...` line.
4. Right-click the Lua file and choose **Debug Redis Lua…**, or open **View → Tool Windows → Lua Debugger**.
5. Select **Offline · Empty Snapshot** and click **Run**. The sample returns `[0,2]` and shows the changed fields and TTL for `cart:guest`. Click **Debug** to stop at a business breakpoint. Use F7 to step into, F8 to step over, and F9 to continue.

Keep only one EmmyLua MobDebug session open at a time. The default debug port is 8172.

## Execution modes

| Mode | Reads | Writes |
| --- | --- | --- |
| Offline · Empty Snapshot | Empty local data | Local memory |
| Redis Snapshot · In-Memory Read/Write | Redis data loaded before execution | Local memory |
| Real Redis · Remote Read/Write | Live Redis for every command | Immediately to Redis |

Real Redis mode asks for confirmation before each run or debug session and only permits the keys declared by the current script. It does not provide EVAL, transactions, Pub/Sub, server administration commands, or List/Set/ZSet commands. Use an isolated development Redis instance.

## Script forms and configuration

The plugin scans UTF-8 Lua files for `KEYS`, `ARGV`, and `redis.call`. It also understands comments such as:

```lua
-- @title Add item to cart
-- KEYS[1] = cart:{customer}
-- ARGV[1] = item      Item code
-- ARGV[2] = quantity  Quantity
local count = redis.call('HINCRBY', KEYS[1], ARGV[1], ARGV[2])
return count
```

For custom forms, put `lua-snapshot.json` in the Lua script root, `.idea`, or a `config` directory. The example configuration is available at [examples/lua-snapshot.json](examples/lua-snapshot.json). A manually entered JSON form is available for scripts whose keys or arguments cannot be inferred automatically.

## Profiles and saved cases

Use **Save As** and **Load** to store a script path and its parameters. A saved case can contain business keys and arguments, so keep `*.local.json` files on the local machine and out of source control. Redis connection passwords are stored by IDEA Password Safe.

## Build from source

The build and functional verification baseline is Windows x64, PowerShell 7, and IntelliJ IDEA 2025.3.1 (JBR 21), with EmmyLua 1.4.23 and 1.4.26 tested separately. The package targets IntelliJ IDEA 2024.2–2026.2 (builds 242–262); Marketplace Plugin Verifier checked this range for 0.2.9.

```powershell
./build.ps1 -Idea 'C:\Tools\IntelliJ IDEA 2025.3' -Emmy 'C:\Tools\IntelliJ-EmmyLua'
```

The script compiles the plugin, runs the offline simulator checks, and creates a ZIP under `dist`. `-CheckDebug` and `-CheckProfiles` run additional checks in an isolated IDEA instance.

Version 0.2.10 fixes MobDebug startup with EmmyLua 1.4.26 on Windows. EmmyLua inserts native paths into Lua string literals without escaping backslashes, corrupting the path before module loading. The plugin now passes the installed module's actual path through a UTF-8 session file, removed when the session closes. Build checks cover both path formats and module paths containing spaces and quotes.

The bundled native runtime is based on [Lua 5.1.5](https://www.lua.org/ftp/), [LuaSocket 3.1.0](https://github.com/lunarmodules/luasocket/tree/v3.1.0), and [OpenResty lua-cjson](https://github.com/openresty/lua-cjson/tree/2.1.0.14). Their license texts are included in [licenses](licenses). EmmyLua is installed separately.

## Scope and limitations

This tool is intended for trusted Lua source. The debugger, Lua interpreter, and native modules are not a security sandbox. Do not expose the debug port to a public network. Real Redis execution is not atomic: another client can change data while execution is paused, and stopping or cancelling a run does not roll back writes that already completed.

For the Chinese guide, see [README.md](README.md).
