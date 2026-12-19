# Lua Snapshot Debugger

> English documentation: [README.en.md](README.en.md). The latest verified plugin package is available in the [v0.2.10 Release](https://github.com/madeer/lua-debugger/releases/tag/v0.2.10).

在 IntelliJ IDEA 中调试 Redis Lua。打开脚本，填写自动生成的表单，预览 KEYS 和 ARGV，在原文件打断点，查看返回值与数据变化。

当前版本 0.2.10 为 Windows x64 预览版，目标兼容 IntelliJ IDEA 2024.2 至 2026.2（build 242–262，JBR 21 或更高版本）。0.2.9 的 Marketplace Plugin Verifier 已验证 2024.2.6 至 2026.2.7；构建和功能测试使用 IntelliJ IDEA 2025.3.1，分别验证 EmmyLua 1.4.23 和 1.4.26。插件依赖 EmmyLua 的调试 API，其他 EmmyLua 版本需单独验证。2026.3 暂不声明兼容，因为 EmmyLua 依赖尚未通过该版本验证。压缩包内提供 Lua 5.1、LuaSocket 和 lua-cjson。运行插件不依赖 Python、Docker、外部 Lua 或特定 Java 项目。

## 安装与第一次调试

1. 在 IDEA 的 **Settings → Plugins** 安装或启用 **EmmyLua**（插件 ID 为 `com.tang`）。
2. 选择齿轮菜单中的 **Install Plugin from Disk**，打开 `lua-snapshot-debugger-0.2.10.zip`，如提示则重启。
3. 在 IDEA 中直接打开仓库的 [examples](examples) 文件夹作为项目。在 [cart.lua](examples/cart.lua) 的 `local after = ...` 行打断点。右键选择 **Debug Redis Lua…**，也可以从 **View → Tool Windows → Lua Debugger** 打开。
4. 选择 **离线 · 空快照**。点击 **运行**，应看到结果 `[0,2]`，以及 `cart:guest` 的字段与 TTL 变化。点击 **Debug**，插件会跳过启动暂停及其源码展示，直到命中业务断点或执行结束。启动阶段的内部调用栈不显示。F7 进入函数，F8 执行到下一条语句，F9 继续。请同时只开一个 EmmyLua MobDebug 会话，默认端口为 8172。
5. 用 **另存** 保存参数，用 **载入** 打开用例。保存文件含用户填写的 Key 和参数，可能涉及敏感数据。建议用 `*.local.json` 命名并保存在本机。用例只包含脚本路径和参数，不含连接或密码。

## 为自己的项目配置表单

无需配置即可扫描带有 KEYS、ARGV 或 redis.call 的 UTF-8 Lua 文件。识别常量下标、简单局部变量赋值和以下格式的注释。

```lua
-- @title 购物车加购
-- KEYS[1] = cart:{customer}
-- ARGV[1] = item      商品编码
-- ARGV[2] = quantity  数量
local count = redis.call('HINCRBY', KEYS[1], ARGV[1], ARGV[2])
return count
```

同名占位符复用一个输入框。`{customer}` 会被替换为输入值，`{1}` 等纯数字槽位会原样保留。含花括号的字面 Key、变长参数或无法自动识别的脚本，可在 **KEYS / ARGV → 手动编辑 JSON** 直接填写最终数组。数组项都要加双引号，保留空字符串和长 ID。手动模式下切换脚本请先保存用例。

可以把 `lua-snapshot.json` 直接放在 Lua 脚本目录，省略 `root` 或设为 `"."`。目录名不限。下例中 `scripts` 下的路径写作 `balance.lua` 和 `lib/shared.lua`。编辑后保存文件并点击刷新。

```text
project/
└── scripts/
    ├── lua-snapshot.json
    ├── balance.lua
    └── lib/shared.lua
```

插件先检查项目的 `.idea/lua-snapshot.json`，再检查项目根目录的 `lua-snapshot.json`。如果都没有，则沿各个目录分支自动发现配置。每个分支使用从上到下遇到的第一份配置，不合并。兄弟目录可以独立配置，未配置的目录照常解析脚本注释。迁移时请移走优先级更高的旧配置。如果将文件放在应用资源目录，请确认构建是否会把它一并打包。

也可以把共享配置集中放在 Lua 根目录的 `config/lua-snapshot.json`。例如 `lua/config/lua-snapshot.json` 配合 `lua/quota/check.lua`，配置中的 `root` 设为 `"."`，脚本路径填写 `quota/check.lua`。这里的相对路径以 `lua` 目录为基准。同一目录同时存在直接配置与 `config` 子目录配置时，直接配置优先生效。

以下配置演示自定义模板、下拉框、默认值和金额转换，实际可运行的配置见 [示例](examples/lua-snapshot.json)。

```json
{
  "root": ".",
  "fields": {
    "account": {"label": "账号"},
    "amount": {"label": "金额（元）", "scale": 2, "default": "1.25"},
    "mode": {"options": {"1": "添加", "2": "扣减"}, "default": "1"}
  },
  "scripts": {
    "balance.lua": {
      "title": "余额调整",
      "keys": ["balance:{account}"],
      "argv": ["mode", "account", "amount"],
      "fields": {"account": {"hint": "业务账号"}}
    },
    "lib/shared.lua": {"hidden": true}
  }
}
```

- `root` 默认指配置文件所在目录，也可指向其子目录。`.idea` 私有配置仍以项目根目录为基准。`scripts` 中的脚本路径相对 `root`，使用正斜杠。可覆盖单个脚本的 keys、argv 或 fields。scale 表示十进制移位，输入 1.25、scale 为 2 时传入 125。
- 可将 default 配置为 `@time`、`@secondsToMidnight`、`@endOfDayMs`，按本地时区在执行前计算。动态参数请在 JSON 页核对。
- 最多扫描 500 个入口、22 层目录，跳过隐藏文件、符号链接和常见构建目录。支持静态 `require('lib.name')` 和 `require 'lib.name'`，按脚本所在目录逐层向上解析到脚本根目录，支持 init.lua。只加载目录内 Lua 源码，单文件上限 1 MiB，单次最多 64 个文件。

## 连接与隔离

选择 **添加**，填写名称、host:port、可选用户名和密码。支持单节点和 Cluster，可启用校验证书的 TLS。集群请列出所有主节点，使用逗号分隔。MOVED 返回 IP 时，允许匹配解析到相同 IP 且端口一致的配置域名，实际连接仍使用配置地址。未匹配到的目标节点会在错误中显示。只有配置内节点允许接收认证。密码由 IDEA Password Safe 管理。普通连接参数仅保存在 IDE 的本机选项中。

执行模式默认选择离线，每次打开面板会恢复离线。可选择以下三种模式。

| 模式 | 读取 | 写入 |
|---|---|---|
| 离线 · 空快照 | 本地空数据 | 本地内存 |
| Redis 快照 · 内存读写 | 执行前读取 Redis，执行期间读内存 | 本地内存 |
| 真实 Redis · 远程读写 | 每条命令读取真实 Redis | 立即写入真实 Redis |

快照模式建议使用只读账号。测试连接只验证认证及 PING。快照读取使用 RESP2 的 TYPE、GET、HLEN、HGETALL 和 PTTL。支持 UTF-8 String、Hash 和缺失的 Key，单次最多 32 个 Key，每个 Hash 最多 10000 个字段，单节点数据约 8 MiB。非集群使用 DB 0。

快照模式在执行脚本前关闭 Redis 连接，结果页展示内存数据差异，每次运行重新取快照。快照按 Key 依次读取，无法保证跨 Key 的一致性。

真实模式每次运行或 Debug 前展示连接和本次 KEYS，确认后才执行。Java 转发支持的 String、Hash 和过期时间命令，只允许访问本次 KEYS 声明的 Key。该模式需要账号具有相应写权限。Lua 通过本机通道逐条执行命令，结果页展示返回值、命令数量和日志。整段 Lua 没有 Redis EVAL 的原子性，断点暂停期间其他客户端可以修改数据。停止、取消、报错均不回滚已完成的写入。网络异常不重试，最后一条写命令的结果可能未知。建议连接独立的开发测试 Redis。

三种模式都通过本机回环连接和一次性令牌传递数据，不向 Lua 传入远程 Redis 密码。真实模式暂不提供 EVAL、事务、Pub/Sub、服务器管理命令以及 List、Set、ZSet 命令。

## 适用范围

- 仅调试可信源码。调试器、Lua 解释器和第三方原生模块不构成安全沙箱。不要在公共网络暴露调试端口。
- 本地支持 GET、SET（基本 EX/PX/NX/XX）、SETNX、INCR/DECR、INCRBY/DECRBY、HGET、HMGET、HSET、HMSET、HSETNX、HINCRBY、HDEL、HGETALL、HKEYS、HVALS、HEXISTS、HLEN、HSCAN、TYPE、DEL、EXISTS、TTL、PTTL、EXPIRE、PEXPIRE、EXPIREAT、PEXPIREAT、PERSIST 等常用形式。HSCAN 只返回一页，支持 * 和 ?。离线及快照模式的命令始终由本地模拟器处理。
- 离线及快照模式冻结 TTL，真实模式由 Redis 正常过期。数值限 Lua 双精度安全整数范围。返回值展示 Lua 原始结果。并发、事务、Redis 版本差异和复杂命令选项需使用独立测试环境验证。
- 普通运行等待结果 15 秒，Debug 等待首次连接 3 分钟。调试暂停过久或手动取消后请同时停止 IDEA 调试进程。Windows 路径含非本地代码页字符时可能受 Lua 5.1 限制。

## 从源码构建

构建和功能验证基线为 Windows x64、PowerShell 7、IntelliJ IDEA 2025.3.1 JBR 21，支持分别使用 EmmyLua 1.4.23 和 1.4.26 验证。发布包声明兼容 IntelliJ IDEA 2024.2–2026.2（build 242–262）；0.2.9 的 Marketplace Plugin Verifier 已检查该范围，0.2.10 尚未重新执行完整版本矩阵。EmmyLua 的目录应包含 lib 子目录。

```powershell
./build.ps1 -Idea 'C:\Tools\IntelliJ IDEA 2025.3' -Emmy 'C:\Tools\IntelliJ-EmmyLua'
```

脚本直接使用本机 SDK，自动编译、运行离线 Lua 与模拟 Redis 测试并生成 dist 下的 ZIP。可选 `-SampleProject` 额外检查指定本地项目的脚本发现和依赖解析，不读取 Redis。构建阶段不会打包示例、测试、本地工程或连接配置。

加上 `-CheckDebug` 可以在隔离的 IDEA 实例中用 EmmyLua 验证首次自动继续、业务断点、F8 和无断点执行。该测试使用离线示例，运行前请确保 MobDebug 默认端口 8172 空闲。

0.2.10 修复了 EmmyLua 1.4.26 在 Windows 上将反斜杠路径直接拼入 Lua 字符串，导致调试启动报 `cannot open C:Users...` 的问题。插件通过 IDEA 插件管理器获取 MobDebug 的实际路径，以 UTF-8 会话文件传给 Lua，不再依赖已被转义破坏的 `package.path`；会话关闭时清理该文件。构建时自动验证新旧路径格式及包含空格、单引号的模块文件路径。

加上 `-CheckProfiles` 可以在隔离的 IDEA 实例中验证 Redis 连接保存后的下拉框刷新、编辑、移除、空选项及执行模式保持，不访问 Redis。

原生模块来源为 [Lua 5.1.5](https://www.lua.org/ftp/)、[LuaSocket 3.1.0](https://github.com/lunarmodules/luasocket/tree/v3.1.0) 和 [OpenResty lua-cjson](https://github.com/openresty/lua-cjson/tree/2.1.0.14)。如需重建，请在 x64 MSVC Developer PowerShell 中运行 `./build-runtime.ps1`，会下载固定版本并校验 SHA-256。第三方许可见 [licenses](licenses)。EmmyLua 单独安装。
