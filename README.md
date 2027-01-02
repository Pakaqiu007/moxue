<div align="center">

# 墨学

在安卓平板上，写完即讲，纸面原位 AI 伴学。一边看课件，一边打草稿，随时截屏贴笔记。

<a href="https://github.com/Pakaqiu007/moxue/releases/latest/download/Moxue.apk"><img src="docs/moxue-download.svg" width="326" alt="下载最新正式版 Android 安装包（Moxue.apk）"></a>

**[最新发布 · Releases](https://github.com/Pakaqiu007/moxue/releases/latest)**　·　[历史版本](https://github.com/Pakaqiu007/moxue/releases)　·　[使用指南](GUIDE.md)　·　[反馈问题](https://github.com/Pakaqiu007/moxue/issues)

</div>

![墨学主视觉 · 写完即讲，纸面原位 AI 伴学](docs/promo/01-hero-skydive.png)

**安装**　点上方绿色按钮，下载后打开 `Moxue.apk`。支持 Android 7.1 及以上，建议平板横屏使用。手写笔记与离线转写可完全本地离线运行，AI 伴学与课堂需自行配置服务商 API Key。

> **用过开发版？** 正式版（`org.moxue.notes`）与开发版（`org.moxue.notes.dev`）可并存安装，笔记不会自动迁移。请保留旧版，先备份并在新版确认笔记完整，再考虑卸载。

## 墨学 v1.0.101

[下载正式安装包 Moxue.apk](https://github.com/Pakaqiu007/moxue/releases/latest/download/Moxue.apk)　·　[对应源码 Moxue-source.zip](https://github.com/Pakaqiu007/moxue/releases/latest/download/Moxue-source.zip)　·　[查看更新](CHANGELOG.md)

已有正式版可先备份，再直接覆盖安装。正式版使用 `org.moxue.notes`，开发版使用 `org.moxue.notes.dev`，两边的笔记库相互独立。请保留原应用和备份，核对笔记后再整理旧文件。

- **应用内更新**　启动时检查 GitHub 正式版，也可在「偏好设置 → 关于 → 检查更新」手动查看。下载后核对安装包、版本和签名，再由 Android 提示安装。
- **多栏学习**　拖动标签并排查看讲义和笔记。屏幕宽度允许时最多可开四栏，还能用悬浮草稿纸演算。
- **书写与整理**　双指和三指轻点可分别设置快捷操作。改进缩放与滚动，支持调整图片贴纸、查看页面缩略图和添加自定义目录。
- **资源站与考前组卷**　在 AI 课堂从「来源」进入资源站，导入真题和讲义。选好资料和错题薄弱点，核对发送范围后生成仿真卷，可写入画布手写练习。

从 1.0.100 升级时，如果启动后没有提示，请打开 **偏好设置 → 关于 → 检查更新**。自动检查间隔为 12 小时，手动检查可随时发起。点 **立即更新** 后，如系统要求授权，请按提示允许墨学安装应用，返回后在系统安装界面确认。

## 核心亮点（v1.0.101）

| 想做什么 | 从这里开始 |
| --- | --- |
| 纸面原位 AI 伴学 | 在画笔栏分组胶囊点 **伴学**，弹出五模式悬浮条：**直接解答 / 分步提示 / 画图演示 / 教下一步 / 检查纠错**。在「展示方式」选择 **纸面贴行批注** 或 **卡片查看**，也可将讲解贴到页面或插入新页。 |
| 整屏任意矩形截屏 | 在画笔栏分组胶囊点 **截屏**，应用内免系统弹窗秒截，自由拖动任意矩形及四角四边微调，一键 **贴到笔记**（支持移动、缩放、撤销与持久化），并支持 **跨应用截屏** 与 **剪贴板贴图**。 |
| 一键直达雨课堂 | 在画笔栏分组胶囊直接点 **雨课堂**（独立入口，不再藏在双开里），扫码同步进行中的课程课件并本地缓存批注。 |
| 看题、打草稿与双开 | 在画笔栏分组胶囊点 **双开**，选另一本笔记、无限白板或导入 PDF / PPTX 课件。两边共用单行画笔栏，在哪边落笔就在哪边撤销，专注对照书写。 |
| 问一道题与动态演示 | 点 **圈题** 用矩形或自由线圈选发给 AI 课堂；在 **AI** 里选 **动态演示** 拖动参数滑块观察图形变化，插入笔记后可再次打开继续调。 |
| 遮住重点背一遍 | 点 **扫屏背诵**，支持本机离线识别自动遮挡或视觉模型选重点遮挡，点一下揭晓，支持整批撤销。 |
| 对照讲义与错题巩固 | 在 **AI → 课程资料** 关联多份 PDF / PPTX / DOCX 与笔记离线搜原文、构建学习工作台；将检查纠错或回答收进 **错题卡**，按间隔复习巩固薄弱点。 |
| 全新视觉与丝滑手感 | 启用全新 **「墨框视界」** 扁平矢量图标与冷启动动画；重构首笔落笔、防误触、单指平滑拖拽零抖动与连续缩放零闪屏。 |
| 绑定手写笔按键 | 打开 **更多 → 手势 → 笔按键**，支持蓝牙笔快捷键与 OPPO Pencil 2 双击自定义（切橡皮、撤销、圈题、伴学提示等）。 |

## 界面与功能一览

### 单行画笔栏 × 五种伴学模式

右下角不再悬浮遮挡书写的功能块：画笔、橡皮与分组圆角胶囊（`双开 | 雨课堂 | 圈题 | 扫屏背诵 | AI | 伴学 | 截屏`）收拢进单行画笔栏；开启 **伴学** 后唤出简洁的五模式悬浮胶囊，随手切扫屏或框单题。

![单行画笔栏与五种伴学模式](docs/promo/02-penbar-modes.png)

### 整屏任意矩形截屏，随手贴进笔记

应用内直接抓取当前窗口（含手写笔记、PDF 课件与双开画面），拖动框选任意比例矩形并实时微调尺寸，一键贴入当前活动页；也支持通过系统 `MediaProjection` 跨应用截屏或读取剪贴板图片。

![整屏任意矩形截屏贴进笔记](docs/promo/03-rect-capture.png)

### 独立雨课堂 × 笔记双开对照

雨课堂拥有独立一键入口，双开回归纯粹的笔记与本地 PDF / PPTX 课件同屏对照，共用笔具且撤销互不干扰。

![独立雨课堂与笔记双开对照](docs/promo/04-rain-dual.png)

### 全新「墨框视界」视觉 × 丝滑手写重构

全新瑞士现代主义扁平矢量启动图标与冷启动动效，配合单指拖拽零抖动、抬笔即拖零等待、连续缩放零闪屏的底层渲染与输入重构。

![全新墨框视界视觉与丝滑手写重构](docs/promo/05-smooth-brand.png)

<details>
<summary><b>更多历史界面截图</b></summary>

[双开共用笔具](evidence/dual-shared.png) · [圈题预览](evidence/inspect70.png) · [讲解方式](evidence/answer-mode.png) · [历史会话](evidence/threads.png) · [拖动纸张](evidence/free-pan.png)

![在笔记旁边调整曲线参数](evidence/split.png)

</details>

## 第一次用 AI

打开 **AI → 模型**（或在伴学悬浮条点右上角预算菜单 → **模型设置**），选择 DeepSeek 或其他兼容视觉模型，填入自己的 API Key，点 **获取模型与能力**，选好模型再点 **保存为默认**。纸面伴学与圈题需要支持图片的视觉模型；未配置时仍可离线手写与本机离线转写。

API 用量按服务商规则计费。ChatGPT 订阅登录和雨课堂直播仍待真人联调。确认进入雨课堂可能记录出勤，请在实际上课时使用。

## 文档

[使用与模型配置](GUIDE.md) · [从源码构建](GUIDE.md#构建) · [架构](ARCHITECTURE.md) · [更新记录](CHANGELOG.md) · [测试报告](TEST_REPORT.md) · [已知问题](TODO.md)

## 开源与许可

墨学基于 [Allient Folio](https://github.com/allient/folio) 开发，雨课堂部分移植自 [AneryCoft/course_helper](https://github.com/AneryCoft/course_helper)。感谢原作者和社区贡献者。

组合发行版按 [GPLv3](LICENSE-course_helper-GPL-3.0.txt) 发布，保留 Folio 的 [Apache 2.0](LICENSE) 和各组件许可。可查看[详细署名](GUIDE.md#鸣谢与开源项目)、[版权声明](NOTICE.md) 和[对应源码](https://github.com/Pakaqiu007/moxue/releases/latest/download/Moxue-source.zip)。
