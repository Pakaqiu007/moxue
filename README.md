# 墨学 · Android 手写笔记与交互课堂

基于 [Allient Folio](https://github.com/allient/folio/tree/2f8b7f48decb264a3e6e28bce8c913fc32a2fdb4) 的独立开发版，默认简体中文。开发包名为 `org.moxue.notes.dev`，可与原版并存。支持 Android 7.1 及以上，课堂需要较新的 Android System WebView。建议在平板横屏使用。

[安装包与示例（Releases）](https://github.com/Pakaqiu007/moxue/releases/latest) · [实测报告](TEST_REPORT.md) · [已知问题](TODO.md) · [开源声明与署名](NOTICE.md)

![分屏中的笔记和可调曲线](evidence/split.png)

## 双开学习 · 1.0.71-dev

[入口](evidence/desk-menu.png) · [课件和 AI 在右侧](evidence/desk.png) · [课件和 AI 在左侧](evidence/desk-left.png) · [浮窗](evidence/desk-float.png) · [带批注摘录](evidence/desk-excerpt.png)

1. 打开一本笔记作为主本，在右下角点 **双开**。选另一本笔记、创建无限白板、导入本地 PPTX / PDF，或进入 **雨课堂**。课件和草稿会在笔记库中独立保存。
2. 点 **AI** 可在同一侧上方看课件、下方聊天。拖竖线调宽，拖横线调高，松手应用。用副本标题栏 **靠左 / 靠右** 整组换边，点 **浮窗** 后拖标题移动、拖右上角三角调整大小。点 **停靠** 回到分栏。浮窗仅在编辑器内显示。
3. 直接用笔写，副本工具栏可横滑，支持换笔、橡皮、撤销、重做、复位、手指写。**摘到主本** 会把整页和批注合成一张可移动图片，白板则截取当前视野。**圈题** 可选矩形、自由圈选或当前可见内容，先检查缩略图，再决定是否发给模型。
4. 雨课堂选择站点并用微信扫码，只列出已选且正在上课的课程。确认入课会调用雨课堂签到接口，可能记录出勤。仅在实际上课且允许保存时使用。跟随老师翻页，自己翻页暂停跟随。仅缓存成功打开的页，断线后可从笔记库重开已缓存的页。登录状态只在内存中保存，关闭副本或退出编辑器后需重新扫码。未验证真人登录和直播联调。

本版本移植了 [course_helper](https://github.com/AneryCoft/course_helper/tree/d9dc834962dd72fac09d2efb944bf8643bf7c84e) 的雨课堂课件流程。组合发行版采用 [GPLv3](LICENSE-course_helper-GPL-3.0.txt)，保留原组件许可与 [署名](NOTICE.md)。对应源码见 [Releases](https://github.com/Pakaqiu007/moxue/releases/latest) 中的 `Moxue-source.zip` 或本仓库源码。

## 上手

1. 在首页右上角打开 **AI 课堂**，也可在笔记右下角点 **AI**。点击 **模型**，选择 DeepSeek，粘贴自己的 Key，点 **获取模型与能力**，选择模型后 **保存为默认**。默认地址为 `https://api.deepseek.com`，默认模型为 `deepseek-flash`。API 按服务商规则计费。这里没有预置任何密钥。
2. 输入框下方可选 **按需配图**、**纯文字**、**动态演示**。默认要求模型先讲解，普通解题不主动配图。纯文字模式保留数学公式，关闭组件工具并过滤组件。图形上可上下滑动阅读，展开卡片后可自由拖动控制点。可继续追问修改图形，重要结果请自行核算。
3. 点卡片中的 **插入笔记**。用套索轻点图片，使用手柄移动或缩放，点 **打开组件** 恢复交互。调整后点 **保存到笔记** 更新静态预览及交互状态。笔记用原版的撤销和保存流程。插入公式可从新对话点 **插入公式** 输入 LaTeX。
4. 点笔记右下角的 **圈题**，选择 **矩形圈题**、**自由圈题** 或 **截取可见笔记**。最后一项取可见纸面，不包含右侧聊天和其他应用。核对预览后选择讲解、检查、演示等操作或输入自己的问题，再点 **发送 ↑**。普通套索只操作笔记。PDF 请先用 **导入为笔记本**。
5. 模型只在点击发送后收到当前问题、保留的会话上下文和选中的当次附件。切换到另一服务商前请注意现有上下文也会随下一次问题发送。附件支持图片和不超过 16000 字符的文本，图片不留在对话记录中，重新生成时需重新附图。导出 HTML 会包含模型生成的组件程序与参数，请确认内容后再分享。

拖动 AI 面板左边的绿色竖条，松手调整宽度。翻页保持当前对话，点 **新建** 可以在新页开始会话。点 **会话** 搜索标题、改名或删除。分屏中按返回键会收起课堂。

[圈题入口](evidence/question-menu.png) · [点击缩略图核对图片](evidence/inspect70.png) · [讲解方式](evidence/answer-mode.png) · [会话管理](evidence/threads.png) · [翻页后保留分屏](evidence/split-next-page.png)

### 把纸张拖到一边

点左侧放大镜下的缩放百分比，打开 **自由拖动纸张**。也可以从 **更多 → 手势** 开启。单页布局下用双指往任意方向拖，松手保留当前位置。关闭「用手指书写」后也能单指拖。此时用顶部箭头翻页，点右上角 **重置** 恢复居中和默认缩放。滚动布局可左右拖动整列纸张，上下依然滚动。开关默认关闭，会记住设置，重新打开单页时从初始位置开始。

[开关位置](evidence/free-pan-setting.png) · [单页拖动](evidence/free-pan.png) · [分屏拖动](evidence/free-pan-split.png)

### 用 DeepSeek 看题

在 **模型** 里选择 DeepSeek 的 `deepseek-flash`，确认 **模型支持图片** 已勾选，点 **保存为默认**。按 [官方模型表](https://api-docs.deepseek.com/zh-cn/quick_start/pricing)，`deepseek-v4-pro` 暂不支持图像理解。更新旧版后请检查已保存的配置。

### OPPO Pencil 2

在笔记中打开 **更多 → 手势 → 笔按键**，把 **双击按键（OPPO Pencil 2）** 设为 **AI 圈题（笔记）**，双击进入矩形圈题，再次双击取消。旧的 **套索** 绑定不会自动改动。单击对应 **主按键（蓝牙笔）**，不想单击翻页可选 **无**。双击默认关闭，设置动作后两次短按松开间隔需在 350 毫秒内，单击等待相同时长。独立 PDF 阅读器没有圈题功能。

## 其他账号

- OpenAI 使用官方 API Key、公开模型列表与 Responses API。普通 API 列表可能只返回模型名，按服务商说明设置图片与推理选项。兼容接口填写可信的 HTTPS 根地址，通常以 `/v1` 结尾，实际请求追加 `/models` 或 `/chat/completions`。更改地址会清空待保存的密钥。
- ChatGPT 选项使用系统浏览器中的 **Continue with ChatGPT**。授权后返回应用，选择当前账户可见模型再保存。仅适用于满足官方条件的账号及开源本地使用。没有假定订阅提供搜索、文件库、代码执行等工具。真实用户授权尚待验证。
- 如果浏览器一直转圈，切回墨学的「模型 → ChatGPT」查看进度。若还在等浏览器，点「停止等待」，关闭旧授权标签，从应用重新开始一次，在同一设备的最新授权页操作。平板可让墨学和浏览器并排显示，保持设置窗口打开。墨学等待最多 5 分钟，服务端会话也可能提前失效。若已登录但模型列表为空，点「获取模型与能力」。请勿复制、分享或粘贴回调网址。
- 上下文限制按字符计数，推理强度默认留空。工具调用默认关闭，使用 Markdown 中的 widget 块。不能识别图片时切换到支持图片的模型。
- 数据保存在应用私有目录。凭据由 Android Keystore 保护。普通笔记和聊天历史没有额外加密。卸载应用会删除本地数据，请及时备份笔记。此版本为调试签名，不适合放置高度敏感内容。

## 构建

需要 JDK 21、Android SDK Platform 37.2、Build Tools 37.0.0、platform-tools。配置 JAVA_HOME、ANDROID_HOME 并接受所用 SDK 许可。Windows PowerShell 从仓库根目录运行以下命令。Gradle Wrapper 锁定 9.9.4，首次下载依赖需要联网。

```powershell
Set-Location apps/mobile
.\gradlew.bat :androidApp:assembleDebug --no-configuration-cache --max-workers=6
.\gradlew.bat :shared:testAndroidHostTest :link:test --no-configuration-cache
adb install -r androidApp/build/outputs/apk/debug/androidApp-debug.apk
```

Android Studio 打开 apps/mobile。请保留根目录相对位置的 packages/viewer/built。Android 课堂资产已打包，通常无需 Node。修改课堂后先用 Node 24 在 classroom 执行以下命令，再编译 APK。浏览器测试默认使用 Windows Chrome，可通过 CHROME 指定其他 Chromium 可执行文件。

```powershell
npm.cmd ci
node build.mjs
node test.mjs
```

经授权的真实 API 验证可在 classroom 运行 `node live.mjs`，从进程环境 DEEPSEEK_API_KEY 或交互终端读取，产生费用。随后运行 `node replay.mjs`。实际回复写入忽略目录 .work，勿提交。具体结果和测试边界见 [TEST_REPORT.md](TEST_REPORT.md)。

## 鸣谢与开源项目

本项目离不开以下优秀开源项目与社区贡献者的工作，特此致谢并声明来源：

- **[Allient Folio](https://github.com/allient/folio/tree/2f8b7f48decb264a3e6e28bce8c913fc32a2fdb4)**（Apache License 2.0，by Allient and contributors）：本项目基于 Folio 独立二次开发，保留其原生 Android 手写笔记引擎、页面管理、离线存储、PDF/EPUB 阅读器、空间索引及共享 KMP 模块。本项目为独立分支，并非 Allient 官方发行版；原项目说明与致谢完整保留在 [FOLIO.md](FOLIO.md)。
- **[course_helper](https://github.com/AneryCoft/course_helper/tree/d9dc834962dd72fac09d2efb944bf8643bf7c84e)**（GPLv3，by AneryCoft and contributors）：雨课堂课件适配流程（`RainClass.kt`）基于该项目移植并改写为 Kotlin。
- **客户端与文档依赖**（承接自 Folio 及新增网络层）：[Jetpack Ink](https://developer.android.com/jetpack/androidx/releases/ink)、[Compose Multiplatform](https://www.jetbrains.com/compose-multiplatform/)、[Readium](https://readium.org)、[PdfiumAndroid](https://github.com/barteksc/PdfiumAndroid)、[PdfBox-Android](https://github.com/TomRoush/PdfBox-Android)、[ML Kit](https://developers.google.com/ml-kit)、[zstd-jni](https://github.com/luben/zstd-jni)、[OkHttp](https://square.github.io/okhttp/) 与 [Okio](https://square.github.io/okio/)（Apache 2.0），以及 [Geist](https://vercel.com/font) 字体。
- **AI 交互课堂依赖**：[KaTeX](https://katex.org/)（MIT）、[marked](https://github.com/markedjs/marked)（MIT）、[DOMPurify](https://github.com/cure53/DOMPurify)（Apache 2.0 / MPL 2.0）、[html2canvas](https://html2canvas.hertzen.com/)（MIT）、[quickjs-emscripten](https://github.com/justjake/quickjs-emscripten) 与 [QuickJS](https://bellard.org/quickjs/)（MIT）。完整第三方许可文本见 [classroom/NOTICE.txt](apps/mobile/androidApp/src/main/assets/classroom/NOTICE.txt)。

## 许可

- 基于 `course_helper`（GPLv3）移植的雨课堂模块与其余代码组成的**组合发行版**采用 [GPLv3](LICENSE-course_helper-GPL-3.0.txt) 发布，并随 Release 提供对应源码。
- 保留上游 Folio 的 [Apache 2.0](LICENSE)、[上游说明](FOLIO.md)、[版权与改动记录](NOTICE.md) 及各依赖组件原有许可。
- 本项目侧重 Android，保留共用 KMP 模型、空间索引、桌面阅读模块；Windows 编辑与课堂宿主尚未实现。
