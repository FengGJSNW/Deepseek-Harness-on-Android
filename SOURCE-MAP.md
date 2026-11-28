# 文件职责与修改入口

工程：仓库根目录。下面列出自有源码；图片、图标和生成文件按目录说明。

如果只想微调界面，先看 UiTuning.kt，再找到对应的 Compose 文件；看整体布局可从 FishApp.kt 顺着调用阅读。

内置 FlClash：`integrations/flclash.lock.json` 与 `flclash.patch` 固定完整原项目及适配；`integrations/android/` 将原 Android 服务和内核编入宿主。`DshaApplication.kt`、`proxy/FlClashRuntime.kt` 按需管理共用 Flutter 引擎和内部工具桥，`proxy/FlClashAgentPolicy.kt` 持久保存独立授权。侧边栏 FlClash 入口打开原 Flutter Activity，旧 Mihomo 配置由桥接迁移，原 Mihomo 页面已无入口。构建与许可见 [集成说明](integrations/README.md)。

会话仪表盘与 Personal Data 共用 `ConversationUsage.kt`。原生 `AgentService.measuredCompletion` 归属每次模型请求，按会话、本地日期、用途和模型累计；`ContextUsageButton.kt` 绘制同一套双环，`PersonalDataPanel.kt` 展示活动和排行。FlClash 仪表盘通过内置通道返回宿主侧栏。

内置提示词的默认文本在 `app/src/main/assets/prompt-catalog.json`，`BuiltinPrompts.kt` 管理用户覆盖项，`web/prompt-text.ts` 在请求时选取有效文本。终端审查沿用各档位的 TOML。

0.8.6.2 build 39 的「模型与连接」「Agent 行为」使用 `CredentialSettings.kt` 和 `SettingsScreen.kt`。`KeyStore.kt` 保存加密连接，`ModelConnections.kt` 管理每个连接下的模型、能力证据、显示偏好、子 Agent 授权及工具绑定。`AgentScheduler.kt` 按任务选择合格模型，`web/team.ts` 管理实例和排队，`AgentService.kt` 在启动及请求时复核实际连接。`ApiCompletion.kt`、`ProviderCompletion.kt`、`ApiTransport.kt` 和 `CapabilityProbe.kt` 负责供应商协议、媒体和手动能力测试。


0.8.5 组件与触感：`DshaSurfaces.kt` 统一表面层级、卡片、自绘按钮与连接式选项；`DshaRows.kt` 提供入口/选择行、图标按钮、分组与按压反馈；`DshaSwitch.kt`、`CleanSlider.kt` 绘制开关和防误触参数滑竿。`UiHaptics.kt` 负责原生触感和换挡限频；`ConversationLayout.kt` 的 `CenteredTitleRow` 处理不等宽操作区，聊天页通过 `centerTitle=false` 将标题放在左侧按钮右边；`FrostedGlass.kt` 的 `HeaderFade` 绘制顶栏渐变；`LiquidGlass.kt` 实现局部 GPU 玻璃与兼容表面。`MihomoDashboard.kt`、`MihomoNodeCard.kt` 提供真实流量卡片与节点操作，轮询生命周期在 `MihomoSettings.kt`。研究和验证见 [FlClash 源码研究](docs/UI-v085-FlClash.md)，组件回归见 `UiComponentTest.kt`、`DshaStyleTest.kt`，代理数据逻辑见 `ProxyUiLogicTest.kt`。

0.9.0 材质与设置背景：`GlassMaterial.kt` 定义独立透度/模糊度，`GlassAppearanceSettings.kt` 展示分段切换和原创照片；`HyperCeilerPalette.java`、`HyperCeilerClock.kt`、`HyperCeilerRenderer.kt`、`FluidSettingsBackground.kt` 与 `res/raw/hyperceiler_bg.agsl` 移植原背景逻辑，`SettingsPageLayout.kt` 将滚动量接到背景和渐变顶栏。`RoleCreatePage.kt` / `ConfiguredRole.kt` 管理同页配置选择与资料注册。设计、来源与许可见 [本轮记录](docs/LIQUID-GLASS-090.md)；可独立部署的 Python OneBot 转发器、TLS 示例和源码打包入口在 `integrations/onebot-relay/`。

玻璃交互修订：`GlassPress.kt` 处理绘制层弹性放大、阻尼跟随和回弹；`LiquidGlass.kt` 处理 dp 光学参数、先配置后创建 RenderEffect，以及位移/缩放下的背景坐标补偿；`FrostedGlass.kt` 的 ChatBackdrop 记录变更通知驱动局部采样刷新。`GlassLensTest.kt` 覆盖 Android 原生 RenderEffect 参数快照、动态折射和 600dpi；`GlassPressTest.kt` 覆盖真实滚动列表采样、静止不重绘、长按/取消/禁用及共享胶囊点击。

0.8.5 工作流程入口（Kotlin 路径相对 `app/src/main/java/dev/deepseek/mobile/`）：

| 文件                                                             | 职责                                                    |
| ---------------------------------------------------------------- | ------------------------------------------------------- |
| `WorkflowUi.kt`                                                  | 输入栏模式、右侧计划与验证、保留草稿的继续入口          |
| `workflow/WorkMode.kt`、`assets/workflow-policy.json`            | 模式解析、JS/Kotlin 共用工具白名单、原生拦截            |
| `workflow/WorkPlan.kt`、`WorkflowSnapshot.kt`                    | 计划修订与依赖检查、真实验证记录、重启状态              |
| `workflow/WorkspaceTools.kt`、`WorkspaceText.kt`                 | 规则发现、有界搜索、SHA256、分页、唯一文本替换          |
| `AgentService.kt`、`AssistantState.kt`                           | 原生接线、权限和子 Agent 归属、持久化与取消             |
| `web/workflow.ts`、`web/harness.ts`、`web/team.ts`               | 模式提示词、工具目录、启动上下文、委派限制              |
| `scripts/verify.mjs`、`.github/workflows/verify.yml`             | 统一验证、报告、版本/签名检查，CI 无安装无发布          |
| `docs/DEVELOPMENT.md`、`docs/RESEARCH-v085.md`                   | 架构与开发路径、研究依据和本期取舍                      |
| `EffortTrackShape.kt`                                            | 保持圆形端头，只将弧线与直线交点附近曲率从 0 过渡到 1/r |
| `ServiceStartupTest.kt`、`EffortTrackShapeTest.kt`（`src/test`） | Android Service 构造/绑定回归、局部圆弧曲率检查         |

