# Work / Chat 共用组件

原生页面以已接受的 Work 界面为基准。FlClash 的 Flutter 页面继续使用原组件；Compose 页面使用工程内的 prism_ui 移植实现，不再为 Chat 单独实现菜单或玻璃表面。版本与许可证见 `integrations/flclash.lock.json`、`docs/UI-v085-FlClash.md` 和 `docs/UI-v085-liquid-menus.md`。

## 组件约定

| 用途 | 共用实现 | 布局与交互 |
| --- | --- | --- |
| 页面顶栏 | `PageTitleRow`、`HeaderFade`、`FadingHeaderLayout` | 状态栏 / 挖孔安全区 + 58 dp 操作区，渐隐延伸 24 dp。与 Work 相同的 17 个采样点、0.44 起点及 smoothstep 曲线；不按页面或滚动状态另外加深遮罩。 |
| 顶栏、搜索、设置、附件图标 | `DshaIconButton`、`RoundGlassFace`、`GlassPressMotion` | 圆形玻璃、统一图标尺寸与弹性按压；标签与触摸区域独立于装饰。 |
| 工具和选项菜单 | `LiquidMenuAnchor`、`PrismPopupClock`、`PrismPopupSurface`、`GlassMenuRow` | 使用固定版 prism_ui 的开合、液滴融合、轮廓变化和收回时序。选项从对应值按钮展开；长列表可滚动，靠近屏幕下缘时向上展开，避开键盘和导航区。关闭过程中保留绘制，撤销点击目标。 |
| 设置选择项 | `SettingsChoice` | 标签与值分开，值按钮作为液态菜单来源。页面跳转等到菜单回到来源后执行。滚动所属表单时关闭菜单。 |
| 设置与资料分组 | `SettingsGroup`、`DshaInteractiveRow`、`ToggleSetting` | 连续圆角、对齐到文字的分隔线、统一字阶；行本身可操作。布尔值使用 `DshaSwitch`，多选使用 `DshaSelectionMark` 与 Checkbox 语义。 |
| 表单 | `DshaInputField` | 持续显示的标签、至少 48 dp 输入区、连续圆角内嵌背景、167 ms 焦点过渡；支持多行、密码遮挡、禁用及字号设置。Chat 角色、群聊、人格、API、知识库、服务器、机器人共用。 |
| 面板与资料页 | `WhaleSheet` / `CenterIsland`、`ChatDetailContent` | 短表单使用可滚动玻璃面板；完整资料页使用与 Work 一致的页面顶栏。关闭、返回、键盘避让分别由共用容器负责。 |
| 输入与表情 | `ComposerFrame`、`ComposerDraft`、`ToolbarButton`、`ComposerSendButton` | 保留 Work 两行输入布局。图片表情点击即独立发送；文字草稿、附件与提及保留。删除 Emoji 入口；表情面板在卡片内、工具栏下方展开。已选附件由 `ComposerAttachmentStrip` 放在输入文字上方。 |
| 侧栏搜索 | `DrawerSearchHeader`、`DrawerSearchController`、`DrawerSearchOverlay` | Chat 与 Work 使用相同的顶部模式入口和右侧圆形搜索按钮。创建角色、群聊与设置位于侧栏底部。 |
| 用量排行 | `UsageRanking` + `DshaCard` | 按 HTML：序号、标题、来源色点与 Token 数、3 dp 比例条、进入箭头；日期、来源过滤作用于排行，Work / Chat 各自打开对应会话。 |

## Chat 页面核对范围

- 会话：空态、标题、头像、文字 / 图片 / 表情 / 语音 / 文件、发送状态、消息与发送者菜单、引用及转发、回到最新。
- 输入区：文字、录音、附件选择、最近表情、内置表情、自定义表情与集合、发送与草稿保留。
- 侧栏：模式切换、搜索、全部 / 私聊 / 群聊、摘要、置顶 / 静音、创建入口。
- 资料：角色资料、编辑、聊天模型、私聊记忆、群资料与成员管理。
- 配置：人格、模型列表、平台与扩展配置、知识库、表情管理、聊天服务与远程机器人。
- 共用设置：个人头像、主页、各级子页、API 连接及类型选择、用量数据。

个人头像固定圆形。历史的花瓣 / 鲸鱼遮罩偏好不再参与渲染，也不再提供切换入口。

## 渲染与验收

长 Markdown 冷缓存首次测量必须包含正文；后续流式解析保留已有内容。公式 WebView 在 Lazy 列表重建时恢复测量高度，避免回到 80 dp 占位高度。

