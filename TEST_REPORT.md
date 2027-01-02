# 墨学测试报告 · 2027-01-02

## 1.0.92 正式版

- **发布源码**　在独立目录运行 `npm ci`、`node build.mjs`。生成的课堂页面和第三方许可与正式 APK 内的对应文件逐字节一致。
- **课堂浏览器回归**　`node test.mjs`、`node studio-core.test.mjs`、`node studio-browser.test.mjs` 均通过。使用合成资料和模拟响应，覆盖选材范围、测验引用与收题、三档抽认卡、导图折叠与定位、错题筛选及上次错因对照。未发起付费模型请求。
- **Android 构建与 JVM 测试**　`:androidApp:assembleDebug` 通过。`:androidApp:testDebugUnitTest` 236 项、`:shared:testAndroidHostTest` 408 项、`:link:test` 33 项，合计 677 项，失败、错误、跳过均为 0。
- **正式安装包**　`org.moxue.notes`，versionName 1.0.92，versionCode 92。V2 签名通过，未启用调试，清单、DEX 和资源未发现笔键测试页、模拟老师或离线试课入口。APK SHA-256 为 `fa7c070c8b3dc96332a433c48b06f7b5e377c334807722701b7cf9eb0be777d6`。
- **验证范围**　发布复核未重新安装到模拟器或实体平板。上述浏览器用例验证的是交互和协议样本，未评估真实模型识别效果。

## 2026-12-31 的验证记录

## 扫屏、题图与错题记忆 · 本地候选版 1.0.76

- **本地签名包**　使用 Gradle 参数 versionCode=76、versionName=1.0.76 构建 R8 release，运行 verify-release.ps1 通过。包名 org.moxue.notes，签名证书与 1.0.75 一致，含 arm64-v8a、中文 OCR、与构建源一致的课堂页面及许可。未检测到调试标志、测试入口或试课课件。APK SHA-256 为 `28688235E836CD87B2C6EB46D939D05973B45E35565557A82B1D33D668424D91`。未上架。设备回归使用独立开发包，未在用户设备覆盖安装正式包。

- **浏览器与协议样本**　在 classroom 运行 npm ci、node build.mjs、node test.mjs，通过。用合成图片检查「只给提示」「逐行查错」各触发一次请求、序列化会话只保存图片 ID、重开后请求原图、收卡后正面显示图片、背面显示错因。覆盖 review JSON 与普通中文标注两种解析方式，以及原有资料引用确认、窄屏历史、图形触屏滚动和离线工作台。使用测试回包。
- **隔离模拟器**　Android 14 x86_64，开发包 org.moxue.notes.dev。LearningTest、DualPenTest、RainDeskTest 共 27 项通过，最终一轮用时 102.131 秒。用真实编辑器打开合成中文笔记，点扫屏和本机自动遮挡，检查可见画布有遮挡，关闭后从笔记库读回遮挡。真实 Android WebView 从私有目录读题图，保存后从卡片列表打开，揭晓前检查图片高度。数据库另测删除会话图后卡片仍有图、重开读取题型与错因、评分同步和删卡清理。模拟器未安装离线中文语音包。
- **传输与失败恢复**　用实际的请求构造器检查 DeepSeek 扫屏 JSON 参数、预览图和普通聊天参数互不影响。用本机 OCR 坐标和受控回复测试候选号去重与越界，模拟连接失败后验证同一预览提交了本机遮挡。另测无候选时的阻塞、停止、迟到回包、原预览重试。上述均未连接 DeepSeek。
- **真实服务与真机**　当前电脑与隔离模拟器没有配置可安全读取的 DeepSeek 测试凭据。本轮对 DeepSeek 发起 0 次请求，费用 0 元。新增仅手动启用的 DeepSeekDeviceTest#scanOnly，单次只发自制文字图且不允许本机降级掩盖失败。真实模型延迟、框选精度、错因归纳、OPPO 平板上原始故障仍待验证。
- **构建**　assembleDebug、assembleDebugAndroidTest 和本地单元测试任务成功。APK v2 签名通过，覆盖安装后冷启动 2326 ms。开发包 SHA-256 为 `3BF472B7065E00741E3C9804453B06BDC03F7F181ABCD6D7B9A9D72978A54E69`。包含 arm64-v8a，课堂 index.html 和 NOTICE.txt 与打包源逐字节一致。

