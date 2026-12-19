# Lua Snapshot Debugger — JetBrains Marketplace Listing

## Short description

Debug Redis Lua scripts in IntelliJ IDEA with generated KEYS/ARGV forms, offline execution, Redis snapshots, real Redis debugging, and source breakpoints.

## Full description

Lua Debugger helps developers inspect and debug Redis Lua scripts directly in IntelliJ IDEA. It scans the script to generate editable KEYS and ARGV forms, supports offline and Redis snapshot execution, and can attach EmmyLua MobDebug to the original source so breakpoints and stepping work in the Lua file you are editing.

The plugin is a Windows x64 preview release targeting IntelliJ IDEA 2024.2 through 2026.2 (builds 242–262, JBR 21 or newer). Marketplace Plugin Verifier reports compatibility from IntelliJ IDEA 2024.2.6 through 2026.2.7; build and functional tests use IntelliJ IDEA 2025.3.1 with EmmyLua 1.4.23. The plugin depends on EmmyLua's debugger API; other EmmyLua versions require separate validation. IntelliJ IDEA 2026.3 is not declared yet because the EmmyLua dependency has not passed verification there. It bundles Lua 5.1, LuaSocket, and lua-cjson, and does not require Python, Docker, an external Lua installation, or a Java project.

Use offline mode for safe local simulation, snapshot mode to load Redis data into memory before execution, or real Redis mode when you need to inspect live reads and writes. Real Redis mode shows the target connection and KEYS before execution and restricts access to the keys declared by the current script.

## Release notes for 0.2.9

- Declared IntelliJ IDEA 2024.2–2026.2 compatibility (builds 242–262), matching the successful Marketplace Plugin Verifier results.
- Capped the range before IntelliJ IDEA 2026.3 because EmmyLua dependency verification failed there.
- Documented the functional baseline: IntelliJ IDEA 2025.3.1 and EmmyLua 1.4.23.
- Clarified that other EmmyLua versions require separate validation.

## Suggested tags

`Lua`, `Redis`, `Debugger`, `Development Tools`

## Links to provide during upload

- Website: the public GitHub repository URL is acceptable, for example `https://github.com/<owner>/<repository>`.
- Source code: use the same public GitHub repository URL if the plugin is released under an open-source license.
- Documentation: link to `README.en.md` in that repository.