`Ui0901RegressionTest` 检查冷缓存正文、公式重入、Work 顶栏像素一致性、菜单展开与收回帧、用量排序与点击目标。`Chat090SettingsFlowTest`、`RoleChatMediaFlowTest` 检查真实导航、资料与表单、侧栏搜索、表情即发和草稿保留。实际执行情况、截图和安装包以 `文件变动.md` 与对应版本交付目录为准；公开截图只使用模拟器合成数据；用户指定会话的私有复现数据在工程 `.tmp/`，不入 Git、APK 或交付截图。


## 0.9.0-1 共用控件与绘制约定

- `PrismSlidingSegments` 对照固定版本 prism_ui 的 `navigation_dock.dart` 移植单透镜、文字裁剪、拖动提交与弹簧参数。Chat 筛选、设置通用 / Work / Chat、资料空间和扩展分类复用同一实现。资料空间标签超宽时使用横向滚动并关闭拖动选项提交，避免滚动误选；其他调用保留拖动切换。这里是 Compose 原生移植，不是额外嵌入一个 Flutter View。
- `PrismTextSelection` 在 Activity / Dialog 接入系统选择回调，保留选择手柄、剪贴板与 Markdown 复制；使用 `edit_menu.dart` 的紧凑胶囊与过渡。消息菜单和局部选字由同一个窗口宿主绘制，只有一个当前菜单；原生选择优先于消息长按，拖动手柄隐藏菜单时仍保留所有权，旧菜单的延迟销毁不能移除新菜单。操作之间不用细分隔线。撤回只在发送等待期提供，后端再次检查截止时间。
- `LiquidGlass` 的磨砂、折射与软件回退均按实际轮廓裁剪；采样所需的额外边缘不能画到组件外。液滴菜单提供实时融合轮廓，不用固定圆角截断其动画。此约定对照 prism_ui `liquid_glass.dart` 的霜面及图集裁剪。
- `LiquidMenuAnchor` 先记录去除玻璃与按压变形的按钮图标，硬件窗口完成独立位图快照后再交给弹层。原按钮的玻璃节点与页面采样节点始终保留，避免重建 RenderNode 引起闪白；软件窗口回退显示列表。嵌套菜单沿用最初窗口的采样方式。
- `MathDocumentViewport` 保留全文测量高度，但 Chromium 只绘制一屏；外层滚动同步文档内偏移。`MathDocumentView` 使用这一屏的独立硬件层供多层玻璃复用，防止 draw functor 被不同采样裁剪反复调用时出现图块空白。禁止通过裁掉正文、禁用复制或移除公式来绕过长文闪烁。
- `CleanSlider` 使用 5 dp 轨道和 20 dp 圆形手柄，触摸区保持 44 dp。材质页用 Sliding Segmented Control 切换液态玻璃/高斯模糊，只展示透度或模糊度；预览使用原创彩虹照片，照片缓慢平移，圆钮与搜索胶囊可上下拖动并采样真实背景。
- `WorkPrediction` 在开启预测且至少完成三轮后，使用当前与同项目近期上下文、项目记忆请求下一句建议。灰色提示不写入草稿；直接发送或采纳编辑由用户触发。编辑、关闭、切换会话和取消会中断请求。项目记忆、当前会话和用户原话示例各有预算，长篇 Agent 回复不会挤掉用户表达样本。请求明确区分 speaker=user/assistant，只接受声明 speaker=user 的单条 JSON 建议；错角色、助手式代办/邀约、格式失败或空结果不显示预测，不自动重试或写入草稿。
- `MarkdownPreviewToggle` 是直接开关：点亮开启、再次点击关闭，无二级菜单；空草稿仍可切换，清空文字不重置。Work 工具栏长按此按钮仍用于整理/固定，预览不重建输入连接。
- Work / Chat 待发附件共用上方横向文件条。Work 最终作品使用图标、标题和副标题的紧凑卡片，放在本轮正文末尾；整卡点击预览，导出入口留在预览页。Work 中间产物中的本地位图显示有界缩略图，其余文件显示普通附件入口；旧图片与 Markdown 图片仍默认点击预览。用户图片和表情包保留正常显示。

## Work 执行区

参考用户提供的 `DSHA-Work.html`，实际检查 430 × 900 视口的收起和展开状态。

`AgentTimeline` 按回复轮次聚合为一个思考入口和一个执行汇总。执行标题由 `WorkActivityLabels` 按真实方法和状态显示命令、读取、搜索、编辑、创作、网页、MCP、子 Agent、等待、传输等内容，数量作为辅助信息；沿用 v3 demo 快档 `.55`，完成/失败/取消不维持运行动画。没有思考输出的模型不显示思考占位；流式更新与单独查看均使用合并后的内容。`DisclosureHeader` 使用紧凑行，`ActivityDetailRail` 提供细竖线，工具/终端详情按需展开。失败与停止数出现在汇总中，单条状态及输出保留。可读完的短命令和短结果不再显示多余展开按钮。用户消息使用右侧气泡及列表出现/位移动画。