## 课程资料导入修复 · 1.0.75-dev

隔离模拟器运行 LearningTest 16 项、DualPenTest 2 项、RainDeskTest 6 项，24 项全部通过，用时 96.044 秒。已卸载测试 APK。

- **复现**　在 Android 14 隔离模拟器的 WebView 113 从系统文件选择器导入本机 TXT，旧版提示已加入，但看不到资料行，点学习指南只提示先勾选。自动测试在检查列表可见高度时失败。修复后不用 vh 限制该列表，保留原有数据库。
- **系统选择器实测**　导入同一中文 TXT，旧条目重新可见，新条目自动勾选。点学习指南、核对原文、确认生成，得到带可点编号的微积分提纲。另经实际 Android WebView 关联带文本框的笔记，以「电感」检索并生成指南。未发送模型请求。
- **离线识别**　将合成中文印刷体分别保存为笔记图像和纯图片 PDF。首次图片识别多出一个字，调整渲染尺寸后，同一组样本均可按「数学」检索并读到「积分」。另测手写缓存匹配与擦除后失效、空白笔记和超过 150 万字符的提示。尚未验证真实 OPPO 手写、设备已有手写包的识别率、复杂公式以及大量扫描页的耗时。
- **浏览器协议测试**　运行 npm ci、node build.mjs、node test.mjs。覆盖自动选择多文件、首条提问前保存选择、导入进度和失败反馈、资料空间、引用隐私及四个学习入口。模型消息和播放回调使用样本。
- **构建**　assembleDebug、assembleDebugAndroidTest 成功，APK v2 签名通过。核对 org.moxue.notes.dev、arm64-v8a、打包的中文 OCR 文件、课堂页面与 NOTICE.txt。覆盖安装冷启动成功，单次 2058 ms。当前开发包 SHA-256 为 `47EE670324B8A83EBEA62FBCABBAD99F9A0BC7813F1B41C5C848F112D381D7F6`。

## 扫屏识别等待修复 · 1.0.75-dev

- 本机协议样本在修复前复现了兼容接口已发 finish_reason=stop 但连接仍保持时，读取器继续等待下一行。相同样本修复后通过。另用隔离测试传输模拟阻塞读取、部分正文后停止、迟到结果、重新识别、空白与无效返回。超时测试使用 500 毫秒缩短等待，应用限制为 60 秒。
- 隔离模拟器的 ScanPrompt 界面测试使用合成预览图和测试传输。点击「发送并自动遮挡」，按应用实际时限等待满 60 秒，确认超时后保留预览。在同一预览上重发，收到部分正文后点击「停止」，验证未提交遮挡。再次重发完整样本后，核对原图、单个遮挡坐标和提交回调，确认弹窗关闭。独立的 DualPenTest 在双开主副页分别打开扫屏预览并取消。
- 重新执行 npm ci、node build.mjs、node test.mjs，课堂浏览器回归通过。assembleDebug 与 assembleDebugAndroidTest 成功。Android 14 隔离模拟器覆盖安装并冷启动成功，单次 2196 ms。LearningTest 12 项、DualPenTest 2 项、RainDeskTest 6 项，共 20 项通过。测试 APK 已卸载。
- 当时构建的 dist/Moxue-debug.apk 为 org.moxue.notes.dev，含 arm64-v8a，APK v2 签名通过。已核对包内课堂资源和许可与构建结果一致。SHA-256 为 `842030106C30A7852DD6D080AD6CEC024CD557BF199F87FBA349DEBB5F1C65C0`。下方课程库记录对应修复前的构建。
- 未上传用户图片，未请求真实模型。未确认用户设备的具体网络或模型响应情况。

## 本地课程库 · 1.0.75-dev

基线为 01b4127。此次只构建开发包，未改版本码、未打正式包、未发布。运行 `./build.ps1 -Classroom -Test -Offline`，其中 npm ci 安装构建依赖，Gradle 使用离线缓存。assembleDebug 和 assembleDebugAndroidTest 成功。shared 与 link 主机测试任务为 UP-TO-DATE。

### 协议样本与本机浏览器

