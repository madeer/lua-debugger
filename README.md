# Lua Snapshot Debugger

在 IntelliJ IDEA 中调试 Redis Lua：自动生成 `KEYS` / `ARGV` 参数表单，支持离线执行、Redis 快照、真实 Redis 调试，以及源码断点、单步和变量查看。

> English: [README.en.md](README.en.md) · 最新版本：[v0.3.4 Release](https://github.com/madeer/lua-debugger/releases/tag/v0.3.4)

## 主要能力

- 自动扫描 Lua 脚本并生成 `KEYS` / `ARGV` 表单
- 离线、Redis 快照、真实 Redis 三种执行模式
- 内置 Lua 5.1 调试器：断点、条件断点、单步、调用栈、变量展开和表达式求值
- 查看返回值、日志和 Redis Key 数据变化
- 工作台支持 English / 简体中文切换
- 不依赖 EmmyLua、其他 Lua 插件、Python、Docker 或外部 Lua

## 兼容性

| 项目 | 要求 |
| --- | --- |
| 操作系统 | Windows x64 |
| IntelliJ IDEA | 2024.2–2026.2，build 242–262 |
| 当前版本 | 0.3.4 |

## 快速开始

1. 从 [Release](https://github.com/madeer/lua-debugger/releases/tag/v0.3.4) 下载 `lua-snapshot-debugger-0.3.4.zip`，在 **Settings → Plugins → Install Plugin from Disk** 中安装。
2. 用 IDEA 打开 [examples](examples) 目录。
3. 打开 [examples/cart.lua](examples/cart.lua)，右键选择 **Debug Redis Lua…**，或打开 **View → Tool Windows → Lua Debugger**。
4. 选择 **离线 · 空快照**，点击 **运行**。示例会返回 `[0,2]`，并显示 `cart:guest` 的数据变化。

点击 **Debug** 可进入内置调试器。常用快捷键：F7 进入、F8 跳过、Shift+F8 跳出、F9 继续。

## 界面语言

工作台支持 English 和简体中文。打开 **Settings → Tools → Lua Debugger**，在“界面语言”中选择语言；也可以点击工具窗口右上角的 **⋮ → Language** 快速切换。语言会立即应用到已打开的 Lua Debugger 面板，无需重启 IDEA。

## 执行模式

| 模式 | 读取 | 写入 | 适用场景 |
| --- | --- | --- | --- |
| 离线 · 空快照 | 本地空数据 | 本地内存 | 快速验证脚本逻辑 |
| Redis 快照 · 内存读写 | 执行前读取 Redis | 本地内存 | 安全复现线上数据 |
| 真实 Redis · 远程读写 | 每条命令读取 Redis | 立即写入 Redis | 开发环境联调 |

真实 Redis 模式会在执行前确认连接和 `KEYS`，只允许访问脚本声明的 Key。已完成的写入不会因停止、取消或报错而回滚，请优先使用独立的开发 Redis。

## 参数表单与配置

无需配置即可扫描包含 `KEYS`、`ARGV` 或 `redis.call` 的 UTF-8 Lua 文件。也可以通过注释提供标题、Key 和参数说明：

```lua
-- @title 购物车加购
-- KEYS[1] = cart:{customer}
-- ARGV[1] = item      商品编码
-- ARGV[2] = quantity  数量
local count = redis.call('HINCRBY', KEYS[1], ARGV[1], ARGV[2])
return count
```

需要自定义下拉选项、默认值或参数顺序时，在脚本目录放置 `lua-snapshot.json`。完整示例见 [examples/lua-snapshot.json](examples/lua-snapshot.json)。无法自动识别的脚本可以在 JSON 页面直接填写最终的 `KEYS` / `ARGV` 数组。

## 保存用例

使用 **另存** 和 **载入** 保存脚本路径及参数。用例可能包含业务 Key 和敏感参数，建议使用 `*.local.json` 并保存在本机，不要提交到代码仓库。Redis 密码由 IDEA Password Safe 管理。

## 从源码构建

已验证的构建基线为 Windows x64 和 IntelliJ IDEA 2025.3.1。构建脚本会使用你指定的 IDEA 安装目录及其 SDK，其他兼容范围内的 IDEA 版本也可以尝试：

```powershell
./build.ps1 -Idea 'C:\Tools\IntelliJ IDEA 2025.3'
```

脚本会编译插件、运行离线模拟器检查，并在 `dist` 生成 ZIP。可选参数：

- `-CheckDebug`：验证内置调试器
- `-CheckProfiles`：验证连接配置界面
- `-SampleProject <path>`：额外检查指定项目的脚本扫描

## 注意事项

- 仅调试可信 Lua 源码；调试器和 Lua 运行时不是安全沙箱。
- 真实 Redis 执行不是原子的，断点暂停期间其他客户端可能修改数据。
- 真实模式支持常用 String、Hash 和过期时间命令，不支持 EVAL、事务、Pub/Sub、服务器管理命令及 List / Set / ZSet。

更多操作步骤见[快速上手教程](docs/快速上手.md)。第三方许可文件见 [licenses](licenses)。
