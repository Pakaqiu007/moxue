# 墨学架构与协议

## 扫屏背诵与学习资料

QuestionCapture 的 Scan 分支将当前活动页与可见区域相交。StudyCrop 保存纸面范围和页面快照。用户在 ScanDialog 确认后，ScanTargets 在 IO 线程通过内置中文 OCR 读取同一张预览图。按定义词、等号和分句定位，优先使用字形框，缺失时用行宽估算。最多保留 32 个不重叠候选。本机模式最多取前 12 个，全程不发请求。

视觉模式只提交一次预览图与候选词，限定动作 create_study_covers。最多接收 12 个从 1 开始的候选编号，或 24 个归一化矩形。DeepSeek 扫屏设置 thinking.type=disabled、response_format.type=json_object 和 max_tokens=1500，不带工具或普通聊天的推理强度。阻塞式 HTTPS 在 IO 执行器运行。有本机候选时，模型超时 15 秒、连接或解析失败会改用本机结果。没有候选时给视觉模型 60 秒。主动停止、预览销毁或模型返回空列表不写入。取消时异步断开连接，旧请求无权提交结果。

StudyCrop 校验后从截图映射到纸面，裁剪到可见区。NotebookEditor 核对原页、内容和可写层，整批通过 applyPage 或 DeskPage.applyPage 进入撤销栈。普通聊天、资料和组件无权触发此动作。

### 课程库与引用

LearningStore 管理应用私有 learning.db。v1 升级到 v2 时原地扩充 docs，保留旧 FTS4 passages 和 cards。passage_meta 记录文档、段落位置、真实页 ID、从零开始的页序及用于排序的大纲。旧文件没有元数据时通过左连接读取。spaces 保存名称和最多 12 个有效资料 ID。移除资料同步清理空间成员，删除空间不删除来源。

笔记快照聚合标签、大纲、文本框、便签和手写内容。InkSearchIndex.matchingTexts 使用笔迹签名排除已擦除或变更的缓存。缺少匹配时，CourseOcr 先尝试当前语言已安装的手写识别包，再用内置 ML Kit 中文 OCR 识别图片和剩余笔迹。没有文字层的 PDF 页使用 PdfRenderer 逐页渲染后识别，不保存中间位图。learningIO 串行执行，按 notebook.id 找到原 docId，事务替换索引，空白同步也会清除旧内容。文件和笔记按页划分约 960 字窗口，优先在标点和换行断开，保留 120 字重叠。中文建立单字和相邻双字索引。查询在勾选范围内用 FTS4 初筛，再按候选段落计算逆文档频率。命中位置、大纲和完整短语额外加分。排序阶段只保留命中位图和定位信息，按来源轮流选取，再读回正文。概览从不同位置抽样。

WebView 使用既有受限消息通道。refMeta 由 locator 显式挑选 docId、kind、noteId、location、pageId、pageIndex、name。点引用或追问时现读 SQLite，异步结果校验会话和请求编号。跳页由原生重新解析资料和页 ID，原页不匹配就停止。首页记录 lastViewedPageId 后进入编辑器。编辑器同本跳主视图，异本复用 StudyDesk 副视图，暂停跟随。不以页面 ID 重建课堂。

### 离线学习工作台

classroom/studio.js 按关键词、定义和公式特征为原句打分，产生提纲、导图、填空和双人讲稿。四个入口共用引文确认，均不发起 ask。派生正文仅存在 WeakMap，历史持久化本轮定位、用户主题、模式及导图数字状态。重开时按引用重新整理。主动插入、导出和保存错题卡会单独写入内容。

原模型通道仍可由用户按「引用并发送」触发。勾选原文仅加在当轮请求副本中，离线消息不进入模型上下文。对返回文本额外检查去空白后的整段或连续 12 字重合，命中时只在内存展示回答，历史显示占位。用户手工输入和模型改写仍属于聊天内容。

mindmap 仅接受 root、1–12 个 branches（每组 1–6 个条目）和通用标识字段。状态为 focus、panX、panY。Canvas 分离树图与可见视口，导出当前分支完整图。HTML 仅内嵌校验后的组件和本地依赖。StudySpeaker 一次接收一段字幕，按请求编号处理回调。只选择已安装且无需网络的中文系统声音，使用两个 pitch 和三档语速。切会话、最小化、进入后台即停止，销毁时释放引擎。

### 题图和复习记忆

圈题快捷操作复用 send 和引用核对。已发题图使用 128 位随机 pictureId，图片随首次 save 在 sessions 之外传输。QuestionPictures 只读写 noBackupFilesDir/question-pictures 中限定格式的 JPEG，禁止路径输入。historyIO 先写题图，再原子保存历史，成功后清理失去引用的题图。会话只记 ID，历史图不自动重发。前端保留最近五张热缓存，重开后按需向原生读取。

classroom/learning.js 从 review 围栏或正文的标注字段提取题干、题型、错因和知识点。收卡可选最近三张图，当前图默认正面。JPEG 按张数调整尺寸，卡片序列化后小于 180 万字节。卡片存在 learning.db v2，独立于会话。重做默认隐藏背面，交互组件重走 validate 和隔离渲染。