0.8.0.1 UI 样式职责：

| 文件                 | 职责                                                             |
| -------------------- | ---------------------------------------------------------------- |
| `ReadingStyle.kt`    | Claude 阅读层配色、字距、原生 inline code 背景，保持真实文本选择 |
| `MarkdownTable.kt`   | 内容测量、短代码最低列宽、轻表头/横线/外框、对齐及横向滚动       |
| `Disclosure.kt`      | 通用展开/收起曲线、旋转箭头、思考折叠和执行状态文案              |
| `UI-REVIEW-v0801.md` | 按需求逐组件映射参考、实现及保留项                               |

0.8.0 新增模块（以下 Kotlin 路径相对 `app/src/main/java/dev/deepseek/mobile/`）：

| 文件                                                               | 职责                                                                        |
| ------------------------------------------------------------------ | --------------------------------------------------------------------------- |
| `harness/HarnessCoordinator.kt`                                    | App 私有配置与各 Manager 的装配入口；验证子 Agent 任务归属。                |
| `harness/PermissionManager.kt`                                     | 统一能力/作用域/Actor/资源决策；DENY 优先和绑定操作的一次授权。             |
| `harness/WorkspaceManager.kt`                                      | 项目/会话目录、隐藏版本、独立副本、合并日志、冲突与旧 home 迁移。           |
| `harness/ContextManager.kt`                                        | 用户只读工作指令、记忆摘要与搜索、跨会话上下文、持久提案。                  |
| `harness/ApprovalLedger.kt`                                        | 保存待决和已决授权；重启将 pending 标记 interrupted。                       |
| `harness/ExtensionStore.kt` / `ExtensionSecrets.kt`                | 用户维护的 Global/Project 扩展配置、能力批准、加密 Token 与无敏感输出审计。 |
| `harness/McpClient.kt`                                             | HTTPS JSON-RPC、SSE、协议兼容、限额、参数头与取消。                         |
| `harness/ExtensionManager.kt`                                      | MCP 调用授权、Hook 事件/修改/拒绝/上下文及隔离执行调度。                    |
| `runtime/RuntimeManager.kt`                                        | Scope 生命周期、模板/包、工作树导入导出、PTY 与 Reset/Delete/Storage。      |
| `runtime/LinuxVm.kt` / `RuntimeNetwork.kt`                         | 封装 WebView/Worker、受限桥、命令/PTY/状态、受权限控制的 TCP/DNS。          |
| `runtime/RuntimeArtifacts.kt`                                      | 固定源/长度/SHA-256 的 Linux、BIOS 与发行版获取。                           |
| `runtime/PackageManager.kt`                                        | 全局工具安装申请/审批/恢复；不接收任意安装脚本。                            |
| `FontSettings.kt` / `DshaFonts.kt` / `SystemFontCatalog.kt`        | 排版配置、真实 variable font/fallback、ROM 已安装字面枚举。                 |
| `TypographySettings.kt` / `CleanSlider.kt`                         | 字体面板与自绘圆形滑块。                                                    |
| `MathDocument.kt` / `MathMessage.kt` / `CodeHighlight.kt`          | 转义 Markdown 与 TeX、受限本地公式视图、只读代码着色。                      |
| `LocalDocumentClient.kt`                                           | 公式/终端只读取精确白名单资源，拒绝 file/content/外网。                     |
| `LocalTerminalUi.kt` / `RuntimeSettings.kt`                        | 本地终端、进程退出提示、环境/空间/重置、工作副本审阅。                      |
| `ExtensionSettings.kt` / `HarnessDataSettings.kt`                  | 扩展/能力配置、工具安装申请、记忆提案、授权历史。                           |
| `web/linux-*.js`、`web/console.*`、`web/math.*`、`web/shape.js`    | VM 控制、xterm、KaTeX 与自绘卡片几何的源文件。                              |
| `runtime/guest/dsha-guest.c`                                       | 仅在虚拟 Linux 内运行的 fork/PTY/信号代理。                                 |
| `scripts/build-{linux,console,math}.mjs`、`scripts/build-guest.py` | 可复现生成资源；`assets/` 中对应文件不应手动改。                            |

0.7.3 终端连接入口（Kotlin 路径相对 `app/src/main/java/dev/deepseek/mobile/`）：

| 文件                                                    | 职责                                                                                      |
| ------------------------------------------------------- | ----------------------------------------------------------------------------------------- |
| `terminal/TerminalConnections.kt`                       | Shizuku 权限回调、UserService、libsu 新建 Root Shell、身份校验、Binder 断开与已授权重连。 |
| `terminal/TerminalConnectionState.kt`                   | 连接阶段、实际 UID、服务 UID、PID、SELinux、错误码与 JSON 快照。                          |
| `TerminalConnectionUi.kt`                               | 档位选择触发授权、连接状态、手动断开与只读身份诊断。                                      |
| `terminal/ShellProcessBridge.kt` / `ShellWorkerMain.kt` | Root Shizuku 的固定 RPC 转发与独立 UID 2000 执行器；JVM 启动前降权在 C++ 实现。           |
| `WhaleBubbleText.kt`                                    | 气泡正文蓝与变量范围，余额等变量绿色、消耗红色、变量800字重。                             |
| `terminal/TerminalManager.kt`                           | 连接 → 命令审查 → Agent 审查 → 人工审批 → 执行；固定状态诊断及带启动状态的运行记录。      |
| `terminal/ProcessWorker.kt`                             | 在实际 UID 下启动进程、检查真实路径、固定只读诊断、程序存在性与输出。                     |
| `terminal/TerminalPolicy.kt`                            | 命令建模，字面 sh/su 子命令递归检查和受限的 ed25519 参数分析。                            |
| `web/harness.ts` / `AgentService.kt`                    | 每轮注入最新连接快照、注册 `terminal_status` / `terminal_exec` 并执行原生权限检查。       |

设备验收：`ShizukuHandshakeTest.kt` 验证首次授权回调，`TerminalConnectionUiTest.kt` 验证选择档位与实际 UID 显示，`LiveTerminalPrivilegeTest.kt` 验证真实模型的 Shell 工具调用。`PrivilegedRootReadOnlyTest.kt` 必须显式 opt-in，只用于私人手机的固定只读身份检查；不要把整套 Instrumentation 自动运行到私人手机。`TerminalPrivilegeTest.kt` 是模拟器上的命令边界回归。

0.6.0 新入口（下表文件均位于 `app/src/main/java/dev/deepseek/mobile/`）：

