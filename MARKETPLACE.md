# Lua Debugger — JetBrains Marketplace Listing

## Short description

Debug Redis Lua scripts in IntelliJ IDEA with generated KEYS/ARGV forms, offline execution, Redis snapshots, real Redis debugging, and source breakpoints.

## Full description

Lua Debugger helps developers inspect and debug Redis Lua scripts directly in IntelliJ IDEA. It scans the script to generate editable KEYS and ARGV forms, supports offline and Redis snapshot execution, and includes a built-in Lua 5.1 debugger so breakpoints, stepping, variable inspection, and expression evaluation work directly in the Lua file you are editing — with no third-party Lua plugin required.

The plugin is a Windows x64 preview release requiring IntelliJ IDEA 2024.2 or later (build 242 or later, JBR 21 or newer), with no upper build limit. It bundles Lua 5.1, LuaSocket, and lua-cjson, and does not require EmmyLua, Python, Docker, an external Lua installation, or a Java project. If EmmyLua or another Lua syntax plugin is installed, it coexists cleanly and reuses existing breakpoints and highlighting.

Use offline mode for safe local simulation, snapshot mode to load Redis data into memory before execution, or real Redis mode when you need to inspect live reads and writes. Real Redis mode shows the target connection and KEYS before execution and restricts access to the keys declared by the current script.

## Release notes for 0.3.6

- Removed the IDE build upper limit so build 263 and later are no longer excluded by the plugin descriptor.
- Kept the minimum supported IDE build at 242 (IntelliJ IDEA 2024.2).

## Release notes for 0.3.5

- Fixed script search suggestions closing on alternate keystrokes, including when deleting characters.
- Added English / Simplified Chinese placeholder text to the script search field.

## Release notes for 0.3.3

- Fixed errors and text/caret changes while typing in the script search field.
- Fixed the parameter form disappearing or losing entered values when the script selector loses focus.
- Restored the native IDE editor for script selection.

## Release notes for 0.3.2

- Added searchable Lua script selection: type a file name, path, or title keyword directly into the script selector.
- Removed duplicated parameter hints below input fields; field hints remain available as input placeholders.
- Documented the English / Simplified Chinese language switch in the user guides.

## Release notes for 0.3.1

- Redesigned the Lua Debugger tool window as a compact top-action workbench with script selector + primary Debug/Run bar, slim environment strip (with collapsible connection drawer and red safety banner in Live Redis mode), tagged `KEYS`/`ARGV` parameter form, live `KEYS`/`ARGV` preview drawer with `Copy redis-cli`, line-numbered JSON editor, and structured color-coded key diff cards.
- Added inline **Test Connection** with latency feedback inside the Redis connection editor dialog.
- Added full English / Simplified Chinese localization (defaulting to English) with instant live switching via **Settings → Tools → Lua Debugger** and the tool window gear menu (`⋮ → Language`).

## Release notes for 0.3.0

- Removed the hard dependency on EmmyLua (`com.tang`).
- Added a built-in Lua 5.1 debugger and native IntelliJ IDEA `XDebugger` integration supporting line and conditional breakpoints, Step Over / Step Into / Step Out, call stack filtering, variable/table inspection, and expression evaluation.
- Switched to dynamic loopback debug ports (eliminating the single-session port 8172 limit).
- Coexists automatically with EmmyLua or other Lua syntax plugins without duplicate gutter breakpoint prompts.

## Suggested tags

`Lua`, `Redis`, `Debugger`, `Development Tools`

## Links to provide during upload

- Website: the public GitHub repository URL is acceptable, for example `https://github.com/<owner>/<repository>`.
- Source code: use the same public GitHub repository URL if the plugin is released under an open-source license.
- Documentation: link to `README.en.md` in that repository.
