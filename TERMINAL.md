# 0.8.0 当前终端

默认选择 **Sandbox**，运行 v86 WASM 内的真实 Linux；旧的内置虚拟文件终端仅兼容历史会话。此默认环境不需要 Shizuku 或 Android Root，Guest UID 0 不能代表已获取手机 Root。

在设置 → 运行环境中打开本地终端、选择 Light / Alpine、查看占用、重置和查看工作副本。Light 首次使用下载校验运行镜像及准备 Git/SSH/Python/Node 等工具；普通聊天不启动 VM。项目内共享包环境，任务分别修改自己的工作副本，文件通过 Review / Merge / Discard 合入项目。重置环境保留工作区、版本历史、记忆和指令。

本地终端支持真正的交互式 PTY、ANSI、UTF-8 / 中文 IME、Ctrl+C、窗口尺寸与退出状态；保存并关闭后应用工作副本，遇到冲突保留待处理改动。Agent 执行与本地 PTY 不同时抢用一个 Runtime。环境持久化与命令取消的边界见 [0.8.0 能力说明](qa/v080/BOUNDARIES.md)。

App User / Shizuku Shell / 受限 Root / 完整 Root 沿用独立的原生通道。新增 `terminal_elevate` 只为一次明确命令申请人工批准，执行后不会修改会话 Sandbox 档位。完全 Android Root 的 OS 权限无法与“App 配置不可写”硬隔离同时成立；默认 Sandbox 才是隔离选项。手机不支持 Root Shizuku 降权或受限 Root 命名空间时会拒绝执行，终端菜单仍可打开并切换。

下文是 0.4.0–0.7.3 原生档位与旧 JSON/TOML 命令审查的兼容说明。统一权限的 DENY 不会被完全访问跳过；对任意程序的文件细规则采用 fail-closed，不把旧字符串审查当成真正文件系统沙箱。最终验证见 [0.8.0 报告](qa/v080/TEST-REPORT.md)。

---

## 0.8.3.2：当前终端与审批

终端档位决定后端，执行权限决定是否审查。选中「完全 Root」并连接后，直接使用 `terminal_exec`；搭配「完全访问」时不进行静态命令检查或模型审批。所选后端的系统权限以及用户另行配置的权限规则仍然有效。`terminal_status` 返回当前档位、工作目录、已验证身份和实际执行权限。仅「受限访问」的 Sandbox 会话提供 `terminal_elevate`，且仍需单次人工批准。

审核针对本轮用户消息。对于明确的「继续」或「再试一次」，仅补充同一会话的近期用户要求，以理解前文。用户批准执行的记录显示已批准，拒绝和未启动仍单独标记。

# 对话终端与执行审批（0.7.3）

底栏终端图标用于选择或关闭运行环境。完整配置在「设置 → 权限 → 执行权限与工具 → 终端运行环境」。运行环境和执行权限是两套独立设置；每次提交任务冻结一份配置，后续编辑只用于新任务。

## 连接与身份诊断

选择特权档位会主动发起连接；Shizuku 授权通过后自动继续绑定，不用再点一次。设置分别显示授权等待、服务绑定、身份验证、连接成功、拒绝、断开等状态。只有远端服务报告并通过校验的实际 UID 才能进入执行阶段；选中一个档位不代表已经拥有权限。

Root 使用新建的 libsu Shell 发起 su 请求，并通过 `RootService.bindOrTask` 在该 Shell 中启动服务，不依赖可能缓存为非 Root 的全局 MainShell。仅恢复此前成功验证过的连接；拒绝授权后不会持续请求。系统回收或 Binder 断开后重新校验身份。

Shizuku 的服务端可以是 UID 0 或2000，但 Shell 档的实际执行器始终要求 UID 2000。Root 启动时，DSHA 通过独立子进程完成真实/有效/保存 UID/GID、附加组、SELinux、capabilities 和 no_new_privs 降权，启动后再校验；文件检查与命令都由 Shell 子进程完成。Root 服务只转发固定 RPC。需要 Shizuku 13 或更新版本；设备策略若阻止降权则拒绝连接，不将 UID 0 当成 Shell 执行。应用不会修改全局 Shizuku、Root 配置或系统策略。

「只读身份诊断」与 Agent 的 `terminal_status(probe=true)` 共用原生实现，只运行固定的 `id; pwd; uname -r; ls /proc/self/ns`，cwd 为 `/`。不会创建工作区、修改文件或策略，也不检查用户数据。默认 `terminal_status` 只读取连接和程序可用性；不执行该诊断命令。每次模型请求都会读取最新连接快照，旧会话里的连接报错不能当作当前状态。

返回内容包括请求应用 UID、服务 UID、远端执行 UID、SELinux、可用程序及连接错误码。`terminal_exec` 另有 `stage`、`executionStarted`、`verifiedUid`、`exitCode`：无退出码不能单独证明进程未启动，需要结合这些字段判断。已经启动的进程返回127表示程序不存在，126表示无法执行，与授权失败分开。

## 五档运行环境

