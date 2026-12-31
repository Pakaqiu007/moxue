# 墨学架构与协议

## 扫屏背诵与学习资料

QuestionCapture 的 Scan 分支将当前活动页与可见区域相交。StudyCrop 保存纸面范围和页面快照。ScanDialog 独立调用当前视觉模型，输出限定为 create_study_covers 和至多 24 个归一化矩形。校验后从截图映射到纸面，裁剪到可见区。NotebookEditor 核对原页、内容和可写层，整批通过 applyPage 或 DeskPage.applyPage 进入撤销栈。普通聊天、资料和组件无权触发此动作。

LearningStore 在应用私有 SQLite 库 learning.db 保存资料、FTS4 索引和复习卡。导入以文档为事务单位，按页切成最多 960 字符、重叠 120 的片段。中文用单字和相邻双字建索引，英文和数字按词。查询在勾选来源内按命中和原句匹配排序，轮流从不同来源选取。概览按位置抽样。WebView 只收到候选片段，确认后将勾选内容加在当轮用户消息内，受既有上下文长度限制。历史只存关联 ID 和出处，用户主动复制、模型复述的内容除外。

classroom/learning.js 管理引导提示、资料选择、错题卡和复习。可选 review 围栏经字段校验后填错因和标签。图片按消息在内存临时保留最近五张，存卡可选最近三张，卡片序列化后小于 180 万字节。重做默认隐藏背面，交互组件重走 validate 和隔离渲染。评分沿用 SpacedRepetition 和本地日期。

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
| custom | 受限 html、css，QuickJS 函数体 js，输入 p、t、point，输出 line、circle、text 数组 |

## 代码隔离和限制

数学解析器采用运算符优先级和函数白名单，不调用 eval 或 Function。自定义内容不拥有宿主 DOM。HTML 和 CSS 只允许少数标签和选择器，静态显示在 Shadow DOM。脚本在 Worker 内的 QuickJS WebAssembly 临时上下文执行。每帧限制堆 8 MiB、栈 256 KiB、解释时间 75 ms、输出 220000 字符和 1300 条绘制指令，外层 1800 ms 强制终止。运行库、KaTeX 字体等均内置。解释器配额不等于整个 WebView 进程的资源上限，仍需针对大量组件、超长对话及畸形输出开展压力测试。未开放任意 DOM API 或原生工具给模型。

## 官方接入依据

2026-12-30 阅读 [DeepSeek 入门](https://api-docs.deepseek.com/)、[模型元数据](https://api-docs.deepseek.com/api/list-models)、[流式聊天](https://api-docs.deepseek.com/api/create-chat-completion)、[OpenAI 快速开始](https://developers.openai.com/siwc/quickstart)、[开源客户端](https://developers.openai.com/siwc/token-sharing-open-source)、[注册与回调](https://developers.openai.com/siwc/token-sharing-open-source/sign-in)、[模型与推理](https://developers.openai.com/siwc/token-sharing-open-source/models-and-inference)、[OIDC 元数据](https://auth.openai.com/.well-known/openid-configuration) 及 [Android Keystore](https://developer.android.com/privacy-and-security/keystore)。