- classroom 中的 npm ci、node build.mjs、node test.mjs 通过。Playwright 使用合成资料、模型输出与消息通道回放。确认用户出处和回答角标可点、追问要再次核对、未选片段不发送，refMeta 不含正文，样本中的整段复述也未写入 savePacket。
- 模型未配置时生成四种结果，未新增 ask 请求。覆盖空间切换和删除、导图拒绝非法内容、平移聚焦、PNG 与 HTML 导出数据、插入及重开消息、从定位信息重建、逐题测验转错题卡、播客角色解析、字幕与播放控制。导出 HTML 在离线浏览器中独立打开，没有网络请求。此处验证的是浏览器和消息协议，未用 Android 文件选择器手工保存导图。

### 隔离模拟器

- Android 14 x86_64，覆盖安装 org.moxue.notes.dev 与测试 APK 成功，冷启动 Status ok，TotalTime 1805 ms，仅一次观测。LearningTest 7 项、DualPenTest 2 项、RainDeskTest 6 项，合计 15 项通过。测试 APK 已卸载。
- 覆盖 v1 升级保留原 FTS4 和卡片、笔记原 ID 同步与清空、手写缓存样本文字、空间持久化、失效页拒绝、原文回读、断句、IDF 排序、多源配额及原 PDF/PPTX 测试。通过本机 WebView 向真实桥接入口传入测试定位数据，在原生画布核对首页打开第 2 页、同本翻页、异本定位副页、再跳主本且副页不变。双开笔迹撤销和雨课堂本地回归通过，未加入真实课堂。
- 系统 TTS 实际初始化后报告未找到中文离线语音。文本清洗和缺包提示通过，未验证可听声音。倍速、上下段和停止使用浏览器模拟回调验证。
- apksigner 验证 v2 签名通过。开发包可调试，包含 arm64-v8a。APK 内 assets/classroom/index.html 和 NOTICE.txt 与重新生成的文件逐字节一致，核对六项依赖许可。dist/Moxue-debug.apk 的 SHA-256 为 `865E7A2D88987092AC816606FD814A1259872AFD331EAB05E743548AF3A38A47`。

### 待真机、真模型验证

未调用付费模型或授权服务。真实回答的引用准确率、复杂课程提纲质量、不同系统中文声音的音调与后台恢复、OPPO 真机手写识别缓存和大资料性能均待复核。本次没有验证正式版升级。

## 1.0.75 · 扫屏背诵和课程复习

- 基线为 v1.0.73（aacbd9c），恢复后比对工作树一致。发布代码 0340c41，独立工作树离线构建 Debug、AndroidTest 与 R8 Release 成功。shared 与 link 共 439 项主机测试使用 Gradle 缓存结果，零失败、零跳过。
- 课堂执行 npm ci、node build.mjs、node test.mjs。浏览器使用本地请求和回答样本，验证分会话勾选、发送前核对、排除未选片段、只给提示、错因解析、隐藏背面与评分，以及原组件、历史和触屏滚动回归。重新生成资产与 Git 比对无内容差异。
- Android 14 x86_64 隔离模拟器覆盖安装开发版并冷启动。LearningTest、DualPenTest、RainDeskTest 合计 9 项通过。覆盖截图框换算和非法动作拒绝、主副页分别打开扫屏预览并取消、双开笔迹及撤销、PDF 第 2 页定位、PPTX 顺序、长文本尾部检索、跨来源筛选、移除、错题卡重开和评分。另通过系统文件选择器一次导入两份本地 TXT，勾选并核对两份原文，再逐一移除。测试 APK 已卸载。
- 正式包通过 verify-release.ps1，org.moxue.notes 版本码 75，含 arm64-v8a，无调试标志、试课入口及测试界面。核对 APK 内课堂资源、许可证和原签名，APK SHA-256 为 `24862AA482702D2B6652648856BE5F011CDFD0AC2924AB981F223DE31AA64062`。模拟器从正式 1.0.73 覆盖升级，冷启动成功，打开 AI 课堂及错题卡正常。
- 未发送真实笔记、调用付费模型、登录账号或进入真实课程。尚未验证视觉模型实际定位效果、完整联网写入、不同模型对引导和引用的遵循程度、DOCX 实机导入及 OPPO 真机性能。

## 1.0.73 共用工具栏和发布检查

