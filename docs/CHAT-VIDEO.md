# Chat 视频协议与手机资源预算

2026-11-27 源码适配，应用版本仍为 0.9.0 / 55。本轮不编译、打包、安装，也不读取真实聊天视频。

## 核对的插件

已通过只读 SSH 核对实际服务器 `/opt/astrbot/data/plugins/astrbot_plugin_video_eye/` 的 `metadata.yaml`、`main.py`、`core.py`、`README.md` 与 `requirements.txt`。显示名为 **轻量看视频**，版本 **v0.2.1**，作者 `local`，声明 AstrBot `>=4.13.0,<5`。这是服务器本地插件，不能用公开市场的“视频理解”或“引用视频理解”仓库冒充目标。

插件在消息事件优先级 100 捕获 `Comp.Video`，读取 `url or path or file`，并递归处理 `Reply.chain`；随后以文字标记替换组件，避免核心提前无限下载。它不直接调用 `get_file`；引用视频需要 AstrBot 平台适配器通过 `get_msg` 展开为带来源的 `Video`。它不接受 `base64:`/`data:` 来源，手机内部文件路径也无法在服务器使用。因此必须保持真正的 OneBot `video` 段，并为服务器提供短期 HTTP(S) 可下载 URL，不能把视频伪装成文件或说明文字。

服务器流程为限量下载 → FFmpeg 稀疏抽帧 → 可选 STT → 独立视觉 Provider → `{status, content, evidence}` → 原人格主聊天 AI。独立视觉请求没有聊天历史或工具，且要求与主聊天 Provider ID 不同。默认单视频 20 MiB / 300 秒、12 帧 / 768 px、单并发、90 秒总超时；成功、失败、取消均删除插件工作目录，但不删除平台原附件。插件也有概率回复、Thinking 沉默与明确唤醒规则；手机辅助模块没有擅自复制这些群聊策略。

## 选择的手机方案

首选服务器插件处理。手机保留原生视频段和有限期附件，转发器将受限 Base64 数据转为短期视频 URL，交给服务器已有插件。这样手机不运行 Python、FFmpeg、Whisper 或常驻模型，也不需要向网络公开手机 HTTP 服务。手机允许缓存 16 MiB 视频，但**发往外部 OneBot 的整条消息，附件原始总量限制为 8 MiB**，UTF-8 JSON 载荷限制为 12 MiB；这是两个不同边界。转发器同时限制上传、总缓存、TTL、下载并发和授权。过期视频必须明确报错并提示重新发送，不能返回虚假的可用路径。

实际插件默认拒绝内网地址，并检查连接地址和重定向。仅生成 `127.0.0.1` 媒体链接不能满足默认配置：部署应使用服务器可访问的受保护公网地址，或由管理员明确为受信任转发器开启插件的 `allow_private_network`。本轮没有修改服务器配置。转发器对 `get_msg` 返回的引用视频也应执行同样的 URL 转换。

另提供显式调用的 `ChatVideoAnalyzer`，用于本机 Chat 开发接口需要的视频理解。没有新增插件设置入口，也不默认在收到视频时解码。它使用系统 `MediaMetadataRetriever.getScaledFrameAtTime` 取最近同步帧，再把少量 JPEG 发给显式配置的视觉模型；最终仅把文本证据交给主聊天 AI。

| 手机限制 | 行为 |
| --- | --- |
| 输入大小 | 每视频最多 16 MiB；声明大小、实际流写入、回读再次检查 |
| 外部发送 | 整条 OneBot 消息附件原始总量最多 8 MiB，JSON 载荷最多 12 MiB；合并转发节点共享预算 |
| 缓存 | 独立私有目录，总计 64 MiB、最多 24 项，1 小时 TTL；不写永久 attachments |
| 清理 | 初始化、导入、查询、显式 prune、租约释放清理；满额驱逐最旧未租用项，进程退出残留 `.part` 下次删除 |
| 使用中附件 | `acquire` 租约锁定；播放交接最多保护 2 分钟，按单调时钟到期；均计入总额，空间被保护时返回 `cache_busy` |
| 解码 | 全进程最多一个分析任务；无排队；最多 120 秒 / 1080p 输入、4 帧、长边 480 px |
| 图片内存 | 每帧 JPEG 256 KiB，合计 768 KiB；逐帧释放 Bitmap，不落盘抽帧 |
| 电量温度 | 省电模式或系统温度级别达到 MODERATE 时返回 `deferred_power`；逐帧复查 |
| 模型 | 独立上下文、显式视觉配置、无工具/搜索、一次尝试、最多 900 输出 tokens；不自动回退到主聊天模型 |
| 分析证据 | 仅画面，未提取音轨；返回请求的采样时刻，不将附近关键帧时刻冒充精确时间戳 |

