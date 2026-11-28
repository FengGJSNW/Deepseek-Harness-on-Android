# DSHA Lite 2 常用终端工具

Lite、Default 和 Custom 共用六个终端工具。原 Lite 的 `vi` 和 `less` 由 BusyBox 提供，`awk`、`sed`、`grep`、`find`、`diff`、`tar` 和 `unzip` 也已有 BusyBox 实现。

| 命令 | 本次提供的版本 | 用途 |
| --- | --- | --- |
| `vim` | 9.2.1352 | 编辑代码，含 Vim 运行时文件 |
| `nano` | 9.3 | 在手机终端交互编辑文本 |
| `less` | 702 | 分页阅读和搜索长输出 |
| `jq` | 1.8.2 | 查询和转换 JSON |
| `rg` | 15.1.0 | 递归搜索项目文件，Alpine 包名为 `ripgrep` |
| `file` | 5.47 | 按内容识别文件类型 |

## 创建与升级

本机留有 [arm64 APK](../dist/0.9.0/sandbox-common-tools/DSHA-0.9.0-common-tools-arm64.apk)、[Lite 镜像 ZIP](../dist/0.9.0/sandbox-common-tools/DSHA-Lite-2-Alpine-3.24.3.zip) 和 [SHA-256](../dist/0.9.0/sandbox-common-tools/SHA256SUMS.txt)。

在新版应用的 **Sandbox → 导入镜像 ZIP** 中选择新版 Lite ZIP。Alpine 3.24.3 的新实例在首次启动时自动安装基础工具。单独导入 Lite 就能在断网时完成这一步。Default、Custom 的其他可选包继续使用 DSHA Tool 或所选的官方软件源。

已有 Alpine 3.24 实例在导入新版 Lite 后，停止再启动即可补装。运行时先检查已安装的包，安装完成并保存快照后才标记完成。以后启动会跳过这次安装。暂时只有旧 Lite ZIP 时，原实例仍可使用，状态详情会显示补装提示。

新建实例没有匹配的离线包时，按既有初始化权限从对应 Alpine 分支的官方源获取，并由 guest 的 `apk` 验签。既有 Alpine 3.23 实例可在允许联网后用 `apk add vim nano less jq ripgrep file ncurses-terminfo-base` 补齐。编辑器使用 Sandbox 终端自带的 ESC、CTRL 快捷键和随包提供的 `xterm-256color` 终端描述。

## 镜像制作

单独更新 Lite 时，运行 `node scripts/prepare-sandbox-bundle.mjs --lite-only --tool-image <已发布的Tool.zip>`。构建脚本从旧 Tool 中取出两份 Alpine 官方签名索引，逐项匹配应用清单，再按这些索引取包。断网的 v86 guest 使用本地仓库安装并验证工具。随后运行 `python scripts/package-sandbox-images.py --lite-only --output <交付目录>`，生成 ZIP 并原子更新应用的 `runtime-images.json`。要单独输出清单，可指定 `--catalog <审查文件路径>`。全量重建使用 `node scripts/prepare-sandbox-bundle.mjs` 和 `python scripts/package-sandbox-images.py --output <交付目录>`，两个镜像共用一次获取的索引。

新版 ZIP 为 30,586,079 字节（29.17 MiB），原 Lite 为 13.05 MiB。新版含 22 个受 APK 清单约束的文件，包含原内核、固件、根文件系统、两个签名索引及 16 个 Alpine 包。

## 验证

- Luna 在断网的 v86 中用 `rg` 和 `jq` 检查两个目录里的 6 条 NDJSON 日志，找到 4 条错误，其中认证错误 2 条、超时和 I/O 错误各 1 条。随后用 `file` 区分 NDJSON、JSON、纯文本，并用 `less` 回读搜索结果。[任务记录](../qa/luna-work/common-tools/task.json)
- 第一个候选镜像混用了不同日期的签名索引。带 Python 的旧 Default 在安装编辑器时，由于新版索引的自动安装规则而额外请求缺失的 `python3-ndbm`。最终 Lite 与旧 DSHA Tool 的两份索引逐字节相同。Luna 在断网 v86 中从旧 Tool 装齐默认预设，再装最终 Lite 的基础工具，随后实际运行 Git、Python、pip、Node、npm 和新工具，原有顶层包清单全部保留。[Default 兼容记录](../qa/luna-work/common-tools/default.json)
- 66 项 Web 回归和 13 项定向 JVM 测试通过。定向测试覆盖旧 Lite ZIP 的兼容、缺件或伪造镜像的拒绝、基础包清单以及已有实例的安装计划。补装前会核对 `apk add --simulate` 列出的完整事务，遇到需要替换已有包或缺少归档的情况会保留原版本，并在实例状态中说明原因。
- Android 15 模拟器从应用 build 55 升到 56，既有 Lite 实例的 ID、测试文本 SHA-256、`.vimrc` 和 `.nanorc` 均保留。关闭 Wi-Fi、移动数据和实例联网后，Luna 通过实际 Sandbox PTY 用 Vim、nano 各保存一份文件。重启后读回的两份 SHA-256 与预期 UTF-8 字节一致。[升级前](../qa/luna-work/common-tools/seed.json) · [升级后](../qa/luna-work/common-tools/verify.json)
- 同一台模拟器另建了一个断网 Lite 实例。从开始准备到首次记录环境就绪用时 106.86 秒，包含一次性基础工具安装。连续两次完整重启分别用时 5.39 秒和 4.91 秒，安装标记的修改时间未变，编辑器文件的哈希均一致。[新建实例回读](../qa/luna-work/common-tools/fresh.json) · [实例时间戳](../qa/luna-work/common-tools/fresh-runtime.log)
- arm64 发布 APK 已通过 v2 验签，证书与此前的 build 56 相同。已从发布 APK 和模拟器调试 APK 取出清单并核对一致，两者均逐项匹配最终 Lite 镜像。