- Windows、JDK 21、Gradle 9.9.4。执行 `./build.ps1 -Test -Offline`。shared 406 项、link 33 项全部通过。首次检查发现圈题遮罩使用固定颜色，改为取主题色后已通过。
- 隔离 Android 模拟器上覆盖安装开发包，冷启动正常。执行 DualPenTest、RainDeskTest、LoginCallbackTest、PaperPanTest、PencilShortcutTest、PenButtonsTest、NotebookPenKeyTest、ReaderPenKeyTest 和 NotebookScrollPenTest 的单指滚动及捏合缩放用例，共 46 项全部通过。测试结束卸载测试 APK。
- DualPenTest 新建两个临时笔记，左右各写一笔后以 F21（334）模拟双击。副页撤销后只剩主本笔迹，重做恢复副页。两边同步切橡皮、切回书写，在主本再落笔后只撤销主本新增笔迹。完成后清理临时笔记并还原笔键设置。
- 在模拟器上打开课件与无限草稿，拖分隔条调整宽度，确认[单一顶栏](evidence/dual-shared.png)。从副页矩形圈选后，[核对图片](evidence/dual-preview.png)只显示裁剪区域。未发送。
- `:androidApp:assembleRelease` 启用 R8 和资源收缩。首次离线构建缺少 lint-gradle，联网按项目锁定版本获取后构建成功。正式 APK 经 apksigner 验签及 `verify-release.ps1` 检查，包名 `org.moxue.notes`，版本 1.0.73 (73)，最低 API 25，包含 arm64-v8a、armeabi-v7a、x86、x86_64。无调试标志、测试 Activity、离线试课入口或示例课件。签名证书 SHA-256 为 `3bf1415129cdcc778b1bbed98ae896107794684d720a7474e05fad0a27d23551`。
- 在 API 34 x86_64 隔离模拟器安装正式版，冷启动进入中文界面。[双开菜单](evidence/release-menu.png)只有新建、雨课堂、文件导入及笔记选择。新建无限白板，主本和副页各写一笔，点击顶栏撤销只清除副页。正式版与开发包可并存。前述 46 项自动化测试运行于开发包。
- 本轮没有连接 OPPO 实体手写笔、调用付费模型、授权真实账号或进入线上课程。离线课堂回归使用本地样本。

## 1.0.72-dev 离线试课

- Gradle 离线构建通过，含 arm64-v8a、示例 PDF 和原许可。APK v2 验签通过，Android 14 隔离模拟器覆盖安装、冷启动成功。SHA-256 为 `35D4CBC86B5456458FCC1B8160A4F7E7918CC36F8D952E4CF9BA23A195956EFA`。
- RainDeskTest、LoginCallbackTest 和 PaperPanTest 合计 15 项设备用例通过，另有 1 项匿名二维码网络测试按默认设置跳过。新增用例验证三页真实 PDF 渲染、独立课件图层、试课未创建在线客户端、手动暂停、圈题保护、恢复跟随、循环及退出。
- 从[双开入口](evidence/practice-menu.png)打开离线课件，第一页写红线，跟随到第二页。自行回到第一页后，[模拟老师在第三页，批注仍在第一页](evidence/practice-paused.png)。点击[跟随同步到第三页](evidence/practice-sync.png)。圈题期间教师回到首页，完成裁剪后[预览仍是第三页，课件已回首页](evidence/practice-capture.png)。关闭再开试课，批注保留，[摘到主本](evidence/practice-excerpt.png)成功。
- 本轮无登录、签到、实时课堂、图片上传和模型调用。登录后空列表入口未经真实账号验证。演练只能验证本地界面和翻页处理。

## 1.0.71-dev 双开学习