LearningStore.memories 按页只读投影 ReviewMemory，字段包括卡片 ID、题型、错因、标签、SpacedRepetition 进度。直接从已保存卡片读取，无第二份记忆库，删除卡片后不再返回。StudyCoach.analyze、plan、generate 预留分析、计划、出题契约，未接网络，未注册 WebView 接口。

## 双开与雨课堂

仅开发包提供离线试课。示例 PDF 在 src/debug/assets，入口受 BuildConfig.DEBUG 限制。离线试课是本地示例，不创建 RainClient。practiceNotebook 通过 NotebookFiles 处理打包的 rain-practice.pdf。三页底图使用与在线课件相同的锁定图层。RainRoom.startPractice 与 advancePractice 生成本地 hello 和 slide 事件，复用 rainPosition、followTarget、页面切换和批注逻辑。在线课堂按课件标记匹配，试课按练习本 ID 匹配。手动翻页会暂停跟随，圈题期间推迟同步。关闭副本时清除教师状态，练习本留在笔记库中。

StudyWorkspace 让主编辑器和副本共用 NotebookViewModel，按笔记及页 ID 区分写入，禁止同一笔记同时作为主副本。NotebookEditor 持有唯一的笔具、笔按键设置和工具栏，configureSecond 将同一组设置传给副页 InkCanvasView。落笔、有效触摸或悬停切换目标，DeskPage 保存副页当前页的撤销与重做历史。笔键与顶栏通过相同的目标选择逻辑处理。副页 applyPage 读取最新页面后更新笔迹或对象，激光轨迹各自绘制。主本摘录经过 StudyInsert 和 applyPage。分栏拖动时只移动引导线，松手重排两个画布和同一个 StudyRoom。圈题只挂载在选中的画布上，由 QuestionCapture 按纸面坐标在本地裁剪。

RainClass.kt 移植 course_helper 的扫码、在课列表、入课和课件事件。OkHttp 独立会话在内存中处理站点应答，不接入 WebView、模型或浏览器状态。二维码与幻灯片下载限定 HTTPS 和域名，禁重定向，不附会话头。入课必须主动确认，joinIfNotIn 关闭。WebSocket 只解析课件和结束事件。课件页面通过 rain-序号 图层匹配，课件底图锁定，批注保存在 ink 层，媒体文件名随机，链接不持久化。课堂跟随在手动翻页时暂停，圈题期间延迟跳转。

自由拖动通过 editor 偏好项 freePaperPan 控制。InkCanvasView 在单页中保留手动放置后的平移量，初次布局与 resetViewport 仍使用 PageFit。paperOffset 给两个方向保留不超过 48 dp 的可见纸边。滚动布局共用 documentPanX，纵向交给 LazyColumn。偏移只影响视图，笔迹和文档坐标保持不变。

ChatLogin 在打开系统浏览器前绑定 IPv4 回环地址。LoginCallback 只接受当前 state 对应的 GET /auth/callback，按单次请求与整体等待时限读取。错误路径、空连接、其他 state 不会结束监听。取消、超时、有效结果或匹配的拒绝响应结束监听。浏览器仅收到无缓存的中文回执，登录结果由墨学完成令牌及身份检查后显示。浏览器确认页转圈本身无法区分上游网络故障与客户端回调阻塞。

笔按键由 PenButtons.kt 处理按住与笔画消耗。启用 F21 双击后，PenShortcut.kt 在主线程用两次有效短按的松开时间判断，要求同设备且间隔不超过 350 毫秒。待执行的单击随页面、设置或活动暂停取消。未启用时保持原路径。可单独绑定 AI 圈题，使用矩形模式。

## 边界

Android 主代码在 apps/mobile/androidApp/src/main/kotlin/com/allient/folio。保留原 namespace 便于追踪上游，安装包 ID 独立。shared、link、spatial 和 desktopApp 仍以 Gradle 子工程存在。开发时通过导出原仓库指定子树保留构建输入，未复制 iOS 客户端、发布配置和文档站点。课堂渲染层不依赖 Android，可以移植到其他带安全消息通道的宿主。

