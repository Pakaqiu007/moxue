<div align="center">

# 墨学

在安卓平板上，一边看课件，一边打草稿。遇到不会的题，圈起来问 AI。

<a href="https://github.com/Pakaqiu007/moxue/releases/latest/download/Moxue.apk"><img src="docs/moxue-download.svg" width="326" alt="下载最新正式版 Android 安装包（Moxue.apk）"></a>

**[最新发布 · Releases](https://github.com/Pakaqiu007/moxue/releases/latest)**　·　[历史版本](https://github.com/Pakaqiu007/moxue/releases)　·　[使用指南](GUIDE.md)　·　[反馈问题](https://github.com/Pakaqiu007/moxue/issues)

</div>

**安装**　点上方绿色按钮，下载后打开 `Moxue.apk`。支持 Android 7.1 及以上，建议平板横屏使用。手写笔记可以离线用，AI 需要自己配置账号或密钥。

> **用过开发版？** 正式版和旧版 `-dev` 可以同时安装，笔记不会自动迁移。请保留旧版，先备份并在新版确认笔记完整，再考虑卸载。

![双开学习，两本笔记共用一排笔具](evidence/dual-shared.png)

## 上课和刷题怎么用

| 想做什么 | 从这里开始 |
| --- | --- |
| 看题、打草稿 | 打开笔记，点 **双开**，选另一本笔记或无限白板。两边共用顶部工具栏，在哪边落笔，就在哪边撤销。 |
| 给课件做批注 | 双开时导入 PDF 或 PPTX，直接写在课件上。点 **摘到主本**，把这一页连同批注一起贴进笔记。 |
| 问一道题 | 点 **圈题**，用矩形或自由线圈选。核对预览，再发给 AI。普通套索只用来编辑笔记。 |
| 遮住重点背一遍 | 点 **扫屏背诵**，检查画面，点 **发送并自动遮挡**。AI 选出重点后直接盖在纸面上，点一下揭晓。 |
| 卡在某一步 | 在 AI 里选 **苏格拉底引导**，或者圈住草稿，点 **逐行查错**。先自己改，再发下一步。 |
| 对照几份讲义复习 | 打开 **课程资料**，多选 PDF、PPTX 或 DOCX 等文件，勾选要用的资料。可以离线查原文，也可核对引用后请 AI 出题。 |
| 期末只刷错题 | 在回答下点 **收进错题卡**，选好题图和草稿。以后从 **错题卡** 进入，先做再看解析，按掌握程度安排复习。 |
| 看公式怎么变成图 | 在 **AI** 里选 **动态演示**，拖动滑块观察变化。插入笔记后还能打开继续调。 |
| 绑定笔的双击 | 打开 **更多 → 手势 → 笔按键**。OPPO Pencil 2 可以单独设置双击切橡皮、撤销或圈题。 |

<details>
<summary><b>查看圈题、分屏和动态讲解截图</b></summary>

[圈题预览](evidence/inspect70.png) · [讲解方式](evidence/answer-mode.png) · [历史会话](evidence/threads.png) · [拖动纸张](evidence/free-pan.png)

![在笔记旁边调整曲线参数](evidence/split.png)

</details>

## 第一次用 AI

打开 **AI → 模型**，选择 DeepSeek，填入自己的 API Key，点 **获取模型与能力**，选好模型再点 **保存为默认**。圈题需要支持图片的模型。只想看解题步骤时，选 **纯文字**。

API 用量按服务商规则计费。ChatGPT 订阅登录和雨课堂直播仍待真人联调。确认进入雨课堂可能记录出勤，请在实际上课时使用。

## 文档

[使用与模型配置](GUIDE.md) · [从源码构建](GUIDE.md#构建) · [架构](ARCHITECTURE.md) · [更新记录](CHANGELOG.md) · [测试报告](TEST_REPORT.md) · [已知问题](TODO.md)

## 开源与许可

墨学基于 [Allient Folio](https://github.com/allient/folio) 开发，雨课堂部分移植自 [AneryCoft/course_helper](https://github.com/AneryCoft/course_helper)。感谢原作者和社区贡献者。

组合发行版按 [GPLv3](LICENSE-course_helper-GPL-3.0.txt) 发布，保留 Folio 的 [Apache 2.0](LICENSE) 和各组件许可。可查看[详细署名](GUIDE.md#鸣谢与开源项目)、[版权声明](NOTICE.md) 和[对应源码](https://github.com/Pakaqiu007/moxue/releases/latest/download/Moxue-source.zip)。