- Windows 本机构建脚本使用 -Test -Offline 通过，123 项 Gradle 任务。源码 ZIP 在独立目录解压，使用现有离线依赖与 Gradle 缓存重新 assembleDebug 成功，75 项任务。APK 包名 org.moxue.notes.dev，版本码 71，包含 arm64-v8a，v2 验签通过，已检查 APK 内的 Apache、GPLv3 和 NOTICE 文件。交付 APK 的 SHA-256 为 `97408874F82FB698746FB98A61EA8BB198B339690B4D23D04B9C34E667DE996C`。
- Android 14 x86_64 隔离模拟器，1920×1200，覆盖安装与冷启动成功。44 项设备测试通过，包含 RainDeskTest、LoginCallbackTest、PaperPanTest、PencilShortcutTest、PenButtonsTest、NotebookPenKeyTest、ReaderPenKeyTest 及 NotebookScrollPenTest 的单指滚动、捏合缩放两项。
- 协议样本覆盖已选课程过滤、时间线、翻页、媒体主机限制。合成图像测试检查课件底图和笔迹两处像素。网络项仅手动传入 rainQr=1 时验证雨课堂主站匿名二维码获取与解码。首次发现采样初始值异常，显式设置为 1 后通过，并在扫码界面验证二维码控件已显示。未保存二维码、凭据或响应内容。
- 设备操作验证[双开入口](evidence/desk-menu.png)、无限白板和主本同时打开、两页本地测试 PPTX 导入、[独立翻页和手写](evidence/desk.png)、[整组靠左](evidence/desk-left.png)、上下和左右调节、[浮窗移动与缩放](evidence/desk-float.png)、副本撤销、[带批注摘到主本](evidence/desk-excerpt.png)与[冷启动重开](evidence/desk-reopened.png)。首次在边缘圈题时拖到分隔线，圈题期间隐藏拖动热区后，相同坐标复测获得[图片发送前预览](evidence/desk-preview.png)，宽度不变。未上传选区。
- 截图中的课件来自本地生成的测试 PPTX，图形来自之前的会话。没有使用用户账号、实际签到、付费模型或真实课程。微信扫码确认、在课列表、实际直播跟随、网络课件加载和 OPPO 平板真机仍需验证。未重新测试本地 PDF 导入及聊天模型推理。

## 1.0.70-dev 课堂与圈题

- 最终 APK 的 Android 仪器测试通过 37 项，包括 PaperPanTest、LoginCallbackTest、PencilShortcutTest、PenButtonsTest、NotebookPenKeyTest、ReaderPenKeyTest。课堂另做浏览器测试及 Android 手动回放。

- npm ci、node build.mjs、node test.mjs 和离线 Gradle 构建通过，APK 包含 arm64-v8a，v2 验签通过。Android 14 x86_64 模拟器覆盖安装、冷启动成功。SHA-256 为 `648B3280EFC3B1342A9DA29100527F7FB69BAC0780F306E491F6C2657B74E5BA`。
- Chrome 触屏仿真测试覆盖 280 px 宽时 18 条长标题的搜索、改名、切换、删除，翻页保留输入，纯文字过滤组件，演示请求，图形上纵向滑动且积分端点不变，附件大图与移除。使用协议测试数据。原有图形、公式、导出预览与沙箱回归通过。
- Android 模拟器上用手写笔事件验证[矩形](evidence/rect70.png)、[自由形状](evidence/free70.png)、[可见区域](evidence/screen70.png)，原生工具保持选中。首轮 WebView 预览高度异常，修复后复测，支持[点开核对](evidence/inspect70.png)。手指在图上滑动可滚动课堂，拖动绿色分隔线可调整宽度。[翻到第二页](evidence/split-next-page.png)时草稿、附件、会话保持。[历史抽屉](evidence/threads.png)和独立课堂可单独打开。
- 此轮未请求真实模型，未测新提示词的实际出图率。没有在 OPPO 平板实测流畅度、后台恢复和多页 PDF 圈题。

## 1.0.69-dev 自由拖动

- 离线 Gradle 构建成功，包含 arm64-v8a，v2 验签和 Android 14 模拟器覆盖安装成功。APK SHA-256 为 `9450940AA271300D308482A509B1365CC76BE852E7B503B0FC5D1301D8060CC6`。
- PaperPanTest 4 项通过，覆盖缩小后单指平移、双指不翻页、视口尺寸变化、重置、恢复居中、共享页面横移和边界保护。NotebookScrollPenTest 选跑 4 项通过，覆盖手指书写开关下的滚动、双指缩放、悬停时手掌不移动文档。
- 模拟器上通过[缩放面板](evidence/free-pan-setting.png)开启，缩放 47% 时[向左下拖动](evidence/free-pan.png)，打开 AI 分屏后保留位置，重置后回中，[分屏内再次移动](evidence/free-pan-split.png)。未在 OPPO 真机测触笔手感。

## 1.0.68-dev 登录回调修订

