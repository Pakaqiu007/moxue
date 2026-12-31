# 墨学使用指南

[返回下载](README.md) · [双开学习](#双开学习) · [AI 课堂](#上手) · [其他账号](#其他账号) · [构建](#构建)

## 双开学习与雨课堂

1. 打开一本笔记，点画笔栏分组胶囊里的 **双开**。可选另一本笔记、创建无限白板或导入 PPTX / PDF 课件。两个本子分别保存。
2. 两边共用单行画笔栏。用笔在一边落笔后，撤销、重做、翻页和圈题跟着该页走。副页标题也可以点。双击笔按键的设置两边通用。
3. 点 **AI** 在课件下方聊天。拖竖线调宽，拖横线调高。副页标题栏的 **•••** 菜单可换边、切换浮窗、复位或关闭。浮窗可以拖标题移动、拖角落调整大小。
4. **雨课堂** 现已在画笔栏分组胶囊中提供独立一键入口。选择站点并用微信扫码，只列出已选且正在上课的课程。确认入课会调用雨课堂签到接口，可能记录出勤。仅在实际上课且允许保存时使用。跟随老师翻页，自己翻页暂停跟随。仅缓存成功打开的页，断线后可从笔记库重开已缓存的页。登录状态只在内存中保存，关闭副本或退出编辑器后需重新扫码。未验证真人登录和直播联调。
5. 需要把屏幕任意区域（含当前页、PDF、双开或跨应用画面）贴入笔记时，直接点画笔栏分组胶囊里的 **截屏**，拖动任意矩形并微调四角四边后点 **贴到笔记** 即可。

## 上手

1. 在首页右上角打开 **AI 课堂**，也可在笔记画笔栏分组胶囊点 **AI** 或 **伴学**。点击 **模型**，选择 DeepSeek，粘贴自己的 Key，点 **获取模型与能力**，选择模型后 **保存为默认**。默认地址为 `https://api.deepseek.com`，默认模型为 `deepseek-flash`。API 按服务商规则计费。这里没有预置任何密钥。
2. 输入框下方可选 **按需配图**、**纯文字**、**动态演示**。默认要求模型先讲解，普通解题不主动配图。纯文字模式保留数学公式，关闭组件工具并过滤组件。图形上可上下滑动阅读，展开卡片后可自由拖动控制点。可继续追问修改图形，重要结果请自行核算。
3. 点卡片中的 **插入笔记**。用套索轻点图片，使用手柄移动或缩放，点 **打开组件** 恢复交互。调整后点 **保存到笔记** 更新静态预览及交互状态。笔记用原版的撤销和保存流程。插入公式可从新对话点 **插入公式** 输入 LaTeX。
4. 点画笔栏分组胶囊里的 **圈题**，选择 **矩形圈题**、**自由圈题** 或 **截取可见笔记**。最后一项取可见纸面，不包含右侧聊天和其他应用。核对预览后，点 **只给提示**、**逐行查错** 等快捷按钮就会连同已有输入一起发送。关联课程资料时仍须先核对引用。自定义问题可以直接输入后点 **发送 ↑**。普通套索只操作笔记。PDF 请先用 **导入为笔记本**。
5. 模型只在点击发送后收到当前问题、保留的会话上下文和选中的当次附件。切换到另一服务商前请注意现有上下文也会随下一次问题发送。附件支持图片和不超过 16000 字符的文本，图片不留在对话记录中，重新生成时需重新附图。导出 HTML 会包含模型生成的组件程序与参数，请确认内容后再分享。

拖动 AI 面板左边的绿色竖条，松手调整宽度。翻页保持当前对话，点 **新建** 可以在新页开始会话。点 **会话** 搜索标题、改名或删除。分屏中按返回键会收起课堂。

[圈题入口](evidence/question-menu.png) · [点击缩略图核对图片](evidence/inspect70.png) · [讲解方式](evidence/answer-mode.png) · [会话管理](evidence/threads.png) · [翻页后保留分屏](evidence/split-next-page.png)

### AI 扫屏背诵

在要背的那一页落笔或点一下，调整缩放，让要背的内容出现在屏幕里。点画笔栏分组胶囊里的 **扫屏背诵**，也可以点背诵工具里的 **AI 扫屏背诵**。滚动布局只取当前一页的可见部分。双开时看预览标题确认主副页。

开发版核对图片后可以选一种方式。

- **本机自动遮挡** 只在设备上识别文字，优先遮住等号右侧、定义中的短语。适合清晰课件，不需要密钥。
- **发送并自动遮挡** 将预览图、从图中识别出的候选词和背诵指令发给所选视觉模型。模型可选词或给出框的位置。使用 DeepSeek 时可选支持图片的 deepseek-flash。

轻点遮挡揭晓，位置不合适可以整批撤销。切页或原页内容变化可能取消写入。不会在后台扫屏。

本机已找到候选词时，可以点 **直接用本机结果**。如果模型连接失败、返回格式无效或等待超过 15 秒，应用自动使用这些候选词并说明来源。没有本机候选词时，视觉识别最多等待 60 秒。模型明确返回无重点时不会自动添加。点 **停止** 保留预览，点 **取消** 退出。不会自动重发，已提交的请求可能计费。

### 用多份资料复习

1. 打开 **AI → 课程资料 → 导入资料**，一次最多选 12 份。支持 PDF、PPTX、DOCX，以及 UTF-8 的 TXT、MD、CSV 和 JSON。单份上限 64 MiB、150 万字符，PDF 和 PPTX 最多 1000 页。开发版会显示处理进度，自动勾选新资料，已选满 12 份时可手动换选。以前导入过的文件直接勾选即可。
2. 开发版可点 **＋ 关联我的笔记**。改完笔记点 **同步**。勾选至多 12 份笔记和文件，点 **保存为空间**，取名后可在顶部一键换课。空间旁的 × 需再点一次确认，只删分组。
3. 输入关键词点 **搜原文**。也可关闭面板直接提问，在 **核对本轮引用** 展开片段，取消不需要的内容。**本机整理** 会离线摘录相关原句。只有 **引用并发送** 会把所选原文、名称、位置、对话上下文和已附图片发给配置的模型。
4. 点回答中的 **[1]** 或问题下的出处查看本机原文。点 **追问这段内容** 后输入问题，再核对一次。笔记来源可点 **跳到笔记这一页**。从首页课堂进入原本，在编辑器内同本翻页、跨本开副页。若页面已移动或删除，请重新同步和检索。
5. **取消关联** 只改变本会话。**移除 → 确认移除** 删除本机索引和分组中的关联，不删除原文件或笔记。聊天历史只保存引用位置等信息。另存的卡片、笔记及导出副本仍保留。

**如果找不到文字**，开发版会在本机识别无文字层的 PDF 页、笔记内的图片和缺少有效识别缓存的手写页。手写优先使用已安装的对应语言包，缺少时尝试内置中文 OCR。中文印刷体效果通常较好，潦草笔迹和公式可能误读。可在笔记中补上文字框或大纲再点 **同步**。纯图片的 PPTX 或 DOCX 可先导出 PDF 后导入。长文档逐页识别需要时间，可点 **停止导入**，已入库资料保留。

#### 学习工作台（开发版）

在课程资料底部输入专题，或留空从选中资料的不同位置抽样。每个工具都先让你核对引文。以下功能不依赖模型或网络，采用原文摘录和规则整理，抽样可能漏掉章节。

- **学习指南** 提取重点句和公式。编辑器内点 **插入文字** 写回当前页。
- **知识导图** 拖动滑块聚焦分支。点 **拖动导图** 后可上下平移，点 **恢复滚动** 继续浏览聊天。可导出 PNG、离线 HTML 或插入笔记。选中笔记里的图后点 **打开组件**。
- **专题测验** 进入苏格拉底引导。按原文填空，可先要提示再看答案，收进错题卡后按掌握程度安排复习。
- **双人复习播客** 可看字幕和带出处讲稿，切换段落与倍速。须已安装系统离线中文语音。暂停后从本段开头继续，切会话、最小化或退到后台会停止。

重开会话后点 **从本机资料重新整理** 取回最新内容。原文已删除时不能恢复，想保留特定版本请事先写入笔记或单独导出。

### 先提示，后重做

选 **苏格拉底引导**，或者圈题后选 **只给提示**、**逐行查错**。模型会收到每轮只问一步、优先指出首处错误的指令。修改手写步骤后请重新圈选，模型不会监看纸面。

开发版会把已发送的图片随本机会话保存。重开后点 **查看题图**。删除会话也会清理关联图片。旧版本已丢失的图片需要重新圈选。

点回答下的 **收进错题卡**。本次题图默认放正面，可选最近三张图，草稿可放背面。模型给出的题干、题型、错因、知识点会自动填入，可以修改。未指出错误时不推测错因。没有文字题干时保留题图，显示「看图作答」。保存后在 **错题卡** 搜题目、题型或知识点，先重做，点 **揭晓解析** 后评分。卡片图片有独立副本，删除会话后仍可复习。卸载前注意备份。临时答题框不保存。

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
- 数据保存在应用私有目录。凭据由 Android Keystore 保护。普通笔记和聊天历史没有额外加密。卸载应用会删除本地数据，请及时备份笔记。开发包仅用于调试。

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

### 正式包

在 `apps/mobile` 执行 `./gradlew :androidApp:assembleRelease -PversionCode=82 -PversionName=1.0.82 --no-configuration-cache` 构建正式版。正式包使用 `org.moxue.notes`，开发包使用 `org.moxue.notes.dev`。没有签名配置时产出未签名 APK。自行发行需用自己的 Android 签名密钥，可通过 `FOLIO_UPLOAD_KEYSTORE`、`FOLIO_UPLOAD_KEYSTORE_PASSWORD`、`FOLIO_UPLOAD_KEY_ALIAS`、`FOLIO_UPLOAD_KEY_PASSWORD` 设置，也可对已对齐的未签名包使用 apksigner。请勿上传私钥和配置文件。签名后在仓库根目录执行 `./verify-release.ps1 -Apk <已签名的 APK 路径>`，检查签名、包名、架构、调试标志和测试界面残留。

### 离线试课（仅开发包）

打开一本笔记，点画笔栏分组胶囊里的 **雨课堂 → 离线试课**。无需扫码或签到，应用会在本机保存一份[三页示例课件](apps/mobile/androidApp/src/debug/assets/rain-practice.pdf)。

1. 在第一页做批注。点 **老师翻页**，课件应切换到第二页。
2. 点副页菜单中的 **上一页** 回到第一页，再点 **老师翻页**。此时老师在第三页，你仍在第一页，可以继续写。
3. 点 **跟随** 同步到第三页。点 **老师回首页** 核对原来的批注。也可以试 **截屏** 和 **圈题**。发送给 AI 需要另行配置模型及网络。

关闭副本结束试课。再次从 **离线试课** 进入会优先复用完整的练习本。通过笔记列表打开它可以离线复习。旧版可先导入上方 PDF 练习批注和摘录。真实雨课堂仍只展示已选且正在进行的课程。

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
