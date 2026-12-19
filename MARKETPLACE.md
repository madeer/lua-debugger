# Lua Snapshot Debugger — JetBrains Marketplace Listing

## Short description

Debug Redis Lua scripts in IntelliJ IDEA with generated KEYS/ARGV forms, offline execution, Redis snapshots, real Redis debugging, and source breakpoints.

## Full description

Lua Debugger helps developers inspect and debug Redis Lua scripts directly in IntelliJ IDEA. It scans the script to generate editable KEYS and ARGV forms, supports offline and Redis snapshot execution, and can attach EmmyLua MobDebug to the original source so breakpoints and stepping work in the Lua file you are editing.

The plugin is a Windows x64 preview release targeting IntelliJ IDEA 2025.3 and later (build 253+, JBR 21 or newer). It has been verified on IntelliJ IDEA 2025.3.1 with EmmyLua 1.4.23. The plugin depends on EmmyLua's debugger API; other EmmyLua versions require separate validation. It bundles Lua 5.1, LuaSocket, and lua-cjson, and does not require Python, Docker, an external Lua installation, or a Java project.

Use offline mode for safe local simulation, snapshot mode to load Redis data into memory before execution, or real Redis mode when you need to inspect live reads and writes. Real Redis mode shows the target connection and KEYS before execution and restricts access to the keys declared by the current script.

## Release notes for 0.2.8

- Narrowed the declared IntelliJ compatibility range to 2025.3+ (build 253+) based on Plugin Verifier results.
- Documented the verified baseline: IntelliJ IDEA 2025.3.1 and EmmyLua 1.4.23.
- Clarified that other EmmyLua versions require separate validation.

## Suggested tags

`Lua`, `Redis`, `Debugger`, `Development Tools`

## Links to provide during upload

- Website: the public GitHub repository URL is acceptable, for example `https://github.com/<owner>/<repository>`.
- Source code: use the same public GitHub repository URL if the plugin is released under an open-source license.
- Documentation: link to `README.en.md` in that repository.
