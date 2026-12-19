# Lua Snapshot Debugger — JetBrains Marketplace Listing

## Short description

Debug Redis Lua scripts in IntelliJ IDEA with generated KEYS/ARGV forms, offline execution, Redis snapshots, real Redis debugging, and source breakpoints.

## Full description

Lua Debugger helps developers inspect and debug Redis Lua scripts directly in IntelliJ IDEA. It scans the script to generate editable KEYS and ARGV forms, supports offline and Redis snapshot execution, and can attach EmmyLua MobDebug to the original source so breakpoints and stepping work in the Lua file you are editing.

The plugin is a Windows x64 preview release. It requires EmmyLua 1.4.23 and bundles Lua 5.1, LuaSocket, and lua-cjson. It does not require Python, Docker, an external Lua installation, or a Java project.

Use offline mode for safe local simulation, snapshot mode to load Redis data into memory before execution, or real Redis mode when you need to inspect live reads and writes. Real Redis mode shows the target connection and KEYS before execution and restricts access to the keys declared by the current script.

## Release notes for 0.2.7

- Renamed the plugin to Lua Snapshot Debugger for a more distinctive Marketplace identity.
- Added the English Marketplace and project documentation.
- Kept the Windows x64 runtime and EmmyLua 1.4.23 integration.
- No functional behavior was changed from 0.2.6.

## Suggested tags

`Lua`, `Redis`, `Debugger`, `Development Tools`

## Links to provide during upload

- Website: the public GitHub repository URL is acceptable, for example `https://github.com/<owner>/<repository>`.
- Source code: use the same public GitHub repository URL if the plugin is released under an open-source license.
- Documentation: link to `README.en.md` in that repository.
