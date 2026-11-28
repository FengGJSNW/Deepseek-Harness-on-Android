# 代码排版与文件边界

本次整理只调整排版、拆分界面声明和共享主题引用，保留原有界面与 Agent 行为。

## 规则

- Kotlin / Gradle Kotlin DSL：4空格缩进，目标行宽100；多参数调用、Modifier链和多条语句按结构换行。
- JS / TypeScript：2空格缩进，目标行宽100；Python：4空格缩进，目标行宽100。
- SVG路径、网址和完整原文等不可随意拆开的数据，允许超过行宽。
- 一个界面文件对应一个主要职责。页面共享组件放 UiComponents.kt，共享视觉放 WhaleDesign.kt；常调尺寸放 UiTuning.kt。
- 自动生成的 AppIcons.kt 通过 scripts/draw-ui-icons.py 修改；harness.js 通过 web/ 与 npm run build 更新。

## 命令

先完成 README 中的开发环境准备和 npm ci，然后：

```powershell
.\scripts\format-code.ps1
.\scripts\format-code.ps1 -Check
```

也可运行 npm run format / npm run format:check。-Check 不改源码，可用于提交前检查。没有接入构建时自动改写，避免 Android Studio 编译过程中更改正在编辑的文件。

固定工具：[ktfmt 0.65](https://github.com/Kotlin/ktfmt/releases/tag/v0.65)，Kotlin语言风格；[Prettier 3.9.10](https://prettier.io/docs/cli)；Black 26.10.1。Prettier 在 package-lock.json 中固定；其余工具缓存于工程 .tmp/format-tools，ktfmt 下载文件按官方发布SHA256校验，不进入APK或源码ZIP。

## 本次拆分

原 FishApp.kt 中的23个顶层函数按职责分配到10个界面文件，保留函数体、回调与 remember 所在位置，只将跨文件入口改为 internal。原有短颜色别名统一引用 WhaleDesign.kt 的同值命名。

详细入口见 [SOURCE-MAP.md](SOURCE-MAP.md)。此前的旧版一次性改写脚本归档为 scripts/history/*.py.txt，防止误运行旧脚本覆盖当前组件。
