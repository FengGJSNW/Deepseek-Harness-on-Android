# DSHA 开发路径

应用全名 **Deepseek Harness on Android**，简称 **DSHA**。Android 版本由 `app/build.gradle.kts` 定义，当前为 0.9.0 alpha 1 / 57。

## 接口兼容与回归

| 链路 | 首选与备用路径 | 失败时 |
| --- | --- | --- |
| Work 会话与历史 | 优先用 WebView 原生 Promise、数组、结构化克隆、UUID 和取消接口；仅为缺失的能力补兼容。UUID 仍由系统提供随机数。 | 缺少弱引用等必要能力时提示更新 WebView。 |
| 模型回复 | 从同一响应识别完整 JSON 或 SSE，接受保活行和分段工具参数。 | 不因响应格式重发 POST；截断或未完成的工具调用不能当成成功。 |
| Android 消息桥 | 为每个 WebView 实例分配独立的请求编号空间，脚本和桥接均就绪后才接受任务。 | 系统回收时可重建；渲染器崩溃时保留会话，旧回包不能写入新会话。 |
| 回复和终端排版 | 优先用原生字素分段、尺寸观察和字体通知。备用路径为本地 Unicode 分段、页面尺寸事件和已有字体。 | 缺少可选接口不应阻止整页显示。 |

升级上游后运行 npm run verify:web，重新生成随包分发的脚本。原生响应与引擎恢复测试分别在 CompletionResponseTest、WebViewRecoveryTest。模拟功能缺失、桌面浏览器和 Android 实机验证应分别记录。

## 分层与修改入口

| 层 | 入口 | 负责 | 不负责 |
|---|---|---|---|
| 界面 | `Composer.kt`、`WorkflowUi.kt`、`ConversationWorkspace.kt` | 选择下一次任务模式、展示计划/验证/文件改动 | 凭 UI 隐藏来判断权限 |
| 持久状态 | `AssistantState.kt`、`workflow/WorkPlan.kt` | 会话偏好、任务快照、计划修订、真实验证记录、重启恢复 | 把计划勾选当成通过验收 |
| 编排适配 | `web/harness.ts`、`web/team.ts`、`web/workflow.ts` | 提示词、上下文、工具目录、独立子 Agent | 直接访问 Android 文件或绕过原生检查 |
| 原生工具边界 | `AgentService.kt`、`workflow/WorkMode.kt` | 固定任务模式、授权、取消、身份和工具分发 | 由模型自行提升权限 |
| 组合文件工具 | `workflow/WorkspaceTools.kt`、`WorkspaceText.kt` | 有界搜索、项目规则发现、分页读取、精确修改 | 运行项目清单中的脚本 |
| 平台能力 | `harness/`、`runtime/`、`terminal/`、`sandbox/` | 工作副本、记忆、扩展、终端、Sandbox 后端 | 冒充通用 IDE 或系统级快照 |
| 上游运行时 | `upstream.lock.json`、`scripts/build-harness.mjs` | 固定原版 DeepSeekHarness，生成 WebView bundle | 混入未记录的上游源码补丁 |

工具调用路径：模型目录筛选 → 原生工作模式检查 → 当前任务/子 Agent 归属检查 → 用户能力及路径规则 → 原有终端/文件检查 → 后端 → 结果与持久记录。组合工具调用原有工具路径，不能自建旁路。只读文件操作仍检查能力、路径规则和 ASK/DENY；不为每个读取再次触发独立审查模型。执行、写入仍沿用原有审批流程。

## 工作模式与数据约定

- **执行**：按用户的访问权限探索、修改、验证。任务提交时固定模式；运行中切换只影响以后提交的任务。
- **规划**：只读探索，保存可继续的计划。执行命令、文件/记忆写入、插件调用、浏览器动作、子 Agent 和自动 Hook 都关闭。
- **审查**：同样只读，检查代码、差异、已有验证结果；报告位置、影响和证据。需要运行测试时另开执行任务。
- `workflow-policy.json` 是 JS 目录和 Kotlin 守卫共用的模式白名单。未知非空模式回退规划，旧数据缺少模式仍沿用执行。
- 计划最多 20 步、一个进行中步骤；依赖须存在且无环。更新必须匹配 `expected_revision`，并保持已完成依赖。主计划由主 Agent 更新，子 Agent 不能替换。
- “按此计划准备下一次任务”只切换模式并填空白草稿，保留已有草稿，不自动提交。
- 验证最多保留每任务最近 40 条，运行前记为进行中。成功要求命令确实启动、正常结束、退出码 0。停止或进程消失不会变成通过；输出链接到原生终端历史。退出码只证明该命令的结果，不能扩大验证范围。
- 工作区自动发现从根目录到目标文件祖先目录的 `AGENTS.md`，同目录缺失时回退 `CLAUDE.md`。初始根上下文每个 Agent 实例读取一次；规则修改或处理子目录时须重新读取。返回来源、完整文件哈希、截断和遗漏提示，不自动执行项目配置。
- 静态系统指令放在请求前缀；变化的记忆、终端、计划状态放在静态指令之后、会话历史之前，并且不写入事件历史。这样保留静态指令的缓存复用机会；并未保证整个历史命中或测得费用下降。

