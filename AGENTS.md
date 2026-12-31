# 墨学开发交接

扫屏或图片问答禁止把密钥、请求正文写入日志。仅在明确的预算内手动启用 DeepSeekDeviceTest#scanOnly，使用合成页，不用普通 live 用例替代。扫屏的本机候选、模型选号、断网降级和真实请求要分别测试。题图用 QuestionPictures 的随机 ID 关联，保存历史后再清理孤图。收卡保留独立副本。StudyCoach 当前仅定义接口，不自动发送学习记忆。

修改课程导入后，在真实 Android WebView 检查资料列表高度和勾选、系统文件选择、笔记关联、搜索与生成指南。避免对关键列表使用单独的 vh 高度上限。课程识别只用当前有效的缓存、已安装手写语言包和 APK 内的 OCR，禁止静默下载手写语言包或上传页面。

课程库使用 learning.db v2。升级须保留原 FTS4 与卡片。资料关联只存定位字段，工作台结果留在内存。四个离线入口不得触发 ask，模型问答须先确认引用。跳页按 docId、location 和真实 pageId 核对，禁止按旧页码猜测。修改导图同步更新协议、校验、状态、离线导出及浏览器用例。播客只选已安装的离线中文声音。

1.0.75 从 1.0.73 的代码重新实现。扫屏背诵由原生 ScanDialog 单独发起，先核对预览，禁止历史消息或课件触发自动写入。修改学习资料、错题或扫屏后在隔离模拟器执行 LearningTest、DualPenTest 和 RainDeskTest，并在 classroom 运行浏览器回归。真实识别效果、协议样本和设备预览须分开报告。

正式发布使用 org.moxue.notes，开发和测试使用 org.moxue.notes.dev。正式包保留 R8，禁止加入笔键测试页、试课入口、模拟老师或测试课件。发布前核对 APK 签名、包名和不可调试标志。GitHub Release 保持 Moxue.apk 和 Moxue-source.zip 文件名，确保 README 下载链接有效。签名密钥只在仓库外管理。

双开只使用一套笔具，主副页各自保存笔迹和撤销栈。双开与快捷键变更要在隔离模拟器运行 DualPenTest，确认两页互不误撤销。修改下载或使用说明时同步检查 GUIDE.md。

离线试课仅通过本地课件驱动翻页，禁止与真实签到或网络登录绑定。修改跟随时验证手动翻页、圈题期间暂缓翻页、恢复同步及退出清理，单独报告真实网络验证范围。

双开改动后运行 RainDeskTest。主副本不能指向同一笔记。副本圈题只取副本可见纸面。雨课堂扫码会话只在内存中保留，禁止记录二维码、课件链接或会话头。入课可能记录出勤，只允许本人明确确认后执行。保留 course_helper 来源和 GPLv3 许可并随包提供对应源码。

原生套索不应触发 AI。QuestionCapture 仅处理当前笔记可见内容。回归时检查图片预览、空白区域、翻页保留会话、分屏拖动、窄屏历史管理和图形上的触屏滚动。不要将课堂生命周期绑定到 page.id。

改画布平移时运行 PaperPanTest 及 NotebookScrollPenTest 相关手势用例。检查小于 100% 的页面、AI 分屏、重置、关闭开关后恢复滑动翻页。

改登录流程后运行 LoginCallbackTest。仅使用本机测试数据，禁止在日志或报告中记录回调网址、账号或凭据。回调单测不等于真实订阅授权通过。

改笔快捷键时在隔离模拟器运行 PencilShortcutTest、PenButtonsTest、NotebookPenKeyTest 和 ReaderPenKeyTest。OPPO Pencil 2 上报 F21（334），华为双击上报 718，保持设置独立。分屏「圈题」应先展示选区并等待确认。

以根 README.md、ARCHITECTURE.md、TEST_REPORT.md、TODO.md 和 CHANGELOG.md 为准。FOLIO_GUIDE.md 是上游参考，并非本分支的发版流程。不要提交 .work、任何密钥、应用私有数据或设备日志。用户原有的 pelican_bicycle.svg 与本项目无关。

- 构建根为 apps/mobile。此 Windows 工作站的 JDK、Gradle 与 Android SDK 在 %LOCALAPPDATA%\MoxueTools。可用 build.ps1 或 Gradle Wrapper。不要复制测试子工程到正式包。
- 正式课堂源码在 classroom。改 JS、CSS、HTML 或 npm 依赖后执行 npm ci、node build.mjs、node test.mjs。检查生成的 assets/classroom 及许可，重新 assembleDebug、验证签名、覆盖安装并检查冷启动。测试必须区分协议样本、真实服务调用和设备回放。
- 仅在用户许可的用量内执行收费网络测试。默认使用 DeepSeek，禁止擅自下载替代模型。不可使用浏览器 Cookie、私有订阅接口或在模型提示中传递凭据。勿记录 HTTP 正文、密钥和授权回调。测试程序只能在隔离模拟器上手动启用。
- 保留手写引擎采样和前缓冲路径。改页面数据应走 applyPage、维护撤销和重做。圈选须先在本机裁剪，展示确认后才能发送。
- 不允许直接在宿主页面执行模型 JS，也不要向 WebView 暴露任意原生接口。增加 renderer 时同时修改协议提示、校验、持久化与自动测试。外部 HTML 导出须无网络、无账号数据、无历史记录。
- 上游命名空间 com.allient.folio 与应用 ID org.moxue.notes.dev 不同。不要误装到用户的原版应用。打包时保留 LICENSE、NOTICE.md 和资源许可。
