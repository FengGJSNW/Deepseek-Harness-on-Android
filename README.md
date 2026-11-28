<div align="center">
  <img src="app/src/main/res/drawable-nodpi/whale_chibi_expanded.png" width="130" alt="DSHA">

# DSHA

**Deepseek Harness on Android · 轻量的 Android AI 工作与聊天空间**

Android 11+（API 30+） · ARM64 · **0.9.0 alpha 1** · [下载此预览版](https://github.com/FengGJSNW/Deepseek-Harness-on-Android/releases/tag/v0.9.0-alpha.1)
</div>

## 界面预览

以下为 0.9.0 alpha 1 原生界面的模拟器截图。会话、用量与连接均为离线示例，不包含真实账户、密钥或私人聊天。

| Work 聊天 | Chat 角色聊天 | 沙箱与镜像 |
| :---: | :---: | :---: |
| <img src="docs/screenshots/work.png" width="250" alt="Work 聊天与 Markdown"> | <img src="docs/screenshots/chat.png" width="250" alt="Chat 角色聊天"> | <img src="docs/screenshots/sandbox.png" width="250" alt="沙箱镜像管理"> |

| 用量信息 | API 管理 | 设置 |
| :---: | :---: | :---: |
| <img src="docs/screenshots/usage.png" width="250" alt="用量统计"> | <img src="docs/screenshots/api.png" width="250" alt="API 连接管理"> | <img src="docs/screenshots/settings.png" width="250" alt="设置"> |

| 创建角色 | 关于 DSHA |
| :---: | :---: |
| <img src="docs/screenshots/create-role.png" width="250" alt="创建角色"> | <img src="docs/screenshots/about.png" width="250" alt="关于 DSHA"> |

## 能做什么

- **Work**：模型对话、规划与审查、项目文件、文件预览、任务过程、工作副本与变更审阅。支持多连接和模型配置，工具调用受工作模式与用户授权约束。
- **Chat**：角色、人格配置、群聊、@、双击头像戳一戳、图片、语音、Emoji 和自定义表情包；也可通过 OneBot 连接外部机器人。自定义表情从系统照片选择器导入。
- **记忆与技能**：全局及项目记忆、按关键词检索的长记忆、内置任务技能、MCP 与扩展。记忆由 Agent 按需调用工具更新，不承诺每轮强制学习；用户可查看、编辑和清除。
- **用量与模型**：按会话、日期和模型查看用量；配置首选模型、回退顺序与能力。第三方接口的实际能力由服务端决定。
- **可选沙箱**：DSHA Lite 2 提供 Alpine Linux 环境，DSHA Tool 提供按需安装的开发工具；镜像、独立磁盘和授权集中管理。不需要沙箱时可只使用聊天。
- **手机与网络工具**：普通终端、Shizuku、Root、无障碍操作、浏览器和内置 FlClash。对应功能分别授权，Linux 虚拟机内的 root 不是 Android 系统 root。

项目保持轻量，不以完整桌面 IDE 或通用云开发平台为目标。

## 安装与部署

从 [0.9.0 alpha 1 发布页](https://github.com/FengGJSNW/Deepseek-Harness-on-Android/releases/tag/v0.9.0-alpha.1) 下载：

| 文件 | 用途 |
| --- | --- |
| `DSHA-0.9.0-alpha.1-arm64.apk` | 手机安装包，Android 11 及以上、ARM64 |
| `DSHA-Lite-2-0.9.0-alpha.1.zip` | 可选 Linux 基础镜像 |
| `DSHA-Tool-0.9.0-alpha.1.zip` | 可选工具镜像，配合 Lite 2 使用 |
| `DSHA-OneBot-0.9.0-alpha.1.zip` | 普通 Python OneBot 转发服务与网页设置，不提供 Docker 包 |
| `DSHA-0.9.0-alpha.1-source.zip` | 宿主及嵌入组件的对应源码 |
| `SHA256SUMS.txt` | 下载校验值 |

安装后自行配置模型 API；沙箱 ZIP 在 **设置 → 沙箱 → 配置** 中导入。相同发布签名的旧版本可覆盖安装；自行编译的 Debug 签名与发布版不同。

转发服务要求 Python 3.10+，网页管理默认只监听服务器回环地址。用 SSH 转发后，在本机浏览器访问 `http://127.0.0.1:6290`。安装、systemd、TLS 和转发说明见 [OneBot 部署指南](integrations/onebot-relay/README.md)。

沙箱使用 v86 的 32 位 x86 软件模拟，不提供 Docker 或 GPU 加速，性能取决于手机。兼容性审查记录与验证范围见 [0.9.0 alpha 1 发布说明](docs/RELEASE-0.9.0-alpha.1.md)。

## 从源码构建

需要 Node.js 24、JDK 21、Android SDK 37、NDK 28.2.13676358、CMake 3.22.1。FlClash 还需要锁定版本的 Flutter、Go、Rust，见 [集成说明](integrations/README.md)。设置 `JAVA_HOME`、`ANDROID_HOME` 与所需工具的 PATH；不要把本机路径或签名密钥提交到仓库。

```powershell
npm ci
node scripts/setup-upstream.mjs
pwsh scripts/setup-flclash.ps1
pwsh scripts/build-flclash.ps1
npm run build
.\gradlew.bat :app:assembleDebug
```

可选完整验证入口为 `npm run verify`。构建的 Debug APK 位于 `app/build/outputs/apk/debug/`。发布密钥不随源码分发；签名与构建细节见 [开发说明](docs/DEVELOPMENT.md)。镜像可用 `node scripts/prepare-sandbox-bundle.mjs` 与 `python scripts/package-sandbox-images.py --output <目录>` 单独制作。

## 致谢与许可

感谢 [DeepSeek Harness](https://github.com/deepseek-ai/deepseek-harness)、[FlClash](https://github.com/chen08209/FlClash)、[prism_ui](https://github.com/chen08209/prism_ui)、[Mihomo](https://github.com/MetaCubeX/mihomo) 和其他依赖的作者。DSHA 是独立项目，与 DeepSeek 官方没有隶属关系。

自有代码沿用 [GPL-3.0-only](LICENSE)。第三方代码、字体及美术分别遵守原有许可；鲸娘等美术素材不因代码开源而扩大授权。具体来源、修改及许可见 [NOTICE](NOTICE.md)、[集成说明](integrations/README.md) 和随包来源文件。

## 声明

**Deepseek Harness on Android（DSHA）是由个人开发者独立开发和维护的开源项目，目前仍处于早期开发阶段。** 由于个人时间、精力及测试设备有限，软件可能存在 Bug、功能缺失、兼容性问题或其他未预见的风险，无法保证所有功能的稳定性、安全性与及时维护。

欢迎通过 GitHub Issues 反馈问题、提出建议或提交改进方案。开发者会在时间和能力允许的情况下逐步处理，但不承诺具体的修复时间、更新频率或持续维护义务。

在 **v1.0.0** 版本发布前，**所有版本皆为开发测试与探索的版本**，功能缺失、混乱与不稳定在所难免，见谅。

### 使用风险与责任

- **Shell / Root 权限**：本软件提供 Shell、Shizuku、Root 等高级系统操作能力。相关功能可能修改系统文件、执行命令或访问敏感数据。用户应充分理解操作风险，并自行决定是否授予相关权限。因用户自行执行命令、不当配置、授权 Agent 执行危险操作等造成的设备异常、数据丢失、系统损坏或其他损失，由用户自行承担相应责任。
- **自动化与 Agent 行为**：本软件包含由 AI Agent 调用工具、执行任务及操作设备的功能。AI 生成的内容和操作可能存在错误，用户应自行审查高风险操作并合理控制权限。开发者不保证 AI 行为的准确性、可靠性或安全性。
- **FlClash 与网络功能**：本项目集成了开源项目 FlClash 及相关网络代理功能。相关功能仅作为通用网络技术工具提供，不代表开发者鼓励、支持或授权任何违法违规用途。用户应自行了解并遵守所在国家或地区的法律法规。因用户自行配置、使用网络代理或访问相关服务而引发的法律责任及其他后果，应由实际行为人依法承担。
- **第三方服务**：本软件涉及第三方模型 API、网络服务及开源组件。相关服务的可用性、收费政策、隐私处理及使用限制由对应服务提供方决定，用户应自行遵守其服务条款。

### 第三方版权与素材

本项目使用或参考了部分第三方开源代码、UI 组件、字体、图片及其他美术素材。开发者尊重原创作者的知识产权，并尽可能在项目中保留相关许可及来源说明。

如您认为本项目中的任何内容侵犯了您的合法权益，欢迎通过 GitHub Issues 联系开发者，并提供相关作品及权利归属信息。经核实后，开发者将在合理范围内尽快删除、替换相关素材或采取其他适当措施。

项目中第三方组件的使用、修改及再分发仍应遵守其原有开源许可证，具体信息请参阅 [NOTICE.md](NOTICE.md) 及相关许可文件。

### 其他说明

本软件按**“现状”（AS IS）**提供，不附带任何明示或默示的担保，包括但不限于适销性、特定用途适用性及不侵权保证。

**在适用法律允许的最大范围内**，开发者不对因使用或无法使用本软件而产生的直接或间接损失承担超出法律规定的责任。本声明不排除或限制依法不得排除或限制的责任。

下载、安装或使用本软件前，请充分了解相关功能及潜在风险。