设备回归：`UiSurfaceReviewTest` 检查按钮开合帧、动态预览、字体滚动、深色大字、全局复制粘贴及附件位置；`ReplyActivityTest` 检查单思考入口和无思考输出；`WorkPredictionFlowTest` 检查三轮门槛、采纳编辑、直接发送与关闭开关。后端批次测试覆盖固定 5–10 秒截止、撤回排除、OneBot 聚合。


## build 52 模式切换与设置修订

- `DrawerBottomActions` 统一 Work / Chat 底部创建与设置按钮：两侧 24 dp、底部 20 dp，创建按钮 48 dp，设置按钮触摸区 52 dp；页面容器统一承担安全区。
- `AppModeTransition` 在 build 53 后的源码修订中改为 220 ms 连续叠化：Work 作为不透明底层，Chat 按统一进度覆盖，消除先全页透明再重建带来的闪底。会话与两种侧栏一起保留，反向切换从当前进度继续；隐藏页面不接收触摸或无障碍，过渡完成后不绘制。返回时复用草稿、列表与公式 WebView；停止隐藏页面的预测、临时弹层与录音。
- 模式选择由 `AssistantState.switchMode` 单独保存到 `SettingsPreferences.lastMode`；不再为了导航在主线程序列化全部会话。重启仍遵守用户明确设置的起始页。
- `SettingsSection` 参照固定版 prism_ui `ListHeader` 使用 headline（17 sp / 22 sp，SemiBold）。个人信息组只保留用量数据；个人描述仍可在头像下直接编辑。
- `FluidSettingsBackground` 直接移植 HyperCeiler 的原始 shader、四套配色参数、120 秒往返时钟、半周期换色与加减速逻辑。设置顶栏初始透明；滚动使颜色上移退出、顶栏渐变变实。原先的自写 6.5 秒旋转场已替换，具体适配和 AGPL-3.0 许可见 [材质与背景记录](LIQUID-GLASS-090.md)。
- `ChatReplyCodec` 区分普通正文、分段消息和 OneBot 事件；完整校验后送入既有动作边界。读取历史时只解开文本事件，不重放媒体或工具动作，也不改写用户发送的 JSON。

回归入口：`AppModeTransitionTest`（连续/反向切换、浏览器复用、历史文件不重写及按钮坐标）、`ConversationRenderStabilityTest`（真实时钟、整页玻璃与桌宠同时运行时的文字像素）、`ChatReplyCodecTest` 和 `RoleChatMediaFlowTest`（模型事件响应到实际存储/显示）、`UiSurfaceReviewTest`（两秒流体变化及暂停）。


## build 53 真机反馈补充

- `ComposerFrame` 用 `ComposerTop` 对齐线报告真实输入卡片上沿；`ConversationLayout` 在同一轮测量中据此确定鲸鲸底线，预测行、工具架等附加区域不再整体抬高活动范围。预测胶囊通过 `LocalWhalePredictionStep` 提供实际坐标，仅在脚下中心位于其横向范围时支撑身体。离开或收起后落回输入框上沿，保留既有 3 dp 脚底补偿；拖起时保留已经抬高的高度，取消拖动也会落回。
- Work / Chat 菜单选择通过 `LocalAfterMenuReturn` 等待返回动画结束再切换模式。模式标题关闭默认水波纹，`LiquidMenuAnchor` 的源按钮绘制节点在弹层关闭后继续保留。
- 再次核对固定版 prism_ui `popup.dart` 的 `_captureSource` / `_open`：FlClash 的原控件与菜单在同一个 Flutter 场景中交接；Activity 内由 `MenuOverlayHost` 把菜单与来源放进同一 Android 窗口，返回交接在同一绘制事务中完成；只在未接入宿主的独立 Dialog 内使用 Popup 回退与有上限的绘制确认。菜单命中区域覆盖完整窗口，外部手势消耗到抬起后关闭，不再向下面控件转发。
- 源码回归：`PrismTextSelectionTest` 覆盖菜单请求顺序、选择隐藏/结束与长按；`WhaleSupportLayoutTest` 覆盖真实卡片测量、支撑范围、收起与取消拖动；`AppModeBlendTest` 逐帧检查两方向与反向切换的颜色覆盖和实例复用；`LiquidMenuTest` 覆盖原控件绘制前的菜单保留及嵌套菜单返回。JVM 检查与真机验收分别记录。