| 文件                            | 职责                                                                               |
| ------------------------------- | ---------------------------------------------------------------------------------- |
| ProjectModels.kt / ProjectUi.kt | 项目模型、新建、重命名、移入会话和删除项目；删除项目保留会话和记忆归档。           |
| MemoryStore.kt                  | 有界 Markdown、原子保存、全局/项目隔离与 SHA256 乐观锁。                           |
| MemoryUi.kt                     | 手动记忆编辑器，以及 Agent 写入前的内容对比审批。                                  |
| AttachmentStore.kt              | 用户导入及 Agent 发布的原始文件副本、名称/MIME/大小元数据。                        |
| AttachmentDocuments.kt          | 只读 Android DocumentsProvider，使外部文件管理器浏览会话附件；不公开任意本地路径。 |
| DocumentText.kt                 | UTF-8 和 OOXML 的有界本地文本提取，不运行宏或远程资源。                            |
| FilePreview.kt                  | 会话文件卡片、图片缩放/PDF分页/文档内容预览及右上角文件操作。                      |
| ToolbarPopover.kt               | 底栏按钮上方的紧凑弹出卡片及屏幕/键盘边界定位。                                    |
| IslandShadow.kt                 | 聊天岛的柔和外阴影，独立于设备原生阴影实现。                                       |
| ContinuousShape.kt              | iOS风格60%平滑圆角，滑竿圆形端帽除外；许可及出处随 assets 保存。                   |
| OfficialChatScreen.kt           | 原生官方会话区与输入框；账户页面使用中心卡片和稳定 FrameLayout 焦点容器。          |

`web/harness.ts` 列出模型工具并在每次请求注入新鲜共享记忆和附件内容；`AgentService.kt` 冻结任务的项目/权限、执行工具与审批。不要在界面文件中直接绕过这些入口写记忆。

## 界面

以下文件都在 app/src/main/java/dev/deepseek/mobile/：

| 文件                                                                                                          | 职责                                                                              |
| ------------------------------------------------------------------------------------------------------------- | --------------------------------------------------------------------------------- |
| [FishApp.kt](app/src/main/java/dev/deepseek/mobile/FishApp.kt)                       | 界面总入口，设置主题，切换聊天页/设置页，承载推开式会话卡片、侧栏与居中权限说明。 |
| [ConversationScreen.kt](app/src/main/java/dev/deepseek/mobile/ConversationScreen.kt) | 聊天页骨架：首页提示、消息列表、任务状态、输入框和鲸鲸落点。                      |
| [ConversationLayout.kt](app/src/main/java/dev/deepseek/mobile/ConversationLayout.kt) | 同一轮测量定位内容、输入框和鲸鲸，避免键盘动画逐帧回写高度到组合状态。            |
| [ChatMessage.kt](app/src/main/java/dev/deepseek/mobile/ChatMessage.kt)               | 单条聊天消息、基础 Markdown 渲染和本地附件图片。                                  |
| [SessionDrawer.kt](app/src/main/java/dev/deepseek/mobile/SessionDrawer.kt)           | 左侧会话列表与「更多」菜单。DrawerSessionDrag.kt 处理长按排序、拖入项目及边缘滚动，AssistantState.kt 保存分组和位置。 |
| [Composer.kt](app/src/main/java/dev/deepseek/mobile/Composer.kt)                     | 磨砂聊天岛与底栏：回形针、彩色权限、终端角标、模型/强度、发送/停止。              |
| [ComposerDialogs.kt](app/src/main/java/dev/deepseek/mobile/ComposerDialogs.kt)       | 底栏附件、权限、终端档位的按钮上方选项岛；配置编辑位于设置。                      |
| [ReasoningControl.kt](app/src/main/java/dev/deepseek/mobile/ReasoningControl.kt)     | 主/子智能体模型卡片；Low/High/Max 与 Ultra 编排模式，旧 Medium 迁移。             |
| [EffortRail.kt](app/src/main/java/dev/deepseek/mobile/EffortRail.kt)                 | 连续跟手轨道，松手弹簧吸附；共享星尘时钟、键盘和无障碍操作。                      |
| [EffortVisuals.kt](app/src/main/java/dev/deepseek/mobile/EffortVisuals.kt)           | 原版滑杆的sRGB颜色插值、能量/速度曲线、32位粒子哈希与22颗星的固定参数。           |
| [ApprovalCard.kt](app/src/main/java/dev/deepseek/mobile/ApprovalCard.kt)             | 当前执行需要用户确认或回复的卡片；已移除任务中心。                                |
| [SettingsScreen.kt](app/src/main/java/dev/deepseek/mobile/SettingsScreen.kt)         | 设置界面：密钥输入、连接测试、权限入口、悬浮球、主题和关于。                      |
| [UiTuning.kt](app/src/main/java/dev/deepseek/mobile/UiTuning.kt)                     | 常用尺寸参数：输入框圆角/边距、宠物大小/内收/压边、推理滑杆尺寸。                 |
| [WhaleDesign.kt](app/src/main/java/dev/deepseek/mobile/WhaleDesign.kt)               | 共享颜色、圆形头像、自绘开关/单选、搜索框、面板和装饰。                           |
| [UiComponents.kt](app/src/main/java/dev/deepseek/mobile/UiComponents.kt)             | 页面间复用的小按钮、入口行和任务状态名称。                                        |
| [AppIcons.kt](app/src/main/java/dev/deepseek/mobile/AppIcons.kt)                     | 50个手绘矢量图标的 Compose 版本；由图标脚本生成。                                 |
| [TerminalUi.kt](app/src/main/java/dev/deepseek/mobile/TerminalUi.kt)                 | 聊天终端卡片、环境选择、JSON/TOML编辑与导入导出、人工审批弹窗。                   |

终端执行、解析、配置、Binder与Root隔离按职责放在 `app/src/main/java/dev/deepseek/mobile/terminal/`，原生进程与隔离在 `app/src/main/cpp/terminal_guard.cpp`。每个文件的职责、配置schema和边界见 [TERMINAL.md](TERMINAL.md)。

新增界面基础：

