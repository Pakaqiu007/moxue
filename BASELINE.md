# 开源基线检查 · 2026-12-30

| 上游与本地 HEAD | 源码、许可与维护记录 | 取舍 |
|---|---|---|
| [Folio](https://github.com/allient/folio) 2f8b7f4 | Apache 2.0，12 月 28 日提交。Android Kotlin、Compose Multiplatform、Jetpack Ink、原生 InkCanvasView、前缓冲层及 R 树，PDFium、Readium、SQLite，支持中文 | 优先匹配 Android 手写。保留本地编辑器和导出模型。原版编译安装、模拟器启动通过 |
| [inklus](https://github.com/Pedroj-64/inklus) 9c7b303 | GPLv3，12 月 10 日 3.1.0。Flutter，StrokeEngine 缓存 Path 与多边形，区分压感模拟，仓库有 CI 配置 | 需要 Flutter 及平台桥，未本地编译 |
| [Saber](https://github.com/saber-notes/saber) 1dd4da6 | GPLv3，12 月 21 日提交。Flutter，双质量 Path 缓存，Onyx 相关扩展，多平台测试工作流 | 多平台能力强，本次未引入 Flutter，未本地编译 |
| [Butterfly](https://github.com/LinwoodDev/Butterfly) ea5936f | AGPLv3，另有品牌许可，12 月 28 日提交。Flutter，PenHandler 多指针状态与元素渲染分离，具有多平台构建工作流 | 画布扩展方便，本次优先原生笔迹，未本地编译 |

四个项目均查询或克隆官方 Git 仓库，备选采用稀疏检出及按需读取引擎文件。对维护情况的判断限于提交和工作流配置，未确认备选仓库最新 CI 结论。引擎评估依据源码路径和已有数据结构，未进行同机实际延迟排名。原版 Gradle 锁定 Azul 21，本机采用 Microsoft OpenJDK 21，移除了供应商限定并允许当前中文路径。运行证据见 TEST_REPORT.md。