## 文本操作边界

`workspace_read` 默认保持原协议，可用 `start_line` / `line_count` 获取 1–400 行；返回的 SHA256 始终属于完整文件。`workspace_edit` 用完整文件哈希和 1–20 处唯一文本匹配准备修改，全部成功后只写一次；后端写入再检查版本。保留未修改内容的 BOM、CRLF、Unicode。Hook 不能改写已准备的精确编辑的目标、正文、版本或归属；发生冲突时在写入前拒绝，避免移除 CAS 或静默改换文件。

搜索为字面匹配，最多 160 文件、40 目录、6 层、100 条结果，跳过生成目录、常见凭证文件和超过 100KB 的文本。读取失败、列表截断、深度限制都明确标注，不能把零匹配当成整个项目不存在。项目上下文正文上限 24K 字符，规则单文件最多 12K；截断后应定向读取。

应用内文件操作串行检查版本；外部 SAF 文档提供器、其他进程或远端写入者没有统一事务锁。该机制可发现大多数过期修改，不宣称跨进程原子事务、通用 Git 回滚或 Android 系统回滚。已有工作副本的审阅/合并能力继续使用。

## 内置技能与长期记忆

- 内置任务技能放在 `assets/builtin-skills/`，目录只注入名称和简介；正文由 `skill_read` 按需读取。技能提供工作方法，不自带 Office/PDF 渲染引擎、不自动安装依赖、不增加工具权限。设置沿用技能列表管理启用、移除及手动恢复；用户同名包优先，禁用覆盖包不会偷偷回退到内置版本。
- `memory_context` 默认只发送全局、人格、项目记忆的短摘要、完整文件版本及相关检索片段，摘要与命中正文合计最多 4,000 字符；不再发送各文件的 `text` 全文。当前任务内也读取最新快照，避免本轮写入后继续使用旧缓存。
- `memory_search` 做有界关键词检索；`memory_read` 默认返回局部文本，可指定 `start_line` / `end_line` / `max_chars` / `offset`。仅明确 `for_update=true` 或 `full=true` 时返回完整原文，以便保留无关内容后合并写入；返回 SHA 始终对应完整文件，不能拿片段覆盖原文件。
- 稳定用户偏好放在全局 `memory.md`，项目事实放在项目 `workplace_memory.md`。`persona_memory.md` 是用户维护的人格设定，不是自动用户画像。长期记忆写入仍需模型调用 `memory_write`，并满足模式、能力、路径规则和完整文件 CAS；没有每轮强制调用模型的后台整理器。默认提示要求每轮判断是否存在值得保存的新事实，实际保存只以工具成功结果为准。自动会话摘要仅截取当前问题和末条回答，不等于长期记忆提炼；取消任务摘要与任务终态一致记为 `cancelled`。
- 默认系统提示的唯一源为 `assets/prompt-catalog.json`；用户保存的覆盖仍优先。修改默认提示或 `web/` 后，下次授权构建须重新生成 Harness bundle；源码检查、旧 bundle 测试和已有手机安装均不能当作新逻辑的运行验收。

## 准备与验证

需要 Node 24、Git、JDK 21、Android SDK 37.0、NDK 28.2.13676358、CMake 3.22.1。内置 FlClash 另外使用固定的 Flutter、Go、Rust 工具链，准备步骤见 [集成说明](../integrations/README.md)。`local.properties` 指向本机 SDK；Windows Gradle wrapper 也读取 `.gradle/config.properties` 的本机 JDK/缓存路径。

```sh
npm ci
node scripts/setup-upstream.mjs
pwsh scripts/setup-flclash.ps1
pwsh scripts/build-flclash.ps1
npm run verify:web
npm run verify
npm run verify:release
```