| 文件                                                          | 职责                                                                                               |
| ------------------------------------------------------------- | -------------------------------------------------------------------------------------------------- |
| `app/src/main/java/dev/deepseek/mobile/ContinuousShape.kt`    | 两段三次贝塞尔连续圆角；直边接点 G2、中间接点 C2，兼容 Material Shapes。                           |
| `app/src/main/java/dev/deepseek/mobile/ContinuousDrawable.kt` | 原生悬浮球使用同一连续轮廓的 Drawable 适配器。                                                     |
| `app/src/main/java/dev/deepseek/mobile/FrostedGlass.kt`       | GPU 录制消息背景；复用渲染层、高斯滤镜与分级边缘遮罩，不截屏、不读回位图。                         |
| `app/src/main/java/dev/deepseek/mobile/OfficialChatScreen.kt` | 原生官方 Chat 消息、输入与账户卡片；隔离 WebView 的 DOM 读取与导航由 OfficialChatNavigation 管理。 |
| `app/src/main/java/dev/deepseek/mobile/CredentialSettings.kt` | 密钥名称列表、详情和添加，界面仅拿脱敏元数据。                                                     |

## 鲸鲸互动

| 文件                                                                                                    | 职责                                                                       |
| ------------------------------------------------------------------------------------------------------- | -------------------------------------------------------------------------- |
| [WhalePet.kt](app/src/main/java/dev/deepseek/mobile/WhalePet.kt)               | 人物绘制、按压回弹/呼吸/星光、方向翻转、文字和余额气泡。                   |
| [WhaleDock.kt](app/src/main/java/dev/deepseek/mobile/WhaleDock.kt)             | 身体沿聊天框上沿的移动范围、跟手拖动、气泡换边与边界约束。                 |
| [WhaleMotion.kt](app/src/main/java/dev/deepseek/mobile/WhaleMotion.kt)         | 空闲30秒后水平巡游与果冻压缩回弹、输入重置、归位动画、生命周期与任务暂停。 |
| [WhaleCompanion.kt](app/src/main/java/dev/deepseek/mobile/WhaleCompanion.kt)   | 根据任务、模型、推理、草稿等状态选择台词和表情；处理换 Flash 等互动。      |
| [WhaleSounds.kt](app/src/main/java/dev/deepseek/mobile/WhaleSounds.kt)         | 加载原版按下/松开音效，管理播放时序、音效开关与系统静音。                  |
| [JingStickers.kt](app/src/main/java/dev/deepseek/mobile/JingStickers.kt)       | 小窝贴纸目录：图片、标题、对应心情和回应文字。                             |
| [FloatingControl.kt](app/src/main/java/dev/deepseek/mobile/FloatingControl.kt) | 系统悬浮球及控制菜单，处理拖动、点击和长按中断。                           |
| [WhaleWidget.kt](app/src/main/java/dev/deepseek/mobile/WhaleWidget.kt)         | Android 桌面小组件，更新任务状态/余额并接收中断操作。                      |

## Android 与 Agent

| 文件                                                                                                          | 职责                                                                              |
| ------------------------------------------------------------------------------------------------------------- | --------------------------------------------------------------------------------- |
| [MainActivity.kt](app/src/main/java/dev/deepseek/mobile/MainActivity.kt)             | Android 启动入口，挂载 Compose，处理图片/文件/目录选择和权限跳转。                |
| [AssistantState.kt](app/src/main/java/dev/deepseek/mobile/AssistantState.kt)         | 会话、消息、任务的数据结构，以及界面可观察状态和本机记录读写。                    |
| [AgentService.kt](app/src/main/java/dev/deepseek/mobile/AgentService.kt)             | 运行服务，管理任务队列、通知、API 网络请求、JS桥接、工具授权、附件和工作区。      |
| [PhoneAccessibility.kt](app/src/main/java/dev/deepseek/mobile/PhoneAccessibility.kt) | 真正读取手机界面、截图、点击、输入、滑动及系统导航；执行密码/安全窗口等限制。     |
| [KeyStore.kt](app/src/main/java/dev/deepseek/mobile/KeyStore.kt)                     | 多密钥 AES-GCM 存储、旧密钥迁移、选择、删除及脱敏元数据。                         |
| [web/harness.ts](web/harness.ts)                                                     | 连接固定版本的官方 Harness，注册手机工具、适配 DeepSeek 消息/推理选项与流式回复。 |
| [web/polyfills.ts](web/polyfills.ts)                                                 | 给旧版 WebView 补充资源释放符号。                                                 |
| [assets/app.js](app/src/main/assets/app.js)                                          | JavaScript 与 Android 的请求/返回桥接，启动/停止任务、恢复/保存 Harness 会话。    |
| [assets/index.html](app/src/main/assets/index.html)                                  | 加载 JS 运行时的内部页面；用户看到的界面由 Compose 绘制。                         |
| app/src/main/assets/harness.js                                                                                | npm run build 生成的运行包，包含上游代码；修改 web/ 后重新生成。                  |

## 预览、测试与配套软件

| 文件                                                                                                                      | 职责                                                         |
| ------------------------------------------------------------------------------------------------------------------------- | ------------------------------------------------------------ |
| [ComponentPreviews.kt](app/src/debug/java/dev/deepseek/mobile/ComponentPreviews.kt)              | Android Studio 的 Max、Ultra、输入框/鲸鲸衔接和大字体预览。  |
| ComposeUiTest.kt                                                                                                          | 页面交互、会话、草稿、宠物小窝等界面回归。                   |
| DesignLayoutTest.kt                                                                                                       | 窄屏/大字体、底栏尺寸、确认按钮避让和键盘布局。              |
| ReasoningCompanionTest.kt                                                                                                 | 模型/推理浮层、滑杆、宠物余额气泡、换 Flash 和音效开关。     |
| ControlSurfaceTest.kt                                                                                                     | 通知、系统悬浮球、桌面组件和原生权限控制。                   |
| TaskQueueTest.kt                                                                                                          | 多会话与任务排队行为。                                       |
| MobileIntegrationTest.kt                                                                                                  | 无障碍动作、截图、密码保护和 Harness 手机操控闭环。          |
| tests/harness.test.mjs                                                                                                    | 无密钥的 JS 核心回归，包含会话、工具消息和推理选项映射。     |
| [ControlLabActivity.kt](control-lab/src/main/java/dev/deepseek/mobile/lab/ControlLabActivity.kt) | 独立“手机操控实验室”：点击、长按、输入、滚动、方向滑动测试。 |

Android 测试文件位于 app/src/androidTest/java/dev/deepseek/mobile/。

## 资源与配置

