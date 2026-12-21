# Lua Snapshot Debugger

Debug Redis Lua scripts in IntelliJ IDEA. The plugin generates a form for `KEYS` and `ARGV`, lets you set breakpoints in the original Lua source, and shows return values and data changes.

Version 0.3.1 is a Windows x64 preview release targeting IntelliJ IDEA 2024.2 through 2026.2 (builds 242–262, JBR 21 or newer). It includes a self-contained Lua 5.1 debugger (source breakpoints, conditional breakpoints, Step Into/Over/Out, call stack, variable/table inspection, and expression evaluation) with **no EmmyLua or third-party Lua plugin required**. If EmmyLua or another Lua syntax plugin is installed, this plugin coexists cleanly and reuses its highlighting and breakpoints. The distribution includes Lua 5.1, LuaSocket, and lua-cjson, so it does not require Python, Docker, an external Lua installation, or a Java project.

## Install and run the first script

1. In **Settings → Plugins**, choose **Install Plugin from Disk** from the gear menu and select `lua-snapshot-debugger-0.3.1.zip` (no EmmyLua required; install any Lua syntax plugin if you also want syntax highlighting).
2. Open the [examples](examples) directory as an IDEA project. In [cart.lua](examples/cart.lua), set a breakpoint on the `local after = ...` line.
3. Right-click the Lua file and choose **Debug Redis Lua…**, or open **View → Tool Windows → Lua Debugger**.
4. Select **Offline · Empty Snapshot** and click **Run**. The sample returns `[0,2]` and shows the changed fields and TTL for `cart:guest`. Click **Debug** to stop at a business breakpoint using the built-in debugger (dynamic loopback port). Use F7 to step into, F8 to step over, Shift+F8 to step out, and F9 to continue.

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

The build and functional verification baseline is Windows x64 and IntelliJ IDEA 2025.3.1 (JBR 21), with no third-party plugin required.

```powershell
./build.ps1 -Idea 'C:\Tools\IntelliJ IDEA 2025.3'
```

The script compiles the plugin, runs the offline simulator checks, and creates a ZIP under `dist`. `-CheckDebug` and `-CheckProfiles` run additional checks in an isolated IDEA instance without any third-party Lua plugin.

The bundled native runtime is based on [Lua 5.1.5](https://www.lua.org/ftp/), [LuaSocket 3.1.0](https://github.com/lunarmodules/luasocket/tree/v3.1.0), and [OpenResty lua-cjson](https://github.com/openresty/lua-cjson/tree/2.1.0.14). Their license texts are included in [licenses](licenses).

## Scope and limitations

This tool is intended for trusted Lua source. The debugger, Lua interpreter, and native modules are not a security sandbox. Do not expose the debug port to a public network. Real Redis execution is not atomic: another client can change data while execution is paused, and stopping or cancelling a run does not roll back writes that already completed.

For the Chinese guide, see [README.md](README.md).