每次验证会先检查上游提交与干净状态，重建全部 Web 资源，再测试实际 bundle。完整验证执行 JVM 单元测试、Debug APK、Android 测试 APK 编译及 lint。发布验证另外生成 Release APK，并检查包名、版本与签名；使用原有本机签名文件，绝不生成替代密钥。无发布签名的环境使用 `verify`。

启动回归使用 [Robolectric](https://robolectric.org/getting-started/) 的 Android 35 环境，实际构造 `AgentService` 并检查绑定 Context 后的打包策略读取。测试 SDK 35/36 与 Robolectric 4.16.1 固定版本，通过 Gradle 缓存取得，测试进程使用离线依赖目录；这些依赖不进入应用 APK。Service 字段初始化不能触发 Context、资源或资产访问，即使中间属性用了 `lazy`，也要检查它是否被另一个字段提前求值。

报告写入 `qa/v版本数字/`，清单记录测试数量、lint、上游 pin、源码摘要、APK SHA256、签名检查及是否运行设备测试。失败会覆盖旧清单状态。报告目录不入 Git。GitHub Actions 使用同一入口、固定 Action commit、只读权限；不带签名秘密，不安装设备、不发布产物。

新增行为先写清楚触发条件、权限影响、失败与取消行为，再实现一条端到端路径，补关键回归并验证。修改 `web/` 后重建 bundle；修改 SVG 生成源后运行对应脚本。发布时更新版本、研究/变更说明、证据和交付路径，不能拿旧设备测试冒充新版本验收。

## 2026-11-17 源码阶段

本轮继续使用 0.8.5 / 35，按用户要求暂不编译、不安装。搜索已改为全屏模糊背景上的单条搜索框与下方候选项；旧的两阶段展开方案已被替代。当前记录见 [源码调整](UI-v085-nov17-refinements.md)。FlClash Dart/native 桥和 Harness 源码均有更新，下次获准构建时先重建 FlClash AAR 与 Harness bundle，再执行应用编译和回归；旧 APK、AAR 与旧测试结果不能用于验收本轮源码。发布包默认只包含 ARM64，可用 `-PdshaReleaseAbis=arm64-v8a,x86_64` 显式生成通用包。

## 后续路线

下一阶段应先补真实设备上的工作模式、项目规则与验证失败流程回归，再根据实际项目规模扩展索引和编辑能力。LSP、通用 diff/patch、多文件事务、Git checkpoint、独立权限隔离的并发执行，需要单独设计和验收。当前版本不引入云后台、自动提交、自动推送或通用系统撤销。

## 0.8.6 源码阶段

版本已升至 0.8.6.1 / 37。用户已授权编译、覆盖安装，并最终决定统一使用无镜像 APK。镜像以 Lite / Alpine 两个独立 ZIP 提供，由 Sandbox 管理页导入。功能、体积审计及验证记录见 [0.8.6 说明](RELEASE-v086-source.md)。制作可选镜像时运行 `node scripts/prepare-sandbox-bundle.mjs`，然后 `python scripts/package-sandbox-images.py --output <目录>`；普通 Android 构建无需准备镜像。


## 多模型协作

聊天显示、子 Agent 授权和能力工具目标都使用连接 ID 与模型 ID 定位。设置中修改接口地址或供应商会建立新的连接身份，用户需重新输入密钥并授权。同步只请求模型清单，显式能力测试使用本地样例。更改许可时，原生调度器会复核尚未启动的任务。普通模式可调用已绑定的具体能力，Ultra 延续当前任务的工作区、Sandbox 和工具权限。

旧版每个会话都会保存默认子模型 Flash。升级只将可确认的非默认选择迁移为对应可调用连接下的许可。首选密钥、保存的主模型和并发设置继续生效。原先关闭的生成能力保持关闭，旧工具只有唯一可确定的目标时才会绑定。

`ModelConnectionsTest` 验证调度、迁移和绑定。`CollaborationFlowTest` 通过模拟 HTTP 供应商运行真实 WebView 和原生执行链，检查图片附件、调用记录、子实例和故障。`ConnectionRestartTest` 可分两次使用 instrumentation 参数 `phase=seed` 和 `phase=check`，在两次运行之间停止应用进程以检验冷启动。


## 0.9.0-1 UI 修订

当前需求与接续记录保存在根目录 `开发待办0.9.0-1.md`，组件约定在 `docs/UI-COMPONENTS.md`。本轮构建复用工程内既有 FlClash 核心 AAR，使用 `-x :flclash-core:bindCore`；原生移植界面不等同于重编译完整 Flutter 组件。验证原始手机会话只使用该会话的私有副本，且必须与公开的合成截图分开；禁止将凭证或手机会话打包。