`getScaledFrameAtTime` 不保证可中断一次系统解码。15 秒预算在各阶段前后检查，取消同样在调用前后传播；单次厂商解码若阻塞，必须等待其返回才能释放全局任务槽，不能以启动第二个工作线程伪装已取消。解码成功后模型 HTTP 使用现有 `ChatTurnRequest` 取消与传输超时。整体没有宣称硬实时 15 秒终止。手机不保证精确口播、快速动作、短暂字幕或完整动态观看；这些需求交给服务器。

## 集成接口

当前源码已接入本机附件入口：**附件和互动 → 文件**（`*/*`）选择视频，`RoleChatClient.upload` 对 `video/*` 执行 16 MiB 读取限制；`NativeChatService.request("upload", ...)` 经 `ChatVideoTransfer.importPart` 写独立缓存，返回 `video-<32位随机ID>`。UI 继续提交原有通用 `file` 附件，`ChatOneBot.validParts` 根据 `video-` 前缀转换为真正的 `video` 段，保留附件名称。不需要添加 UI 入口；现有“相册”选择器仍只接收图片，应从“文件”选择视频。

客户端上传和 Native upload 共用 `chatAttachmentMime`，对文件提供器未报告有效类型的常见视频后缀补全 MIME，避免 `.mp4` 被作为普通文件绕过视频预算。名称只用于类型提示，不代替解码时的格式、尺寸和时长验证。

随后 OneBot 出站编码受限 Base64；显式启用 `--media-origin` 的转发器将其转换为服务器可下载的短期 HTTP(S) URL，AstrBot 将消息解析为 `Comp.Video`，`video_eye` 据此分析。`get_msg` 的引用视频也执行同样转换。只直连 AstrBot、未启用媒体桥时，不能把 Base64 到达服务器当作视频插件可用。该完整链路已有源码接线，尚未进行真实手机端到端验证。

`ChatOneBot` 持有当前本机服务的 `ChatVideoCache`，目录为 `context.cacheDir/chat-video/<service-id>`。缓存实例不要共享给多个进程。`files/video-...` 路由只回读受限缓存，不访问永久附件目录；文件过期后返回明确错误。目录仅存可删除视频；普通附件和用户导出文件不属于清理范围。

`RoleChatClient.file` 接受新视频 ID：本机通过 `native.videoFile` 调用 `borrowForPlayback` 借用缓存文件；非本机服务通过带取消令牌的 HTTP 回读，响应声明长度和流式读取均限制 16 MiB，再经 `native.cacheVideo` 纳入相同的受限缓存。远端视频回读全进程最多一个，不排队，避免连续点击后同时分配多个视频缓冲区。视频不会复制进旧的 `chat-media` 无期限目录；读取完成前检查服务仍与开始时一致。本机 `request` 同样接收原始取消令牌，避免调用取消后仍完成导入并留下未引用视频。

播放交接在缓存锁内登记 2 分钟保护；远端导入通过 `importVideo(..., forPlayback = true)` 在提交文件时原子登记。保护期间不因普通 TTL 或容量驱逐删除文件，满额时拒绝新导入；不会持有文件句柄、启动定时线程或绕过 64 MiB / 24 项限制。该窗口按单调时钟到期，手机调整日期不会延长它；缓存的通常 1 小时 TTL 可延后至最近一次播放交接的两分钟窗口结束。FileProvider 只增加 `chat-video/` 受控缓存路径，以单文件只读授权交给外部播放器。用户在系统选择器停留超过两分钟、播放器延迟打开或重新打开文件的行为仍需真机验收，这个窗口不保证外部应用无限期访问。

```kotlin
// 开发接口在工作线程显式调用；messageId 必须指向本群/私聊已发送的视频消息。
// videoPart 是该消息里的 type=video 附件，id 为 upload 返回的 video-<随机ID>。
NativeChatService.get(context).analyzeVideo(
    roomId, actorId, messageId, videoPart.getString("id"), question, turn,
)
```

