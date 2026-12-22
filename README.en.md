# Lua Debugger

Debug Redis Lua scripts in IntelliJ IDEA. The plugin generates `KEYS` / `ARGV` forms, supports offline execution, Redis snapshots, live Redis debugging, and source-level Lua debugging.

> 中文文档：[README.md](README.md) · Latest release: [v0.3.6](https://github.com/madeer/lua-debugger/releases/tag/v0.3.6)

## What it does

- Scans Lua scripts and generates editable `KEYS` / `ARGV` forms
- Provides Offline, Redis Snapshot, and Real Redis execution modes
- Includes a built-in Lua 5.1 debugger with breakpoints, conditional breakpoints, stepping, call stack, variables, and expression evaluation
- Shows return values, logs, and Redis key diffs
- The workbench UI can switch between English and Simplified Chinese
- Requires no EmmyLua, third-party Lua plugin, Python, Docker, or external Lua installation

## Compatibility

| Item | Requirement |
| --- | --- |
| Operating system | Windows x64 |
| IntelliJ IDEA | 2024.2 or later, build 242 or later, no upper build limit |
| Current version | 0.3.6 |

## Quick start

1. Download `lua-debugger-0.3.6.zip` from the [Release](https://github.com/madeer/lua-debugger/releases/tag/v0.3.6), then install it from **Settings → Plugins → Install Plugin from Disk**.
2. Open the [examples](examples) directory as an IDEA project.
3. Open [examples/cart.lua](examples/cart.lua), right-click it, and choose **Debug Redis Lua…**. You can also open **View → Tool Windows → Lua Debugger**.
4. Select **Offline · Empty Snapshot** and click **Run**. The sample returns `[0,2]` and shows the changes to `cart:guest`.

Click **Debug** to use the built-in debugger. Common shortcuts: F7 step into, F8 step over, Shift+F8 step out, and F9 resume.

## Interface language

The workbench supports English and Simplified Chinese. Open **Settings → Tools → Lua Debugger** and choose a language under **Interface language**. You can also use **⋮ → Language** in the top-right corner of the tool window. The language is applied immediately to open Lua Debugger panels without restarting IDEA.

## Execution modes

| Mode | Reads | Writes | Use it for |
| --- | --- | --- | --- |
| Offline · Empty Snapshot | Empty local data | Local memory | Fast logic checks |
| Redis Snapshot · In-Memory Read/Write | Redis data loaded before execution | Local memory | Safe reproduction with Redis data |
| Real Redis · Remote Read/Write | Live Redis for every command | Immediately to Redis | Development environment integration |

Real Redis mode confirms the connection and `KEYS` before execution and only permits keys declared by the script. Completed writes are not rolled back when a run is stopped, cancelled, or fails. Use an isolated development Redis instance.

## Script forms and configuration

The plugin scans UTF-8 Lua files containing `KEYS`, `ARGV`, or `redis.call`. Comments can provide a title, key names, and argument hints:

```lua
-- @title Add item to cart
-- KEYS[1] = cart:{customer}
-- ARGV[1] = item      Item code
-- ARGV[2] = quantity  Quantity
local count = redis.call('HINCRBY', KEYS[1], ARGV[1], ARGV[2])
return count
```

For custom options, defaults, or parameter order, add `lua-snapshot.json` to the script directory. See the complete example at [examples/lua-snapshot.json](examples/lua-snapshot.json). Scripts that cannot be inferred automatically can use manually entered `KEYS` / `ARGV` JSON.

## Saved cases

Use **Save As** and **Load** to store a script path and its parameters. A case may contain business keys and sensitive values, so keep `*.local.json` files on the local machine and out of source control. Redis passwords are stored by IDEA Password Safe.

## Build from source

The verified build baseline is Windows x64 with IntelliJ IDEA 2025.3.1. The build script uses the IDEA installation directory and SDK you provide; other compatible IDEA versions can also be tried:

```powershell
./build.ps1 -Idea 'C:\Tools\IntelliJ IDEA 2025.3'
```

The script compiles the plugin, runs offline simulator checks, and creates a ZIP under `dist`. Optional checks:

- `-CheckDebug` — verify the built-in debugger
- `-CheckProfiles` — verify the connection profile UI
- `-SampleProject <path>` — scan an additional local project

## Notes and limitations

- Use only trusted Lua source; the debugger and Lua runtime are not a security sandbox.
- Real Redis execution is not atomic. Other clients may change data while execution is paused.
- Real mode supports common String, Hash, and expiration commands. It does not support EVAL, transactions, Pub/Sub, server administration commands, or List / Set / ZSet.

See the [Chinese quick-start guide](docs/快速上手.md) for more details. Third-party license texts are in [licenses](licenses).