| 档位 | 实现和边界 |
|---|---|
| 隔离工作区 | 用户选择的内置文件终端，不启动系统 Shell。虚拟 `/dev.deepseek.mobile/workplace/session_<UUID>` 映射到应用私有目录。只有本会话可写，其他会话文件只读；不公开密钥、策略和会话数据库。不跟随符号链接。 |
| 应用用户 | 真实 `/system/bin/sh`，本应用 UID。Android 自身控制其他应用私有目录及共享存储权限；不是额外的目录沙箱。 |
| Shizuku Shell | Shizuku UserService + Binder；需先启动服务并授权。ADB 启动时直接使用 UID 2000，Root 启动时先建立降权的 UID 2000 独立进程，再交给 Agent。 |
| 受限 Root | libsu RootService 获得 UID=0，然后在子进程建立私有挂载、PID、IPC、网络命名空间；工作区外挂载递归只读，私有 `/proc` 和 `/dev`，去除写入及管理能力、设置 no_new_privs，并用 seccomp 禁止挂载、命名空间逃逸、设备控制、外部 IPC/网络与再次提权。只允许当前工作区可写。缺少必要命名空间时预检拒绝；底层隔离步骤失败则退出126，不降级为完全 Root。 |
| 完全 Root | libsu RootService 的真实 UID=0。Magisk、SukiSU Ultra 等通过各自的 su 管理器授权；应用不代替管理器决定是否授予 Root。 |

普通手机无法建立真正的 `/dev.deepseek.mobile` 系统目录，第一档展示的是虚拟路径。它支持 `pwd cd ls cat echo printf mkdir touch cp mv rm head tail wc grep sort uniq date id true false`、管道、条件连接与文件重定向，不是 Bash/POSIX Shell 的完整替代品。真实系统程序请选择其他档位。每次调用是独立执行；请用工具的 `cwd` 参数明确指定后续调用目录。

应用 UID 工作区位于应用私有 `files/terminal/workplace/session_<UUID>`。Shell 工作区是 `/data/local/tmp/dev.deepseek.mobile-shell/session_<UUID>`，Root 工作区是 `/data/local/tmp/dev.deepseek.mobile/root/session_<UUID>`。使用工作区时，特权进程检查目录类型、实际路径与所有者并创建0700目录；显式 cwd 在工作区外的普通命令不会额外创建或 chmod 工作区。两种身份分开存储，避免相互抢占目录。

## 四种执行权限

| 模式 | 行为 |
|---|---|
| 完全禁止 | 仅聊天；模型看不到执行工具，原生层也拒绝执行。旧版只读模式迁移为此模式。 |
| 受限访问 | 静态解析与独立审查同时启用。硬禁止立即拒绝。敏感条目或审查员要求人工时，弹窗「拒绝 / 允许本次命令 / 允许类似命令」。 |
| 替我审批 | 同时启用两层审查。审查员必须明确允许；要求人工、无效响应、超时和接口失败都拒绝，不回退人工弹窗。硬禁止始终优先。 |
| 完全访问 | 跳过 JSON 命令检查和临时 Agent 审查，真实后端使用原始命令。所选环境本身的隔离、系统权限以及超时/输出上限仍然有效。 |

「允许类似命令」采用保守范围：当前应用进程中，相同会话、环境、策略摘要、cwd 及解析后完整命令。仅引号/空白的等价写法可以复用；增加参数、改变目标、切换目录/会话或修改策略均不能复用。每次仍重新运行硬规则和独立审查。设置中可一键撤销，应用重启也会清空。

## 配置文件

每个环境独立保存 `<level>.commands.json` 和 `<level>.reviewer.toml`，位于应用私有 `files/terminal-policies/`。应用内可编辑、复制、校验与恢复默认。错误配置不保存，未知字段不静默忽略。执行前按任务冻结的副本工作，不让 Agent 用终端修改自己的审查文件、会话数据库或密钥存储；完全访问模式由用户自行决定行为。

JSON 示例：

```json
{
  "version": 1,
  "timeout_seconds": 30,
  "output_bytes": 65536,
  "network": "sensitive",
  "commands": [{"name":"rm","effect":"sensitive","reason":"删除前确认"}],
  "paths": [{"path":"${workspace}/important","permissions":"rw","recursive":true,"effect":"deny","reason":"保护此目录"}],
  "arguments": [{"command":"rm","equals":"--no-preserve-root","effect":"deny","reason":"禁止此参数"}]
}
```

- `effect`：`allow`、`sensitive`、`deny`，所有命中取最严格结果；allow 不覆盖 deny。
- `permissions`：`r/w/x` 任意组合，文件和目录均可设置；`recursive=false` 仅匹配该路径。写入父目录也会检查受保护子路径，防止 `rm -rf /父目录` 绕过。
- 路径按 cwd 消解 `.`、`..`，支持 `${workspace}`。真实进程启动前用自己的实际 UID 再检查规则、真实路径及策略存储保护。
- 参数规则可选 `command`，使用 `equals` 或 `contains` 匹配字面参数。
- `network` 控制已建模联网命令（当前仅有限的 HTTPS curl GET/HEAD）。它不是全系统网络防火墙；受限 Root 另有内核网络隔离。
- 最长300秒、输出上限256KB；默认30秒/64KB。真实进程持续排空 stdout/stderr，限制保存量，每100ms更新聊天卡片。取消和超时终止进程组。