| 路径                                                             | 职责                                                                         |
| ---------------------------------------------------------------- | ---------------------------------------------------------------------------- |
| app/src/main/AndroidManifest.xml                                 | 声明 Activity、运行服务、无障碍服务、小组件及系统权限。                      |
| app/src/main/res/xml/accessibility_service.xml                   | 无障碍服务可使用的能力与说明。                                               |
| app/src/main/res/layout/whale_widget.xml                         | 桌面小组件的布局。                                                           |
| app/src/main/res/xml/whale_widget.xml                            | 小组件尺寸和刷新等系统配置。                                                 |
| app/src/main/res/values/strings.xml、whale_theme.xml             | 资源文字与 Android 窗口主题。                                                |
| app/src/main/res/drawable/、mipmap-anydpi-v26/                   | 自有通知/启动图标和小组件背景。                                              |
| app/src/main/res/drawable-nodpi/                                 | 哦鲸鲸原图、扩边图、贴纸和动作资源；expanded 图用于桌宠，原图用于头像。      |
| app/src/main/res/raw/                                            | 原版按下/松开音效。                                                          |
| app/src/main/assets/icons/                                       | 手绘 SVG 源文件，与 AppIcons.kt 路径一致。                                   |
| assets 中的 SOURCE/PROVENANCE/OUTPAINT/COMPANION 文件            | 记录人物、贴纸、音效的来源、哈希、许可和扩图提示词；CHIBI 为旧素材历史记录。 |
| build.gradle.kts                                                 | 根插件版本与 IDE 索引排除目录。                                              |
| app/build.gradle.kts                                             | 主软件依赖、SDK、版本、Compose、测试与签名配置。                             |
| control-lab/build.gradle.kts                                     | 独立测试软件的构建配置。                                                     |
| settings.gradle.kts                                              | 模块列表和依赖仓库。                                                         |
| gradle.properties、gradle/wrapper/                               | Gradle 参数及固定的 Gradle 版本。                                            |
| package.json、package-lock.json                                  | JS 构建/测试/格式化命令与固定依赖。                                          |
| upstream.lock.json、build-inputs.json                            | 官方 Harness 固定提交及实际参与打包的源文件清单。                            |
| .editorconfig、.prettierrc.json、.prettierignore、pyproject.toml | 缩进、行宽、格式化规则和忽略目录。                                           |
| local.properties、.gradle/、.idea/                               | 本机 SDK/IDE 配置；缓存和机器私有配置不随源码导出。                          |

## 开发脚本

| 文件                                 | 职责                                                             |
| ------------------------------------ | ---------------------------------------------------------------- |
| build.ps1                            | 用本机 JDK21、E盘SDK/缓存执行 Gradle。                           |
| scripts/format-code.ps1              | 统一格式；加 -Check 只检查。工具缓存留在 E盘 .tmp。              |
| scripts/draw-ui-icons.py             | 维护手绘路径，生成 SVG 和已排版的 AppIcons.kt。                  |
| scripts/audit-design-assets.py       | 核对图标一致性、素材哈希和来源，检查系统图标引用。               |
| scripts/build-harness.mjs            | 打包 JS 运行时并记录上游输入。                                   |
| scripts/browser-node.ts              | 为浏览器内核提供少量 Node API 替代。                             |
| scripts/setup-upstream.ps1           | 获取/校验固定的官方 Harness 提交。                               |
| scripts/configure-android-studio.ps1 | 设置工程 Gradle JDK，并可用 E盘开发配置打开 IDE。                |
| scripts/cache-gradle-sources.py      | 核验并缓存 Gradle 源码，避免 IDE 同步下载超时。                  |
| scripts/start-test-emulator.ps1      | 启动 E盘已有模拟器，不创建 C盘虚拟机。                           |
| scripts/review-v034.py               | 在指定模拟器运行当前界面验收，含 --compact 大字体模式。          |
| scripts/test-device.py               | 核心手机操控集成测试；涉及测试账号的步骤按脚本既定流程执行。     |
| scripts/create-signing-key.ps1       | 创建本机发布签名，仅保存在 .android/。                           |
| scripts/package-delivery.py          | 按允许列表导出源码，排除缓存/签名/私有文件并核对密钥模式。       |
| scripts/finalize-v034.py             | 汇总当前发布验证、校验签名/版本并保存 APK/源码交付。             |
| scripts/history/                     | 早期布局改写、0.3.3验收/发布脚本的只读历史文本，不用于当前开发。 |

其他目录：upstream/ 是固定的官方源码；qa/ 是验证记录；dist/ 是保存的APK/源码包；node_modules/、.tmp/、.android/、.gradle/ 是依赖、工具缓存和本机开发数据。

## 0.7.0 新增职责

- `web/team.ts`：独立子智能体生命周期、并发上限、父子消息与取消。
- `web/harness.ts`：官方内核适配，完整事件快照、浏览器与代理工具。
- `CompletionStream.kt`：真实 SSE 合并与工具参数分片。
- `AgentTimeline.kt` / `TeamUi.kt`：交错时间线、工具组、流式思考、子智能体导航。
- `CenterIsland.kt`：中心卡片与叠层动画。
- `ExperienceSettings.kt` / `BubbleSettings.kt`：偏好持久化、文案变量、条件与表情包。
- `AgentBrowser.kt` / `BrowserUi.kt`：无原生网页桥接的 WebView 与受控 DOM 工具。
- `ChangeTracker.kt` / `ChangesUi.kt`：任务前后文件指纹与逐行差异。
- `PhaseSevenTest.kt` / `LivePhaseSevenTest.kt`：设备界面、路径、浏览器和真实 API 验收。

## 0.7.1 新入口

| 文件                                      | 职责                                                                          |
| ----------------------------------------- | ----------------------------------------------------------------------------- |
| OfficialChatNavigation.kt                 | 独立官方 WebView 生命周期、变化合并读取、同源导航与发送；不读取鉴权存储。     |
| OfficialChatDom.kt                        | Edge 中观察到的 DOM 选择器、结构化数据解析、textarea原生setter/发送按钮检查。 |
| web/team.ts                               | Ultra主智能体派生限制，独立子模型/强度、上下文、结果收集、生命周期。          |
| TeamUi.kt                                 | 子智能体列表/详情，显示实际配置；按执行ID匹配并行工具结果。                   |
| AgentBrowser.kt                           | browser_source 读取分页渲染后HTML，沿用标签归属检查。                         |
| AssistantState.kt                         | 子智能体配置持久化和任务快照；后台串行、合并待写AtomicFile。                  |
| PhaseEightTest.kt / LivePhaseEightTest.kt | 0.7.1 UI/DOM回归与授权真实API浏览器/三智能体验收。                            |