- 123 个 Gradle 任务构建成功，APK 通过 v2 验签，含 arm64-v8a。在 Android 14 x86_64 模拟器上覆盖安装、冷启动成功。SHA-256 为 `BE52D49A94A92BDCF38E0A9443CBE86BFE5E8D3037887FC5A8F22A34B8C4AD50`。
- LoginCallbackTest 5 项通过。用本机回环套接字和测试数据验证空连接、无关请求、过期或重复 state 后继续接收有效结果、重新授权保留账号、拒绝授权、错误账号、缺失参数、重复 code、超时和取消。未使用真实账号或外部授权服务。
- 未在用户设备复现浏览器确认页持续加载，不能判定根因。尚未验证实际 OpenAI 确认跳转、凭据交换、订阅推理或设备后台限制。

## 1.0.67-dev 增量验证

- 离线构建成功，123 个任务。APK 通过 v2 验签，含 arm64-v8a。Android 14 x86_64 模拟器覆盖安装与冷启动成功。SHA-256 为 `C88AB69F5AFF05BCB5293880526688A14D18BCB08FC5069693BCA970AD16BBCB`。
- PencilShortcutTest 4 项、PenButtonsTest 16 项、NotebookPenKeyTest 3 项、ReaderPenKeyTest 5 项，合计 28 项通过。覆盖单击延时和关闭时立即响应、双击不触发翻页、长按、取消、重复、跨设备、离开页面与配置读写。
- 在[手势设置](evidence/oppo-double.png)中选择套索。该模拟器的 shell input keyevent 将 334 转成 0，改用测试端 Instrumentation.sendKeySync 注入两组 334 按下及抬起，系统输入记录确认两次抬起间隔为 116 毫秒，编辑器从笔切到自由套索。尚未使用 OPPO 实体笔。
- 打开分屏点「圈题」，模拟笔圈住图形，弹出[动作菜单](evidence/circle-menu.png)。选「讲解这道题」后，右侧显示[裁剪预览和输入框](evidence/circle-preview.png)。本轮在发送前停止，未验证网络图片识别，未调用付费服务。

## 结论

已构建 Android 调试版。核心链路分段通过真实 DeepSeek 请求、Android 原生适配器测试、浏览器交互测试和模拟器笔记操作。未把分段测试等同于从手工输入密钥到导出 PDF 的全自动端到端验收。所有测量均来自本次工作站和模拟器，未测实体平板书写延迟。

| 检查 | 实际结果 |
|---|---|
| 原版 Folio | 独立上游目录，仅调整 Gradle 的 JDK 厂商与 Windows 路径设置，75 项构建任务成功。Android 14 x86_64 模拟器安装成功并显示引导页 |
| 墨学 | JDK 21，Gradle 9.9.4，Android SDK 37.2，Kotlin 2.5.0，AGP 9.6.0-rc01。构建、安装、冷启动与升级安装成功 |
| 单元测试 | shared 406 项、link 33 项，失败、异常、跳过均为 0。这些是基础模块测试，未覆盖所有新增功能 |
| Android 仪器测试 | DeepSeekDeviceTest 通过 1 项。独立测试 APK 默认跳过收费测试。临时 Keystore 加密记录往返、模型列表、真实流式回答和追问均成功。首轮 284 个文本分片，返回 a+cos(theta)，第二轮用同一个 ID 更新为 a*cos(3*theta)，speed 为 0.5。[脱敏结果](evidence/deepseek-android.json) |
| 安装包 | apksigner verify 通过 v2 签名。aapt 检出 arm64-v8a、armeabi-v7a、x86、x86_64。最低 API 25，目标 API 37。debug 签名不能用于商店发行 |
| 中文与布局 | 默认语言为空且设备英文时，启动后应用 locale 为 zh-CN。平板 1920×1200、240 dpi 和竖屏 1080×1920、380 dpi 检查了显示。动态改变模拟器密度后旧浮窗曾出现裁切，重开后正常 |
| 课堂独立测试 | Chrome 无头环境。公式、Markdown、12 类图、公式图片、滑块播放暂停、状态恢复、patch、错误表达式拒绝、无限循环、网络、DOM、原生桥隔离均通过。测试数据与生产回答分离 |
| 持久化 | 真实模型返回的 JSON 通过离线导入口放入 Android 课堂。手动拖动、播放、暂停、插入，强停后重新打开笔记，用套索选择图并打开。极径倍率 1.2、θ 4.2772 和预览一致 |
| 选区 | 真实模拟器手势触发六项菜单，点生成演示后只显示多边形选区预览和待发送文字。未上传选区 |
| 导出 | 独立 HTML 在无原生桥的 Chromium 中加载，真实 custom 脚本可运行。尚未全面验证 Android 文件选择器、PDF 实际导出和备份恢复 |

