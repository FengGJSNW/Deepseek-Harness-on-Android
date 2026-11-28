DSHA (Deepseek Harness, formerly DeepSeek Mobile) is an independent Android adaptation, not an official DeepSeek app.

The embedded FlClash component includes the original Flutter UI, prism_ui controls,
Android VPN service and Mihomo core at the revisions in `integrations/flclash.lock.json`.
Host integration changes are recorded in `integrations/flclash.patch` and
`integrations/android/`. FlClash's GPL-3.0 license is included in the APK at
`assets/licenses/FlClash-GPL-3.0.txt`; original component licenses are retained in
the corresponding source bundle. See `integrations/README.md` for build instructions.

It embeds unmodified source modules from [DeepSeek Harness](https://github.com/deepseek-ai/deepseek-harness), pinned in `upstream.lock.json`, under the MIT license. Included modules cover Cordis, the agent loop, session store and projections, LLM service, system prompt, tool registry and native tool executor, plus the upstream browser AsyncLocalStorage implementation. See `build-inputs.json` for the exact bundled source inputs and `app/src/main/assets/HARNESS-LICENSE.txt` for the upstream license.

The JavaScript bundle also includes Zod (MIT); its license is in `app/src/main/assets/ZOD-LICENSE.txt`. Android dependencies include Kotlin standard libraries (Apache 2.0) and kotlinx.coroutines (Apache 2.0). AndroidX Test dependencies are used only in the separate test APK.

Android credential storage, UI, HTTPS transport, image projection, accessibility tools, lifecycle control and the 0.4.0 terminal/policy backends are implemented by this project. The upstream desktop terminal, filesystem, MCP, marketplace, and other desktop plugins are not included. No upstream source files are modified by the build.


The native interface uses AndroidX Jetpack Compose / Material 3 (Apache 2.0).

Historical pre-0.3.1 artwork (no longer used): **YunYueSama**, https://github.com/YunYueSama/codex-deepseek-pet . Source file `assets/whale/portrait.png`, included unchanged as `whale_chibi.png` (render-time scaling only). Copyright (c) 2026 YunYueSama. Full custom attribution license is bundled as `CHIBI-LICENSE.txt`, asset scope as `CHIBI-ASSET-LICENSE.md`, and provenance/hash as `CHIBI-SOURCE.json`. The author's license applies to contributions they can authorize; underlying community reference and other third-party rights are not expanded. No official DeepSeek endorsement is implied.


## 0.3.1 哦鲸鲸

当前宠物图片取自 https://github.com/MeteorNOX/DeepSeek-Balance-Whale-Widget 的 assets/DSniang1.png，固定提交 5247dd6813d6e4430728f39ccc63d43cda046022。上游 PROVENANCE 明确 assets 美术不适用 MIT，按 as-is 提供；完整说明随 APK 保存在 WHALE-PROVENANCE.md，哈希在 WHALE-SOURCE.json。点击动效与文字气泡为 Android 原生实现，部分台词参考该项目；保留上游代码 MIT 声明 WHALE-CODE-LICENSE.txt。此前 YunYueSama 形象已替换，旧署名仅记录历史版本来源。

AppIcons.kt 和 assets/icons/*.svg 为本项目自绘矢量图标，不复制系统或 Material 图标资源。

## 0.3.7 推理滑杆参考

原生 Compose EffortRail 参考 Bai-2008/dsh-better-panel（原 a-better-dsh-codex-effort-slider）固定提交4f798ffcecf17d52cd15aaa617124c21b9784c12 的轨道比例、换档判定、缓动、渐变和星尘算法，并为 Android 增加拖动预览/松手提交、无障碍及生命周期处理。保留两组上游贡献者版权与完整 MIT 许可，随 APK 保存为 EFFORT-SLIDER-LICENSE.txt；来源记录在 EFFORT-SLIDER-SOURCE.json。未导入桌面插件的宿主接线或其 SVG 图标；模型/API映射继续使用本项目原实现。


## 0.3.2 陪伴素材

小窝中的连续动画与表情来自 aigengtu.com/games/pet 链接的 PC2005-cloud/dsh-pet，固定提交 f8fc9a8a18dafb9b3545b56b701ad7bc0fce2e89。素材来源、格式转换与非商用范围见 app/src/main/assets/COMPANION-SOURCES.md；保留代码许可 COMPANION-CODE-LICENSE.txt。主形象仍为 MeteorNOX 的指定哦鲸鲸，未使用生成工具重新绘制。

## 0.3.3 统一视觉

功能 SVG 与 Compose ImageVector 均来自 scripts/draw-ui-icons.py 的手写路径，没有导入系统或 Material 图标库。装饰与选择控件由本项目绘制。人物不做重新生成或手绘改造；新增五张 Q 版女仆鲸鱼娘原图，活动小册共九张，来源与资源哈希见 COMPANION-SOURCES.md 和 COMPANION-MANIFEST.json。旧的非女仆“厉害了我的鲸”已移出 APK，任务结束改用女仆贴纸。

## 0.3.4 原图扩边

用户明确授权后，使用 Codex 内置 image_gen 对指定 MeteorNOX 哦鲸鲸图片扩展右侧头发与下方女仆装轮廓，透明衍生图为 whale_chibi_expanded.png。它保留半眯眼、呆毛、头饰、发型、蝴蝶结与配色等角色特征，但生成编辑不保证原区域像素完全相同。未覆盖原始 whale_chibi.png；圆形聊天头像继续使用原图，桌宠与悬浮球使用扩边图。来源、哈希、编辑范围与完整提示词随 APK 保存在 WHALE-OUTPAINT.json / WHALE-OUTPAINT-PROMPT.txt。不扩大原图许可范围，也不将衍生美术声明为 MIT 或完全原创。按下/松开音效来自同一上游固定提交的 Ya1.mp3 / Ya2.mp3，文件原样保留，见 PET-SOUNDS-SOURCE.json。
# 0.4.0 终端依赖

- Shizuku API / Provider 13.1.5，RikkaW，MIT：[源码与许可](https://github.com/RikkaApps/Shizuku-API)。完整许可随APK保存在 `assets/SHIZUKU-API-LICENSE.txt`。
- libsu service/core 6.0.0，topjohnwu，Apache-2.0：[源码与许可](https://github.com/topjohnwu/libsu)。完整许可随APK保存在 `assets/LIBSU-LICENSE.txt`。
- 应用终端图标为本项目手写SVG/Compose路径，不引用系统图标。终端解析器、内置文件终端及原生隔离代码为本项目实现。
- 测试用Shizuku管理器APK仅安装到E盘已有模拟器；未嵌入交付APK或源码压缩包。来源版本与SHA256见 `qa/terminal/shizuku-source.json`。



## 连续圆角几何

`ContinuousShape.kt` 的圆角肩部和圆弧参数参考 [phamfoo/figma-squircle](https://github.com/phamfoo/figma-squircle)，固定提交 `45622dc2e9b23d69a44be673d15d1152c50df8d8`，Copyright (c) 2021 Tien Pham，MIT。完整许可随 APK 保存在 `assets/CONTINUOUS-CORNER-LICENSE.txt`，来源见同目录 `CONTINUOUS-CORNER-SOURCE.json`。采用 Figma 官方 iOS 60% smoothing 预设；不包含 Apple 系统图形素材或私有代码。滑竿端帽继续使用标准圆弧。

## Native Markdown (0.7.2)

CommonMark Java 0.24.0 with its GFM tables, strikethrough, autolink and task-list extensions (BSD 2-Clause); Coil 2.7.0 (Apache 2.0). License texts are bundled in app/src/main/assets/MARKDOWN-LICENSES.txt and displayed in Settings > About > licenses. These dependencies are retrieved from Maven Central at their pinned versions.


## 0.8.0 Runtime、终端、数学与字体

- v86 0.5.473：BSD-2-Clause，完整许可随 APK 保存在 `assets/linux/v86-LICENSE.txt`。运行的 Linux kernel、BIOS、Alpine rootfs 不嵌入 APK，由 `RuntimeArtifacts.kt` 的固定 URL、长度及 SHA-256 校验下载；其上游许可适用于相应运行镜像。
- 本项目 Linux-only fork/PTY broker 从 `runtime/guest/dsha-guest.c` 构建；静态 musl 的版权与完整声明保存在 `assets/linux/musl-LICENSE.txt`。Zig 0.15.2 编译器从官方固定压缩包获取，不随 APK/源码包打包。
- xterm 6.0.0 / addon-fit 0.11.0：MIT，完整许可保存在 `assets/console/xterm-LICENSE.txt`、`assets/console/fit-LICENSE.txt`。
- KaTeX 0.19.1：MIT，代码及随附数学字体许可保存在 `assets/math/`。公式只使用本地资源，不加载远程脚本。
- Source Sans 3、Source Serif 4、JetBrains Mono、Noto Sans SC、Noto Serif SC：SIL OFL 1.1，原样再分发，固定 Google Fonts revision `2fe1e8c6b137fb13041a7cfca6fdcd8a910ea4dc`；每个字体的来源、SHA-256 和许可文件见 `assets/fonts/manifest.json`。未打包 Anthropic 专有字体，“Anthropic 风格”是上述合法字库的角色组合。ROM 字体仅在本机读取使用，不复制进 APK。


## 0.8.0.1 UI 参考

用户提供的网页快照只作本地视觉测量参考。APK 不提取或打包 Anthropic 专有字体，沿用已有 OFL 字库。新增 Code、Download 图标由 `scripts/draw-ui-icons.py` 的手写24单位路径生成；阅读、表格与折叠交互为本项目 Compose/CSS实现。

头像遮罩的外轮廓取自 [Lobe Icons](https://github.com/lobehub/lobe-icons) 的 OpenAI、DeepSeek 图标，许可见 APK 中的 licenses/Lobe-Icons.txt。


## 0.9.0 设置流体背景与玻璃预览

设置背景直接移植 ReChronoRain/HyperCeiler，固定提交 `79ddb292acc29007705d0e08bb047443c49ca66f` 的 BgEffectDataManager、BgEffectPainter、BgEffectController 与 bg_frag.glsl。Copyright HyperCeiler contributors；移植代码沿用 AGPL-3.0，完整许可随源码和应用资源保存为 `app/src/main/assets/licenses/HyperCeiler-AGPL-3.0.txt`。修改点、源码链接与对应文件见 `docs/LIQUID-GLASS-090.md`；包含该移植的版本应随发布提供适用许可及相应完整源码。

`glass_preview_rainbow.png` 为用户授权使用内置 imagegen 生成的原创材质测试照片，不是 Apple 截图裁剪。提示词、SHA-256、用途见同一设计记录；用户提供的彩色色条仅位于测试资源，不进入 APK。