### 0.7.2 原生认证

| 文件                      | 职责                                                                 |
| ------------------------- | -------------------------------------------------------------------- |
| OfficialLoginIsland.kt    | 原生验证码/密码表单、协议和安全验证卡片；不展示网页登录输入框。      |
| OfficialAuthDom.kt        | 官方公开登录表单映射，只返回状态，不返回输入值或凭据。               |
| OfficialChatNavigation.kt | 成功后切换、取消保留 Work、过期回调隔离、官方域退出登录清理。        |
| PhaseNineTest.kt          | 发送缺钥 Toast、认证成功/失败/取消、退出范围、紧凑模型岛与层叠回归。 |
| LivePhaseNineTest.kt      | 使用临时授权密钥实际点击发送，验证 UI 状态过期时不打开设置。         |
| MarkdownDocument.kt       | CommonMark/GFM 节点、链接校验、不可变渲染数据与有界解析缓存。        |
| MarkdownText.kt           | 原生正文/代码/表格/图片渲染和代码复制。                              |
| UiMotion.kt               | 过渡旧层触摸/语义隔离，仍允许绘制。                                  |
| MarkdownMotionTest.kt     | Markdown 语义与交互、设置层级、Low 像素、中心岛底部投影检查。        |

| TypographySettings.kt | 独立字号/行距滑轨及同一 Markdown 渲染器的实时预览。 |
| TaskNavigator.kt | 会话内任务轨道、短预览、点击/拖动跳转；不改执行队列。 |
| ConversationRefinementTest.kt | 任务归属持久化、完成折叠、排版预览、任务跳转与切换保持侧栏。 |
| OfficialChatControlsTest.kt | 新版官方消息类名、异步发送确认、模式映射、附件字节与发送回末尾。 |
| GlassMotionTest.kt | Gaussian 外围采样和透明/模糊/清晰三阶段 GPU 像素检查。 |
| BackupSnapshot.kt | 冻结引用快照，避免递归打包未引用的历史内部备份。 |

| ConversationScroll.kt | 显式发送定位长消息末尾；流式追加只滚增量，不回跳首行。 |


0.8.5 液态控件修订（实现与参照见 `docs/UI-v085-liquid-menus.md`）：

| Kotlin 文件 | 职责 |
|---|---|
| `LiquidMenu.kt` / `ToolbarPopover.kt` | 从控件位置展开的液态菜单、退场、边界约束与保留输入焦点。 |
| `DrawerSearchHeader.kt` / `DrawerSearchOverlay.kt` | 侧栏圆形搜索入口与全屏模糊搜索层；输入条单阶段展开，候选项位于下方。 |
| `GroupedSettings.kt` | 选项分组卡片与按文字位置内缩的分割线。 |
| `PrismTypography.kt` | FlClash 的 Android 字号层级；不覆盖聊天正文和代码字族。 |


0.8.5 统一搜索：`DrawerSearchHeader.kt` 提供圆形入口与窗口锚点；`DrawerSearchOverlay.kt` 在 `FishApp.kt` 上层显示横向展开的搜索条、关闭按钮和候选项，背景整体模糊且侧栏保持原位；`DrawerSearchIndex.kt` 在后台索引当前模式的会话、项目及本地附件；`DrawerSearchResults.kt` 提供结果导航；`SearchIcons.kt` 用原生矢量路径绘制类别图标。最新方案取代二次展开卡片，见 `docs/UI-v085-nov17-refinements.md`；图片索引及纯附件发送行为见 `docs/UI-v085-search.md`。

图片识别检索：`web/image-index.ts` 在图片发送任务中并行识别可见内容与文字，取消跟随任务；`ImageRecognitionStore.kt` 校验图片与任务归属及 SHA256，持久保存应用私有搜索索引。`AgentService.kt` 提供内部缓存桥并独立累计识别用量，`DrawerSearchIndex.kt` 观察缓存版本更新候选项。

侧栏布局：`SessionDrawer.kt` 将新对话与液态玻璃齿轮设置固定在底部，FlClash 与其下方的 Sandbox 直接打开；原工具箱入口合并进 `SettingsScreen.kt` 的工具与环境分组。`scripts/draw-ui-icons.py` 生成新的八齿设置图标。

功能菜单玻璃：`GlassWindowContent.kt` 按 Activity、Dialog、父菜单的绘制顺序提供窗口图层，保持采样节点稳定，避免弹层开关时销毁或重新插入绘制层；下层窗口绘制时通知玻璃重采样，包括仅在子图层移动的鲸鲸。`LiquidGlass.kt` 负责局部 GPU 取景和折射；不要将当前弹窗加入自己的输入。`LiveGlassWindowTest` 使用 PixelCopy 直接验证静止弹窗内的移入和移出。`ComposerGlassRegressionTest` 覆盖实际鲸鲸，`GlassCaptureBoundaryTest` 覆盖同窗口防自采样。

2026-11-17 源码修订：`FadingHeaderLayout.kt` 统一滚动内容与渐变顶栏；`GlassAppearanceSettings.kt` / `ExperienceSettings.kt` 管理折射开关、透明度与白色混合；`SettingsChoice.kt` 提供锚定选项菜单。`ConversationTitles.kt` 与 `AgentService.kt` 实现首条消息的单次后台标题生成，`AssistantState.kt` 通过标题版本避免覆盖手动改名。`harness/BuiltinToolGuides.kt` 与 `assets/agent-guides/` 提供 5 个只读工具使用指南，接入原 `SkillStore.kt`。此轮未编译、未安装，改动与验证状态见 [源码调整记录](docs/UI-v085-nov17-refinements.md)。

## 0.8.6

- `DrawerSearchMotion.kt`：FlClash 搜索时序与可中断弹簧；`PressMenu.kt` / `WorkspaceMenuButton.kt`：长按后的连续滑动选择。
- `OfficialChatSelectors.kt`：当前官网输入区与发送/停止识别，共用于 Chat 与登录状态检测。
- `SandboxAccess.kt` / `SandboxDiskUi.kt`：会话访问、磁盘管理/挂载；`runtime/SandboxDisks.kt`：独立持久数据卷和挂载生命周期。
- `SandboxPresetUi.kt` / `runtime/SandboxPreset.kt`：Lite、Default、Custom 配置与工具选项；`runtime/SandboxToolVersions.kt` 从 Alpine x86 软件索引读取可选版本；`runtime/RuntimeDownload.kt`：慢下载代理询问；`RemoteUi.kt`：远程配对及会话访问占位。
- `scripts/prepare-sandbox-bundle.mjs`：在 v86 中解析签名工具包依赖并验证 Default 工具链。`docs/RELEASE-v086-source.md` 记录本轮状态与体积来源。

