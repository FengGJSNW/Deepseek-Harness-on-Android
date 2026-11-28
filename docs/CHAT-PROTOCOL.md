# Chat：AstrBot 协议、扩展接口与视频适配

2026-11-27，源码阶段，版本仍为 0.9.0 / 55。本分支只处理 Chat 服务与协议，不调整主干界面。没有编译 Android、安装设备或部署服务器。

## 核对对象

- AstrBot v4.26.5 的 [aiocqhttp adapter](https://github.com/AstrBotDevs/AstrBot/blob/v4.26.5/astrbot/core/platform/sources/aiocqhttp/aiocqhttp_platform_adapter.py)。
- 服务器实际安装的 `astrbot_plugin_pokepro`、`astrbot_plugin_wechat_onebot_compat`、`astrbot_plugin_video_eye` 源码；只读查看代码与元数据，没有读取聊天视频、修改插件或配置。
- [OneBot v11](https://github.com/botuniverse/onebot-11)、[go-cqhttp 群历史扩展](https://docs.go-cqhttp.org/api/#获取群消息历史记录)。

手机是 OneBot 实现端，AstrBot 是动作调用方；手机房间与角色使用本机持久数字 ID，不是实际 QQ 账号。不能将服务器上所有 QQ 插件直接当作手机插件运行。

## 已接通及修正

| 路径 | 当前行为 |
| --- | --- |
| 群戳一戳 | `get_group_msg_history` 按群、已发送状态及 seq 取历史，默认 20 条，过滤 poke notice；`get_msg` 返回 message_seq。历史最多 100 条且受 1 MiB / 有界扫描限制，可用最早 seq 继续查询。 |
| Poke 事件 | 每条原消息独立派发到外部 OneBot，不把戳一戳并入相邻文字；使用 notice/notify/poke 和 target_id。群/私聊反戳仍遵守当前配置开关。 |
| 消息字符串 | 解析 CQ 与单次实体转义，遵守 auto_escape；数组消息保持结构；raw_message 输出 CQ 表达。 |
| 表情 / @ | 接收标准 face 并保留数字 ID，手机显示文字占位；支持 at all。未额外下载 QQ 表情资源。 |
| 发送 / 引用 / 转发 | 验证私聊/群聊目标、同房间引用、未撤回状态；forward 记录与消息同事务提交；读取转发支持 id/message_id 参数别名。 |
| 撤回 | `delete_msg` 只允许机器人撤回自己的已发送消息；撤回后 get_msg 拒绝再读取。 |
| 角色与历史隔离 | 成员查询不能读取群外角色；陌生人查询限本机用户、自身或共享房间角色；历史及媒体读回前后复核权限；排队事件在钩子、媒体编码及最终发送前复核成员、撤回、配置和连接状态；已移除角色有稳定昵称回退。 |
| 连接 / 失败 | 生命周期事件及 15 秒 heartbeat；未知动作返回非零失败码；活动连接中的业务取消返回失败 echo，不让服务端无故等超时。 |
| 调度 | WebSocket 监听回调做有界封包解析；下载和动作执行转到 IO，保留发送顺序。本机服务各机器人共享最多 4 个待处理动作；有界出站队列，背压时暂缓发送。 |
| 分段与配置 | 本机回合与远端分段均固定起始配置；切换配置阻止后续段进入另一配置的钩子。已提交消息保留 receipt，之后取消只阻止尚未发送的部分。 |
| 文件 / 视频 | 手机支持 video 段；转发器可将 video/file 的 Base64 变成短期 URL，解决 AstrBot 文件适配器及 video_eye 不接受本机路径的问题。 |

`get_group_msg_history` 是常用 OneBot 扩展，不是所有 v11 实现都具备的核心接口。这里返回真实本机记录，未以空成功结果掩盖缺失实现。

仍不模拟 QQ 的群禁言、踢人、加好友/加群审批、群文件服务器、OCR、音频转码等平台能力。HTTP 正向调用、事件 HTTP POST、Python 插件装载器也不在本分支。未支持动作明确失败；这些界限应由插件通过能力判断或异常回退处理。群成员的 QQ 专属属性没有伪造真实平台数据。

## 资源与取消边界

OneBot 出站一条消息（含转发节点）原始媒体合计最多 **8 MiB**，最终 UTF-8 JSON 最多 **12 MiB**。发送前检查队列余量，避免触发 [OkHttp 4.12.0 的 16 MiB 发送队列硬限制](https://github.com/square/okhttp/blob/parent-4.12.0/okhttp/src/main/kotlin/okhttp3/internal/ws/RealWebSocket.kt)。向含外部机器人的房间提交过大附件时，会在消息入库前明确拒绝。

入站动作先做整批预检：最多 256 段、64 个转发节点、8 层嵌套、65,536 文字字符、4 个媒体附件、合计 8 MiB。每个 HTTP 下载有 30 秒调用超时，按剩余额度逐块读取；来源须为 HTTP(S) 或 Base64，不接受服务器本地文件 URI。动作取消在读取检查点传播；正在阻塞的底层网络读可能等待读取/调用超时，不能声称瞬时抢占。

普通媒体先留在有界暂存批次，验证与发送钩子通过后才随消息事务写入永久附件。取消、拒绝及回滚清理本批新建且没有数据库引用的 blob；不会删除原有或并发引用的附件。视频始终放入独立、可清理缓存。历史查询不会自动把所有历史媒体编码成 Base64。

## 本机扩展 API

服务持有空注册表；开发代码通过 `registerExtension` 显式注册。提供 INPUT、BEFORE_MODEL、AFTER_MODEL、BEFORE_SEND、AFTER_SEND、CANCELLED、FAILED；运行时仅暴露有作用域的 history / sendText / cancel。

每个扩展绑定服务、房间、角色和配置。INPUT 是每个角色开始处理输入前的钩子，停止本角色响应/外部转发，不删除用户已保存的消息，不阻止其他角色。模型钩子覆盖主回复的每次 complete，包括搜索后的续答；预处理、检索与压缩不是这组主回复钩子的覆盖范围。

回调异常隔离、有界上下文与诊断、取消传播；超过预算的可信回调在返回后禁用。它不是不可信代码沙箱，也不承诺强制中断任意插件。没有增加自定义插件设置入口。实例与开发例子见 [CHAT-EXTENSIONS.md](CHAT-EXTENSIONS.md)。

## 轻量看视频

实际目标为服务器本地 `video_eye 0.2.1`。首选服务器分析，手机不运行 Python、FFmpeg、Whisper 或常驻视觉模型。通过已有“附件 → 文件”发送视频；相册入口仍是选图。

手机缓存单视频最多 16 MiB、总量 64 MiB、24 项、1 小时 TTL；外部 OneBot 发送仍受整条 8 MiB 限制。视频回读复用同一缓存，不复制到普通永久媒体下载目录；本机上传与读取沿用原请求的取消信号。播放器交接采用 2 分钟短期保护，仍受总容量和项目数限制；保护占满时拒绝新导入。远端回读单并发，最多 24 项索引按服务、完整端点与视频 ID 隔离，重复打开优先复用缓存，过期才重新下载。可选本机 `analyzeVideo` 只在开发功能显式调用时运行：单并发、120 秒 / 1080p 输入、最多 4 帧 / 480 px，省电或温度高时延后，使用显式视觉模型且无工具/搜索。不自动消费模型额度。

可选 relay 媒体桥默认关闭：单项 16 MiB、总量 64 MiB、64 项、1 小时 TTL、最多 2 路下载；断连时使 URL 失效并中止进行中的媒体下载，临时文件由 OS 关闭回收。部署时需启用 `--media-origin` 并使用文档中的 HTTPS/Nginx 媒体路径。实际插件先做 HEAD 探测，所以样例对 HEAD 返回 405，让它按已有规则回退 GET。仅把原 WebSocket 端口当作下载入口不够；插件默认也拒绝私网地址。本轮没有改变服务器这些设置。

部署步骤及权限、tmpfs 预算见 [转发器 README](../integrations/onebot-relay/README.md)，移动解码限制见 [CHAT-VIDEO.md](CHAT-VIDEO.md)。不将抽样帧当作完整观看或音轨证据。

## 验证记录

- Python relay：委派验证实际运行 **23 项测试通过**，包括 WebSocket→HTTP、16 MiB 边界、总配额、TTL、取消、断连、下载并发、慢速下载中途断连清理和本机网关模拟 HEAD 405→GET 200。
- Kotlin：新增协议、CQ、扩展作用域、暂存批次、视频缓存与 MIME 回归测试源；执行 ktfmt 0.65 的语法/格式检查。测试源尚未编译或执行。
- FileProvider XML 与限定差异检查通过。
- 未运行 Gradle、APK/AAR 构建、安装、真实 Nginx/服务器部署，也未在手机实测播放、温控、耗电或完整视频链路。静态解析不等同于 Kotlin 类型检查或设备验收。

下一次获得构建授权后，优先运行新增的 OneBot / Extensions / Video 单元测试，再用合成小视频验收完整手机→relay→video_eye链路和取消、过期回读。播放器交接保护及超过保护期的播放行为仍需真机验证。