TOML 是**本应用定义的格式，不是 Codex 配置文件**：

```toml
[reviewer]
model = "inherit"
timeout_seconds = 30
[prompt]
system = '''审查命令是否符合用户任务。仅返回 JSON：
{"decision":"allow|deny|human","reason":"具体理由"}。'''
```

支持此文档中的表、字符串、整数、三单引号多行文本和整行注释；不是完整 TOML 语法实现。模型可选 inherit/deepseek-flash/deepseek-v4-pro。审查调用只有系统提示词与当前任务/操作两个消息，没有工具、主 Agent 历史或上一次审查上下文；不保存成普通会话。API Key 由原生请求层读取，不注入工具参数或 JavaScript。

## 命令分析的实用边界

支持明确 argv、引号、重定向、`; && || |`；审查后重新转义并生成实际命令，不把已检查的参数重新交给原始字符串展开。0.7.3 支持字面量 `sh -c '…'`、`su -c '…'`，递归检查内部完整脚本及路径，最多嵌套三层；嵌套不能绕过禁止目录、自身策略文件保护和敏感审批。审查模式下 `su -c` 仅可在已选择的 Root 档使用，不能从应用用户或 Shell 档借此提权。复合命令里的 cd 会使路径取决于执行结果，审查模式要求改用 cwd。

新增 `which 名称`、`command -v 名称` 和常用 `id` 选项。`ssh-keygen` 只建模明确的 ed25519 生成参数 `-t ed25519 -f 路径 -N 口令`（可加 `-C`、`-q`）以及有限的 `-y/-l -f` 读取；生成会检查私钥与 `.pub` 两个目标，默认属于敏感操作。拒绝未知插件和扩展参数。放行语法不代表系统已安装程序：DSHA 不附带 OpenSSH、nano，也没有交互式 PTY，不能把 Root 授权当作自动安装命令。`nano`、任意脚本文件、未知解释器、变量/命令替换、后台任务、未展开通配符及其他无法可靠建模的写法仍拒绝。完全访问继续按上表跳过审查。

JSON 是**命令预检规则**，不是任意程序的内核文件权限控制。应用用户、Shell 和完全 Root 档位沿用各自系统权限，不能把预检描述成强制目录沙箱；符号链接和并发文件变更仍有系统层面的检查/使用时间差。需要固定目录边界时使用内置隔离终端；需要 Root 只读边界时仅使用成功建立隔离的受限 Root。

## 实现入口与来源

- `terminal/CommandParser.kt`：有界命令语法、argv 和安全重建。
- `terminal/TerminalPolicy.kt`：JSON 校验、rwx/目录/命令/参数规则、授权指纹。
- `terminal/TerminalConfig.kt`：配置持久化、TOML 子集与审查提示词。
- `terminal/IsolatedTerminal.kt`：无外部执行能力的虚拟文件终端。
- `terminal/TerminalManager.kt`：双审查、人工审批、运行记录、超时取消。
- `terminal/ProcessWorker.kt`、`TerminalConnections.kt`、`ITerminalWorker.aidl`：真实进程及 App/Shizuku/libsu 连接。
- `terminal/TerminalConnectionState.kt`：可观察的连接阶段、实际身份与结构化错误。
- `terminal/ShellProcessBridge.kt`、`ShellWorkerMain.kt`：Root 启动的 Shizuku 只转发到降权 Shell 执行器；原生 fork/exec 入口位于 `terminal_guard.cpp`。
- `cpp/terminal_guard.cpp`：子进程、进程组、Root 隔离；不会修改宿主的挂载命名空间。
- `TerminalUi.kt`：聊天终端卡、环境与配置编辑器、审批弹窗。
- `TerminalConnectionUi.kt`：选择档位时发起连接，展示授权/UID、断开与固定只读诊断。
- `AgentService.kt` 与 `web/harness.ts`：独立 reviewer API 请求、原生能力检查、Harness terminal_exec 注册。

技术来源：[Shizuku API](https://github.com/RikkaApps/Shizuku-API)、[Shizuku 启动指南](https://shizuku.rikka.app/guide/setup/)、[libsu](https://github.com/topjohnwu/libsu)、[Magisk su](https://topjohnwu.github.io/Magisk/tools.html#su)、[SukiSU 应用配置](https://sukisu.org/guide/app-profile)、[Linux seccomp](https://docs.kernel.org/userspace-api/seccomp_filter.html)、[mount_setattr](https://man7.org/linux/man-pages/man2/mount_setattr.2.html)。0.7.3 实测及边界见 [验收报告](qa/v073/TEST-REPORT.md)，早期隔离实现记录见 `qa/terminal/TEST-REPORT.md`。