![选区预览](evidence/preview.png)

[横屏](evidence/split.png) · [悬浮](evidence/float.png) · [手机竖屏](evidence/phone.png) · [重启后](evidence/reopened.png)

## DeepSeek 真实生成

官方 /models 实际返回 deepseek-flash 和 deepseek-v4-pro。本轮使用 deepseek-flash。桌面测试工具向官方聊天接口发起 10 次流式请求，包含 8 道题、一次追问和一次重试，共收到 6945 个非空文本增量。另有上述 Android 两轮请求。没有问题到动画的关键词映射。仅发送合成题目、系统提示及必要的测试对话。产生的实际费用以服务商记录为准。

| 问题 | 实际生成及边界 |
|---|---|
| 心形线 | polar 和半径函数。原回复含一个未引用控件，已过滤无效参数并提供极径倍率。射线、轨迹、坐标和 θ 能操作 |
| 定积分 | 三个图。首图把 f(x)= 写进表达式，已对有限的等式前缀归一化。实测首例左和 6.6914，数值积分约 7.5，绝对误差 0.8086 |
| 矩阵乘法 | matrix，初始行列式 1.05，二维线性变换插值 |
| 圆环法 | washer，外半径 sqrt(x)、内半径 x，区间 [0,1]。线框示意，无实体网格消隐 |
| PID | pid。默认二阶对象，超调约 15.66%，调节约 8.11 秒，20 秒误差 0.0008。末端误差仅估计稳态 |
| 新题一，拍频 | function 和动态自定义代码。首轮沙箱输出上限不足，调整至 220000 字符后原输出回放通过 |
| 新题二，RC 充电 | 电压和电流两个函数区，R、C 滑块。已调整横轴以覆盖较长时间范围 |
| 新题三，鞍点 | 首次返回几何图和损坏的自定义 JSON，后者被拦截。在原问题后明确提出可旋转曲面，重试生成 surface 和两张切面函数图。首次未通过 |
| 修改玫瑰线 | 兼容并合并重复给出的速度控件，回放 patch 成功。模型可能遗漏标题修改 |

[回放统计](evidence/results.json) 及 [18 个经校验的组件](evidence/widgets.json) 仅供测试。独立页面 dist/Polar.html 来源于这批回答。未人工证明所有讲解、坐标尺度或自定义程序都正确。早期没有密钥时试过本机 Qwen3，出现错误选型，已停用并清除权重，未作为交付模型和验收依据。

## 复现与范围

- 在根目录执行 `./build.ps1 -Test`，缓存完整时可加 -Offline。课堂测试在 classroom 内执行 `node build.mjs` 和 `node test.mjs`。
- 真实 API 测试有费用。仅在已获允许时执行 classroom/live.mjs，必要时传 --retry 重试曲面题，再运行 replay.mjs。模型输出不确定，断言失败应保留具体差异。
- Android 真实调用仅供隔离测试设备。安装 debug 及 debug-androidTest APK 后，用 adb forward tcp:19421 localabstract:moxue.test.deepseek，运行 `adb shell am instrument -w -e liveDeepSeek true -e class com.allient.folio.DeepSeekDeviceTest org.moxue.notes.dev.test/androidx.test.runner.AndroidJUnitRunner`。确认测试监听后在另一终端运行 classroom 目录下的 `node device.mjs`。仅使用进程环境或无回显终端输入，勿写命令行参数。完成后移除 adb 转发。首次测试通信提前结束，改成写入后等待设备关闭连接，错误凭据返回失败，正确凭据复测通过。测试入口不在交付 APK 中。
- ChatGPT 实际授权、OpenAI API、其他兼容商、视觉请求、工具流及真笔性能均未完成真实验证。阶段 2–4 的首个集成构建合并了多个模块，未分别保留每个阶段的独立 APK。详见 TODO.md。