0.8.6 可选镜像：`runtime/RuntimeImages.kt` 校验并导入独立镜像 ZIP；`SandboxImageUi.kt` 显示 ZIP 来源和私有副本状态；`assets/runtime-images.json` 仅保存可信尺寸和摘要，APK 不含镜像或工具包。`scripts/package-sandbox-images.py` 从已验证的镜像生成两个独立 ZIP。

0.8.6 HTML 与稳定性：`HtmlPreview.kt` / `HtmlPreviewDocument.kt` 提供独立网页预览标签与已发布资源的受限映射；`FrostedGlass.kt` 的完整坐标祖先检查防止玻璃自采样导致 RenderThread 崩溃。`RuntimeSettings.kt` 仅保留工作副本审阅组件，旧环境页面及自动 VM 兼容入口已移除。

0.8.6 的按钮菜单使用 `PrismMenuClock.kt`、`PrismPopupMotion.kt` 驱动按钮回收与行展开。`PrismGoo.kt`、`PrismGlassPane.kt` 生成共用的玻璃轮廓。`PrismPopupSurface.kt` 和 `LiquidMenu.kt` 处理源控件交接、嵌套选项与导航时机。侧栏搜索通过 `DrawerSearchMotion.kt`、`SearchBarPose.kt` 组合搜索按钮、输入框和关闭键的运动。`PrismSearchField.kt` 共用于搜索和网页地址；`DiskCapacityPicker.kt` 在 1 GiB 以下按 64 MiB 分段，在 1 GiB 以上按 1 GiB 分段。`EmbeddedTransitions.kt` 仅配置宿主与内置 FlClash 的 Activity 过渡。来源和实际验证状态见 [0.8.6 说明](docs/RELEASE-v086-source.md)。

## 0.9.0 界面共用组件

Work / Chat 的组件职责、FlClash 动画入口、HTML 对照范围与回归路径见 [UI-COMPONENTS.md](docs/UI-COMPONENTS.md)。用量排行在 `UsageRanking.kt`；原生共用表单位于 `UiComponents.kt`；设置选项的液态菜单由 `SettingsChoice.kt` 接入 `LiquidMenuAnchor`。


0.9.0-1：`PrismSlidingSegments.kt` 提供单透镜滑动分段控件；`PrismTextSelection.kt` 接管各原生窗口的选择工具栏并复用消息操作胶囊。`MathDocumentViewport.kt` 管理长公式 WebView 的一屏绘制、完整外层高度与滚动转发。`WorkPrediction.kt` 实现有门槛、可取消的灰色输入预测；`ComposerAttachments.kt` 负责两种模式的输入框上方附件条。`AgentTimeline.kt` / `Disclosure.kt` 合并一轮思考和执行摘要，保留单项真实状态；`FilePreview.kt` 和 `MarkdownText.kt` 将 Agent 文件与图片预览改为用户触发。


0.9.0 build 52：`AppModeTransition.kt` 保留会话页面并协调模式淡入淡出；`DrawerBottomActions.kt` 统一两边侧栏底部操作。`SettingsPreferences.lastMode` 保存最近模式，导航不再全量序列化历史。`ChatReplyCodec.kt` 解包模型误返的 OneBot 事件并验证消息链，`ChatDatabase.kt` 兼容旧文本事件。`MathDocumentView` 使用有界硬件层消除多次玻璃采样中的文字图块丢失；真实时钟整页回归在 `ConversationRenderStabilityTest.kt`。组件依据与交互约定见 `docs/UI-COMPONENTS.md`。

0.9.0 build 53：`WhaleDock.kt` 与 `Composer.kt` 共享预测按钮支撑坐标；`LiquidMenu.kt` / `PrismPopupSurface.kt` 保持菜单源按钮绘制节点，`SessionDrawer.kt` / `RoleChatDrawer.kt` 等返回完成后再切换模式。

0.9.0 build 53 追加：`SettingsHome.AccentColorOptions` 提供行式强调色选项；`GlassMenuGap` 统一无分隔线的菜单留白。`ChatReplyCodec` 支持仅含 message 的消息包装及历史纯文本恢复；`RoleChatScreen` 头像单击 poke。`PrismSlidingSegments` 将连续弹簧与透镜绘制从内容测量中分离。


0.9.0 build 53 后源码修订（未打包）：`PrismTextSelection.kt` 统一原生选择与消息菜单的所有权；`ComposerFrame` / `ConversationLayout` 以 `ComposerTop` 对齐线固定鲸鲸基础底线，预测按钮仅提供局部支撑；`WhaleMotion.kt` 保留拖起高度并修复取消拖动后的下落。`AppModeTransition.kt` / `FishApp.kt` 保留两种侧栏与页面，使用不露空底的 220 ms 叠化；`PrismMenuClock.kt` / `LiquidMenu.kt` 等待原控件恢复绘制后再撤掉返回快照。JVM 回归入口为 `PrismTextSelectionTest`、`WhaleSupportLayoutTest`、`AppModeBlendTest` 及 `LiquidMenuTest`。

0.9.0 build 55：`MenuOverlayHost.kt` / `MenuDismissSurface.kt` 负责同窗口菜单与外部命中；`ChatInputDock.kt` / `ChatVoiceInput.kt` 负责键盘、表情和语音交互；`ChatQuote.kt`、`AvatarCrop.kt` 分别提供引用条和头像裁剪；`NewConnectionForm.kt`、`AboutSettings.kt`、`ReleaseUpdates.kt`、`ChatPokeSettings.kt` 提供统一表单、关于、版本检查和反戳设置。对应回归为 `FeedbackUiTest.kt` 和 `ChatFeedbackTest.kt`。

2026-11-27 build 55 后源码修订：`ChatMentions.kt` 管理输入位置的 @ 查询及卡片外菜单；`SettingsEditorPage.kt` 统一长表单页面；`DshaTonalButton` 收敛有底色的次级动作。`integrations/onebot-relay/admin.py` 与 `web/` 提供仅回环管理网页。验证与未编译限制见 [本轮记录](docs/UI-FEEDBACK-AFTER-55.md)。