- 菜单内部不再自动添加细分隔线；共用 `GlassMenuGap` 仅提供 4 dp 留白。强调色为双列行式选项：圆形色点、同行名称、色点内勾选，沿用菜单按压与连续滑动选择。设置页本身按 HTML 保留已有分组分隔。
- `DrawerSearchHeader` 以搜索控件实测位置定位模式菜单。菜单覆盖旧标题区域时，可见选项优先命中；底下的标题不拦截首行点击。
- `ChatReplyCodec` 同时识别 `messages` 多消息、`message` 消息段包装和完整 OneBot 事件；只解开具有协议段结构的包装，完整校验全部消息后执行。历史修复只处理角色端纯文本，不重放媒体/动作，不改用户输入。
- 聊天消息中的角色头像单击发送一条 poke，保留当前草稿/附件；居中通知使用与时间相同的 labelSmall 与 onSurfaceVariant。资料从详情或头像长按菜单进入。
- `PrismSlidingSegments` 在一次手势内保留跟随弹簧的速度；位置、抬升、形变与文字裁剪只在绘制层读取。透镜的测量尺寸与光学节点保持不变，避免逐帧重测文字、重新创建 RenderEffect 或取消跟随动画。点击、连续拖动、反向拖动、纵向滚动取消和松手提交由共用控件处理。

## build 55 组件与行为修订

- 玻璃外沿采用窄曲率折射带，去掉双层暗轮廓与浮雕式内阴影；最外沿只保留轻轮廓。原生硬件 Canvas 图片用于核对光学效果，软件页面截图仅用于布局。
- `SettingsChoice` 右侧值使用 body 字号，静态无玻璃底/外沿；整行标签不触发选择，开关仅响应自身。`MenuDismissSurface` 的命中范围与菜单测量均使用窗口像素；状态栏不再裁掉菜单来源的顶部。
- `ChatInputDock` 分别动画输入卡片位置与表情面板高度，使用键盘目标 inset，不跟随正在下降的键盘。图片库异步读取并保留已展开面板；切回键盘时面板从底部收起。
- `ChatQuote` 用独立、可截断的浅灰引用条展示原文/缩略图。草稿引用可取消，已发引用位于消息气泡下面，协议中的 reply 不拼入正文。Agent 图片仍遵守点击后预览。
- `VoiceHoldButton` 为单行语音模式；`VoiceRecordingOverlay` 提供波形、松开发送、左上取消、右上转文字。系统取消手势只能丢弃录音；转文字失败保留音频附件，成功后保留为可编辑草稿。原草稿与附件不因语音切换清空。
- 所有用户、角色、群和 Work agent 自选头像进入 `AvatarCrop`；聊天头像圆形，Work/Chat agent 均为 40 dp。群创建/编辑为完整页面，解散只清理目标群的数据。
- 配置库按 `resourse/DSHA_Config_Library.html` 的 AI 配置 / 平台配置 / 扩展功能分段，搜索跨分类。内嵌 FlClash 只把浅色 surface / surfaceContainer 设为白色，保留深色主题。
- 原生反戳策略参考 AstrBot `astrbot_plugin_pokepro` v2.1.1 的 friend_poke / group_poke 和冷却处理；配置支持开启、概率与冷却，远程服务器仍决定自己的回复时机。关闭反戳也约束远程 OneBot 的 poke 动作。
- 关于页使用当前 BuildConfig 版本和项目所有者 GitHub 信息；检查更新只比较 Release 的有效版本标签，忽略附件/发布时间改动。添加连接所有类型使用同一卡片表单。


## 2026-11-28 控件审查约定

- 动作文字使用 `DshaButtonLabel`：单行、不横向缩放、不缩小字号；完整文字保留在语义节点中。极长单个动作才允许省略，错误详情和状态说明放在按钮外面。字体预览按钮保留指定字族，但也必须单行。
- 相邻动作使用 `DshaActionRow`，按自然宽度测量后整颗换行；不靠等权重或固定高度挤进一行。按钮至少 44 dp，明显的表单次级动作使用 `DshaTonalButton`。菜单选项、选择值和协议链接仍可用无底色文字动作。
- `DshaSegments` 保留单选/禁用语义；窄屏或大字容不下时，整组横向滚动。`DshaInteractiveRow` 的同行尾值只占一行；大字布局仍将完整说明移到标题下方。
- Compose 表单、搜索、确认框、图标动作分别复用 `DshaInputField`、`PrismSearchField`、`WhaleSheet`、`DshaIconButton`。输入字段保留业务键盘类型；图标描述只提供一次。系统悬浮服务的原生 View 按钮保留平台实现，但遵循单行、至少 44 dp、可随字体增长的高度。
- 音频进度复用 `CleanSlider` 并隐藏参数加减键，提供播放时间语义；取消拖动清理临时进度，不提交 seek。
- 本轮仅完成源码和格式检查。新增窄屏/大字/RTL/禁用/任务选择/滑杆回归用例源码，未编译或运行；不能据此宣称真机视觉和触控验收通过。