- MainActivity 和 NotebookEditor 装载 StudyRoom。首页与独立课堂互斥显示。StudyPanel 跨翻页保留，page 消息更新插入目标，原会话仍归属初始页。笔记内返回时收起课堂。SplitGrip 只在松手时调整宽度。普通书写不创建课堂 WebView。
- QuestionCapture 使用独立触摸层，把屏幕区域映射到可见笔记页，再在后台通过 NotebookRenderer 裁剪。只渲染笔记数据，不请求系统截屏。图片进入输入区，发送需确认。原生套索、压力采样和前缓冲绘制不触发课堂。
- 默认由模型判断必要性。纯文字请求不提供组件工具，回答完成后过滤组件。WebView 内嵌图用 pan-y 让浏览器处理纵向滚动，横向拖动达到阈值后才改变图形，展开后允许二维操作。
- StudyRoom 在工作线程用 NotebookRenderer 按选区坐标渲染并裁剪，预览再发送。服务端不接收整页文件。图片编码最长边 1400，文件选择器图像采样至约 1600。只加载内置 HTML，拦截非主文档请求，禁网络、文件、内容 URI 及跨站导航。AndroidX WebKit 通道仅对指定 HTTPS 虚拟来源的主框架开放。原生设置对话框单独处理密钥。
- TeachingProvider 定义流式生成、模型发现和停止。RemoteTeacher 分流到 Chat Completions 或 Responses，基于选中的模型构造请求。处理文本增量、函数参数分片、完成和错误事件，55 ms 合并刷新。关闭连接和请求 ID 共同防止停止后的旧分片污染新问题。只传入选中的上下文，不回传模型推理痕迹。
- InkVault 将凭据封装在 AES-GCM 密文中，随机 IV 与密文同存，密钥只存在 AndroidKeyStore，记录名绑定为 AAD。ChatLogin 按安装保存主机 UUID，以 127.0.0.1 随机端口接收系统浏览器回调，使用动态注册、PKCE S256、state、nonce、RS256 和公开 JWKS。检查 iss、aud、exp、sub、授权权限。账户按签发 client_id 区分。订阅固定访问公开模型与 Responses 端点，stream 为真，store 为假。第三方地址只可在兼容模式下设置。
- 会话以页面 ID 关联，AtomicFile 保存在应用私有 study-chats-v1.json。静态预览与可执行描述共享一个 media/lesson-UUID.png 文件。预览为标准 PNG 数据流，IEND 后追加 UTF-8 JSON、四字节大端长度和 MOW1 魔数。打开时检查应用 media 路径与长度上限，重新走协议校验。编辑时创建新文件，再以 applyPage 替换原图路径，保留图层、变换与撤销链。PDF 读取静态预览。外部图像优化器可能清除尾部数据。

## 消息协议 v1

权威实现为 classroom/protocol.js。消息由多个有序的 text、w 和 error 片段组成。文本支持 Markdown、表格、代码、KaTeX 与受限的 data 图片。组件来自 widget、interactive_widget、带 renderer 或 patch 的 json 围栏、纯 JSON 或 show_widget 工具参数 spec。回答结束后解析，失败时显示错误及原内容。模型决策不依赖问题关键词。纯文本回答无需组件。

组件具有 version、id、title、renderer、可选 controls 和 state。控件含 id、min、max、value、step 及 type。追问使用 patch 指向之前的 id，覆盖指定顶层字段，合并 state，重新校验后保留为新的回答。重新发起对话时把已操作的状态与历史一起序列化。组件参数和动画时间支持保存，恢复后默认暂停。

| renderer | 主要字段与计算 |
|---|---|
| polar、function、parametric | expression，参数方程另有 xExpr，区间 from、to，视野 scale，辅助线 aux |
| integral | 被积式、上下限、n。左端点和与 1024 子区间复合 Simpson 近似比较 |
| matrix | 按行四元数组，单位矩阵与目标矩阵线性插值，显示行列式 |
| surface、washer | 采用正交投影的可旋转线框，圆环绕 x 轴，额外字段 inner |
| pid | 二阶对象、单位负反馈、对输出求微分，半隐式 Euler 步长 0.005 秒 |
| geometry、steps、chart、formula | 可拖动点数组、分步文本、数据序列、LaTeX |
| mindmap | 主题 root、分支 branches，每组含 title 与 items。focus 为 0 时显示全部，正整数聚焦对应分支。panX 和 panY 记录平移 |
| custom | 受限 html、css，QuickJS 函数体 js，输入 p、t、point，输出 line、circle、text 数组 |

## 代码隔离和限制

数学解析器采用运算符优先级和函数白名单，不调用 eval 或 Function。自定义内容不拥有宿主 DOM。HTML 和 CSS 只允许少数标签和选择器，静态显示在 Shadow DOM。脚本在 Worker 内的 QuickJS WebAssembly 临时上下文执行。每帧限制堆 8 MiB、栈 256 KiB、解释时间 75 ms、输出 220000 字符和 1300 条绘制指令，外层 1800 ms 强制终止。运行库、KaTeX 字体等均内置。解释器配额不等于整个 WebView 进程的资源上限，仍需针对大量组件、超长对话及畸形输出开展压力测试。未开放任意 DOM API 或原生工具给模型。

## 官方接入依据

2026-12-30 阅读 [DeepSeek 入门](https://api-docs.deepseek.com/)、[模型元数据](https://api-docs.deepseek.com/api/list-models)、[流式聊天](https://api-docs.deepseek.com/api/create-chat-completion)、[OpenAI 快速开始](https://developers.openai.com/siwc/quickstart)、[开源客户端](https://developers.openai.com/siwc/token-sharing-open-source)、[注册与回调](https://developers.openai.com/siwc/token-sharing-open-source/sign-in)、[模型与推理](https://developers.openai.com/siwc/token-sharing-open-source/models-and-inference)、[OIDC 元数据](https://auth.openai.com/.well-known/openid-configuration) 及 [Android Keystore](https://developer.android.com/privacy-and-security/keystore)。