同轮追加：`ChatTransport.kt` 将协程取消接至阻塞 HTTP 连接，复用 `ChatTurnRequest` 的连接所有权；`GlassAppearanceSettings.kt`、`WhaleMotionSettings.kt`、`WhalePet.kt` 统一读取 `LocalAmbientMotionAllowed`。`ChatTransportTest.kt` 为取消/结束回归源码，本轮未编译或执行。


Chat 协议与插件开发分支（2026-11-27）：`ChatOneBotCodec.kt` / `ChatOneBotWireBudget.kt` / `ChatOneBotMediaBatch.kt` 处理 CQ、聚合限额与事务暂存；`ChatExtensionEvent.kt` / `ChatExtensions.kt` / `ChatExtensionRuntime.kt` / `NativeChatExtensions.kt` 提供绑定服务、房间、角色、配置的原生钩子及安全 facade；`ChatVideoPolicy.kt` / `ChatVideoCache.kt` / `ChatVideoAnalyzer.kt` / `ChatVideoTransfer.kt` 管理临时视频及显式低负载抽帧。转发器 `media.py` 提供 opt-in 短期下载 URL。对照、限制及验证见 [CHAT-PROTOCOL.md](docs/CHAT-PROTOCOL.md)、[CHAT-EXTENSIONS.md](docs/CHAT-EXTENSIONS.md)、[CHAT-VIDEO.md](docs/CHAT-VIDEO.md)。

UI 与 Bug 分支追加（2026-11-27，源码/布局预览，未编译）：`ContextMenuPlacement.kt` / `HeldContextMenu.kt` 管理菜单安全区域与独立长按弹层；`ChatVoiceRecorder.kt` 统一录音权限、有效音频和释放；`ChatInputBoundary.kt` 管理不吞触摸的表情面板外部关闭；`ChatEmoji.kt` / `ChatStickerTray.kt` 处理 Unicode 输入、字素删除、自定义表情与添加入口；`ChatNotificationAvatar.kt` 生成本地群拼图及“发送者: 消息”。`LiquidGlass.drawGlassOuterRim` 只绘制菜单轮廓外侧细边，`GlassOuterRimTest.kt` 为对应像素边界回归源码。其他测试与未验证范围见 [本轮 UI 记录](docs/UI-FEEDBACK-AFTER-55.md)。该分支完成后暂停，不再查询额度。

FlClash 边缘源码复核（同日，未编译）：`GlassEdge.kt` 保存固定 prism_ui 的边缘参数、连续圆角肩部、未模糊背景发丝边着色器与兼容绘制；`LiquidGlass.kt` 合成折射/窄高光与原背景边缘，保留原来的透度控制。普通按钮不再调用外描边；菜单外描边采用半径相关透明度。`GlassLensTest.kt` 覆盖侧边明暗、背景依赖及模糊不影响发丝边。

2026-11-27 沙箱设置 v2：`SandboxManagementPage.kt` / `SandboxCards.kt` 组织配置、实例、磁盘三标签及独立详情；`SandboxAdvancedPage.kt` 保留网络/诊断信息；`SandboxLifecycleActions.kt` 管理按钮可用状态。`SandboxImageUi.kt`、`SandboxDiskState.kt` 保持跨标签导入/保存任务；`SandboxDiskCards.kt` / `SandboxDiskPermissions.kt` / `SandboxDiskUsage.kt` 提供磁盘卡片、授权与只读检查点统计。布局参考、数据边界、测试源码和未编译限制见 [沙箱 UI v2](docs/UI-SANDBOX-V2.md)。

## Build 56 集成复核

`ChatOneBotDownload.kt` 负责可取消的有界媒体下载；`StickerLibraryData.kt` 提供后台表情快照、引用索引和取消导入的附件清理。对应回归为 `ChatOneBotDownloadTest`、`StickerLibraryDataTest`、`StickerLibraryUiTest`。`tests/team.test.mjs` 直接测试 Work 子 Agent 队列/释放竞态源码；`runtime/LinuxVmGuestReadTest` 验证传输回退偏移和取消。验证范围见 [集成复核](docs/INTEGRATION-REVIEW-56.md)。

2026-11-28 玻璃漏边修正（未编译）：`GlassEdge.kt` / `LiquidGlass.kt` 在着色器内保留轮廓覆盖率；细线由处理后的玻璃 RGB 生成并合入单次着色，替代之前的未模糊原背景叠加，`FishApp.kt` 对侧栏前景等比缩放，`SandboxDiskCards.kt` 隐藏容量条默认终点。原生像素回归源码为 `GlassBoundaryTest.kt`；转译预览验证与未验证范围见 [边界修正记录](docs/UI-GLASS-BOUNDARY-FIX.md)。

2026-11-28 设置与滚动体验（未编译）：`KnowledgeModelBindings.kt` 把知识库模型绑定接入连接表单；`SandboxAccessCard.kt` 与 `ConversationWorkspace.kt` 统一右侧环境卡片/标签；`PrismSelectionDismiss.kt` 处理选择态空白点击；`web/console-renderer.js` / `web/console-touch.js` 提供终端 GPU 回退与触摸滚动；`MathMessage.kt` / `MathDocumentViewport.kt` 在 Compose Initial 阶段保持横向手势。改动、预览、实际检查和原生待验证范围见 [本轮设置与滚动记录](docs/UI-SETTINGS-REFRESH-2026-11-28.md)。

2026-11-28 UI 收尾：`ConversationReturnPolicy.kt` 管理回到最新按钮的距离门槛；`WhaleStepMotion.kt` 统一按钮/工具架障碍的蓄力与抛物线。`ConversationSelection.kt` 为用户/Agent 选区保留角色并导出文本、Markdown、JSON，提供按需、有界的连续原文选择。`ResourceLibraryUi.kt` 提供资料空间分类与卡片，文件权限/来源仍由 `ConversationFiles.kt` 原路径处理。`SettingsHome.kt` 分离通用、Work、Chat 设置并使用分区过渡。

2026-11-28 Work 作品与执行状态：`WorkArtifacts.kt` 只在界面投影中区分本轮最终交付与中间附件，`WorkInlineAttachment.kt` 按需载入本地缩略图；`WorkActivityLabels.kt` 将实际工具和状态映射到细分文案，`WorkStatusArtwork.kt` / `WorkStatusTracks.kt` 提供创作画笔及原 v3 快档动效。组件约定见 `docs/UI-COMPONENTS.md`。`WorkPredictionPrompt.kt` 限定用户侧消息预测的角色、上下文样本与返回格式；`ComposerDraft.kt` 的 Markdown 按钮直接切换预览且空草稿可用。