`importVideo` 接管并关闭流；网络流的连接必须仍由 `ChatTurnRequest.use(connection)` 管理，并设置连接/读取超时。任意阻塞 InputStream 的取消无法由缓存单独保证。远程来源的鉴权、HTTP(S) 约束、重定向/私网策略属于调用方的传输边界，不应通过向本模块传任意路径绕开。`metadata(id)` 只接受随机 32 位十六进制 ID；租约内的 `file` 仅供受信任本机解码/发送，不应直接返回给远端插件。

显式 `NativeChatService.analyzeVideo` 绑定 `room / actor / message / file`，检查角色仍是成员、消息属于本会话且已发送、该消息确有指定视频，并绑定开始时的配置 ID 与视觉模型队列。它从该角色配置的 `models.image` 取得视觉队列，可空队列转空列表，不回退到主聊天模型；同一配置原位修改或禁用视觉队列也会使旧任务失效。抽帧阶段和模型请求前后调用 `scopeCheck` 复查归属；模型 HTTP 使用原始 `turn`，取消可直接断开连接。调用过程中离开会话、撤回来源或切换配置不会接受旧结果。

辅助模块只选择显式视觉队列中第一个可用项。开发者仍应为视频分析配置独立于主聊天模型的图片模型；这里保证独立请求和上下文，没有擅自把服务器的 Provider ID 配置写进手机。应在工作线程、用户或内部功能明确要求时调用；收到视频、普通聊天和 `prepare` 不会自动触发本机分析。超限、过期、忙碌、解码失败是可读状态；取消异常继续向上传播。

OkHttp 4.12.0 的 `RealWebSocket` 发送队列硬上限为 16 MiB；直接发送 16 MiB 原始视频会因 Base64 膨胀超过这一限制并关闭连接。当前外部消息采用 8 MiB 原始 / 12 MiB JSON 预算，并在发送前检查队列余量，满时等待后续调度。限制不能靠增大 Python 端的 WebSocket 帧上限解决。依据：[OkHttp 4.12.0 RealWebSocket](https://github.com/square/okhttp/blob/parent-4.12.0/okhttp/src/main/kotlin/okhttp3/internal/ws/RealWebSocket.kt)。

## 验证边界

新增 `ChatVideoPolicyTest`、`ChatVideoCacheTest` 和 `ChatVideoTransferTest` 共 15 个回归测试源码，覆盖预算、尺寸/时长、抽样间隔、压缩写入限额、流式超限、传输不完整、取消清理、租约、容量驱逐、TTL、路径输入、孤儿临时文件、慢导入不阻塞元数据查询，以及缺失 MIME 的视频后缀补全、通用文件段恢复正确视频类型和原有音频类型优先级。播放交接测试覆盖跨 TTL、容量压力、系统时间前后调整、保护到期和提交时取消清理。实际执行了上述视频辅助模块、测试源码及 `RoleChatClient` 的 ktfmt 0.65 解析/格式检查，受控 FileProvider 路径的 XML 解析，以及限定文件的 `git diff --check`。按用户要求，本轮没有运行 Gradle/JVM/Android 测试，也没有原生编译或设备验证。实际厂商解码、温度行为、Base64 转 URL 端到端和手机可见发送入口仍需在获准编译后验收。静态格式解析不等于测试通过。

转发器传输与媒体桥的 23 项 Python 测试已由本轮主任务执行通过，覆盖合成载荷、HTTP 下载、引用返回、限额、清理、断连下载中止，以及本机网关模拟的 HEAD 405 后回退 GET 200。这只验证转发器代码，未部署到实际服务器，未经过真实 Nginx 或手机端到端测试，未让手机发送真实视频调用 `video_eye`，也未验证视频视觉模型的真实回复。

系统 API 依据：[Android MediaMetadataRetriever](https://developer.android.com/reference/android/media/MediaMetadataRetriever)、[Android PowerManager](https://developer.android.com/reference/android/os/PowerManager)。协议依据：[OneBot v11 消息段](https://github.com/botuniverse/onebot-11/blob/master/message/segment.md)。本次实际插件核对以服务器上述源码为准，未更改服务器插件或其配置。
