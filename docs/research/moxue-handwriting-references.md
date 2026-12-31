# 墨学手写伴学源码核对与本轮建议

2026-12-31 · Android 工作区静态快照 · 供 GPT、Gemini 交接

**先让模型可以说“看不清”，再把提示拆成四次本地展开。画布只显示能放得下的标记。** 例如学生把 `2x+3=11` 写成 `2x=14`，再写 `x=7`。第 2 行值得先看，第 3 行可能只是沿用上一步。若第 2 行的符号根本看不清，先请学生核对，不能把它算成移项错误。若只送了第 1、3 行，只能谈所见行。

| 顺序 | 可直接派发的任务 | 不增加的成本 |
| --- | --- | --- |
| 1 · GPT | 给题干和答题增加互斥的“待核对”结果。终检保留完整错误列表，先定位最早报告的独立错误，疑读不入卡。 | 无额外探测请求、无数据库升级 |
| 2 · GPT 定协议，Gemini 接交互 | 一次 HINT 选定行和提问方向，客户端按四级显示。练习题先看题干，解析单独展开。 | 升级提示零次读图、零次出题 |
| 3 · Gemini | 用现有投影画可避让的临时标记，拥挤时只留侧栏条目。 | 不改采样、前缓冲或笔迹存储 |

## 先扣除墨学已有能力

以下路径相对 [Android 源码包](../../apps/mobile/androidApp/src/main/kotlin/com/allient/folio/)，接口使用方式见 [阶段交接](../INK_COACH.md)。根目录无可用 Git 版本号，以下按实读符号定位。开发正在并行进行，合入前按方法复核。

| 关注点 | 已有路径与本轮差距 |
| --- | --- |
| 分行、定位、首错 | `InkSteps.kt` 的 `inkSheet`、`Line.score` 用可见笔迹、空间和可选落笔时间分组，按上、左编号。`InkSheet.select(HINT)` 取最后动过的两行再按编号排序，`CHECK` 取全部，超过 32 行被 `prepare` 拦截。`InkSheet.crop` 与 `AndroidInkTutor.kt/numberedBitmap` 分条绘制。无需再接整页截屏或模型坐标。`CoachProtocol.report` 按本次编号和版本绑定、排序，排序不证明因果。 |
| 辨识与提示 | `CoachProtocol.STEM` 只收题干，`HINT` 收单条提示，`CHECK` 收错误列表和归档信息。空错步与空标签配对，缺少“没看清”状态。严格字段、编号、长度校验不能防止 `shortTip`、`detail` 或 `knowledgeTag` 泄露答案。`InkResult.Offline` 已限本机转写。 |
| 识别与费用 | `InkTutorSession.prepare/confirm/send` 已有确切预览一次确认、并发门禁、版本失效、题干和报告各 16 份内存缓存。报告键含题目、动作、题干、区域、宽高比、编号映射及所选笔迹。文字题干首轮 1 次，图片题干首次成功流程 2 次，命中报告 0 次。网络失败及无效结果计尝试，未配置回退次数。这里的增量粒度是所选行集合，任一入选行变化仍会重送该组。出题走独立文本调用，不能把图片余量当作出题额度。 |
| 批注 | `InkSteps.kt/CanvasHintOverlay.project` 已拒绝旧版本，`AndroidInkTutor.kt/InkCanvasView.inkViewport` 已换算页面位置。核对时还未见编辑器使用它完成避让。编号图的左边距只服务模型预览。 |
| 记忆与练习 | 根文档中“StudyCoach 仅预留接口”已落后于当前源码。`LearningStore.archive/memories` 已按题更新且保留评分，`LocalStudyCoach.analyze/plan/generate` 已按卡去重、加权、排期、按标签出题。`CoachProtocol.practice` 校验 1–5 题、数量及去空白后的重复，未验证数学等价性。`PracticeDraft.insert` 已校验目标页和可写图层、仅写题干。仍须用户选卡并确认所发标签，禁止后台上传。 |

## 三项实施与验收

### 1 · GPT 让不确定结果先停下来

依据见下文 OpenNote 的行核对、MathMate 的首错与后续依赖。优先定好 `InkCoachContract.kt`，避免画布把所有成功解析都当作可判分报告。

- 在 `CoachProtocol.stem/report` 增加严格互斥的待核对分支。建议向界面返回 `InkResult.NeedsReview(version, source, step?, reason)`，来源只允许题干或答题，原因用短枚举表示符号不清、分行不清、缺上下文。题干不得带行号，答题疑读行必须在本次预览内，整段顺序不明可不指定行。混带评分、标签、未知编号或多余字段一律 `INVALID_RESPONSE`。正常判定保留原有严格校验。
- `InkTutorSession.confirm` 若题干待核对，停止第二次调用，不缓存猜测。答题待核对可复用已清晰转写的同题干，不把疑读结果放进可归档报告缓存。展示原预览及对应编号，允许重写、重选，题干可更正为文字并换题目 ID。重新 `prepare` 后仍须确认，取消不重发。已有 `stale` 检查和每次实际尝试计数照旧。
- `CHECK` 明示区分新增错误与沿用前错的结果，仅为独立错误给错因。保留所有独立错误，客户端用已排好序的首条错误作默认焦点，文案用“建议先看第 n 步”。没有独立证明时不要声称已证明首错。无错只说“本次未发现错误”。`HINT` 在编号断开时禁止把两行当相邻等式，无法仅凭当前行判断时请求核对。收卡沿用 `LearningStore.archive` 的版本、有错终检和人工确认条件。
- **代价与风险** 中等，涉及两种返回解析、会话和界面分支。暂不移植符号求解器。模型可能过度自信或过度退让，协议只能约束格式及后续动作。

**复现** 在 `InkTutorTest` 使用合成笔迹和计数型 `CoachTransport`。① 图片题干预算 2，第一次回复符号不清，断言仅扣 1 次、无第二次发送、无卡。② 文字题干返回第 2 行待核对，断言没有红叉、全对或收卡入口。混带错因或回传越界行须整包拒绝。③ 用开头三行，给定仅第 2 行为独立错误的样本，确认只记一次错因。另给两个独立错步倒序返回，两个都保留且先看较早行。④ 复用 `spatialOrderAndLastTwoAcrossEdits` 的 1、3 行，拒绝引用缺失的 2。途中擦除、切页、撤销后迟到结果不得覆盖新页。数学首错准确性要另测真实识别，样本只验证状态流。

### 2 · GPT 与 Gemini 把四级提示和答案分开

依据见下文 OpenNote 的提示阶梯与 MathMate 的练习答案隔离。墨学目前没有通用的本地标准答案，优先用本地句式控制可见信息。

- **GPT** 在 `CoachProtocol.HINT/report` 让同一次识别返回一个已核验编号和有限类别，例如等式平衡、符号、定义域、单位、通用检查。新增类别走白名单，缺上下文走第 1 项。HINT 的展示数据由本地模板构造，避免原样输出自由文本字段。保留 CHECK 的详细纠正，分开缓存。可沿用 `InkReport` 与单条 `CanvasHintOverlay`，给提示增加可选的结构化方向，勿把四级伪装成四个重复行号。
- **Gemini** 首次只显示一级，每点“再提示一点”本地前进一级。以上例依次问“先看第 2 行，哪一项变了？”“等式两边怎样才能保持相等？”“你在两边做的是同一种运算吗？”“把左右两边的操作分别写出来，先别化简，再对照。”编号不连续时改为单行自查。最后一步可能直接暴露结果时只给动作。第四级停住，终检保持独立确认。按版本、动作和目标行隔离展开状态，修改、换题或切页重置，缩放不重置。未展开内容不进入无障碍朗读或通知。
- **练习共用展示规则** 在用户选卡与确认标签后才调用 `LocalStudyCoach.generate`。只显示 `PracticeItem.question`，提示和解析分别手动展开，禁止从 `explanation` 截取前几句冒充提示。若自由文本提示无法排除剧透，使用同一套通用自查句。沿用同一 `PracticeDraft` 实例及 `NotebookEditor.kt/applyPage`，避免重组重建草稿反复插入。生成题干本身仍需人工预览。
- **代价与风险** 小到中等，新增少量中文句式和状态，牺牲部分自由讲解的针对性。不能仅靠“不给答案”的提示词或过滤等号宣称绝无剧透。

**复现** 文字题干预算 1，返回一次合法 HINT，连点到第 5 次仍只发 1 次且停在第四级。给旧格式的三个文本字段分别注入 `x＝4`、中文答案和完整解法，断言被拒绝或不可见，含无障碍树。换页或改笔回一级，原题缩放不多扣。用 `StudyCoachTest` 的假出题器检查未确认 0 次，确认后只发送所选标签和数量。练习揭示解析不重发，插入后只有题干，撤销一次恢复，切页或锁层拒写。评分、删卡后重读 `memories`，删除的证据不应继续发题。

### 3 · Gemini 让标记跟着纸面走，写满时退回侧栏

依据见下文 OpenNote 的标记与详情分层、ai-math-tutor 的候选位置避让。落点用 `NotebookEditor.kt` 当前纸面容器及对应的 `InkCanvasView`，每个窗格独立。

- 在布局有效后，以同一覆盖层坐标系计算 View 左上偏移，再做 `overlay.project(current, view.inkViewport(left, top))`。按可见纸面、窗格与分屏交集裁剪，目标完全离屏或版本不符则隐藏。重新布局、平移、列表滚动、分屏拖动和缩放都重投影。`InkCanvasView.applyDocumentViewport` 不回调 `onZoomChanged`，只监听缩放值会漏掉同倍率平移和列表位移。共享捏合时标记与纸面共用同一父变换，避免重复缩放。
- 优先放首个焦点行。按右、左、邻近空白的顺序尝试固定屏幕尺寸的编号标记，检查标记和短引线是否与扩张后的可见行框、已放标记、工具条及其他内容相交。占位应取 `InkSheet.steps` 全部可见行，不能只取错误行。未覆盖的区域若无法确认空白，退回窗格外的详情列表。无空位就只留列表项，禁止挤回笔迹或落在另一窗格。位置只重算矩形，勿逐帧重新聚类、裁图或识别。
- 标记和引线只绘制，不拦截笔或手势。展开详情用独立面板按钮，不编辑文档、写历史、生成可撤销笔迹或进入下次编号图。换题、换页、改笔时同步清层并 `invalidate`。原生套索保持本地操作。
- **代价与风险** 中等，主要在父容器坐标、滚动和触摸穿透。密集内容宁可少画，必须能从详情列表找到相应编号。

**复现** 合成三行，右侧放无错笔迹，左侧留白，再填满两侧。断言标记先换边，后退回列表。分别在 75%、100%、200% 缩放、同倍率平移、连续滚动、拖分隔条、切主副页测试。静止后引线指向对应行框，建议投影误差不超过 2 像素，所有标记留在本窗格。笔穿过原标记位置不断线，手指可滚动，展示和收起不改变两页撤销栈、笔迹数、识别次数。后台结果晚到、撤销后重绑以及页面未测量时均不闪现旧标记。

## 固定提交与证据边界

四个原仓库均可公开读取。通过 GitHub 原仓库核对默认分支提交、目录树和对应原始文件，以下链接全部固定到该次读取的提交。“已实现”指源码中存在可追踪逻辑，不能据此认定已稳定发布、中文识别可靠或教学有效。许可依据只覆盖所列仓库自身源码，本轮未引入任何第三方代码、模型、素材或依赖。

| 仓库与提交 | 根许可 | 判定 |
| --- | --- | --- |
| [XrxcGH/OpenNote · 103b71fd1f](https://github.com/XrxcGH/OpenNote/tree/103b71fd1f55af50bb9a8ac2142ee06295f3ef59) | [Apache-2.0](https://github.com/XrxcGH/OpenNote/blob/103b71fd1f55af50bb9a8ac2142ee06295f3ef59/LICENSE#L1-L72) | 步骤检查与提示有实现，稳定版开关关闭 |
| [zicojiao/ai-math-tutor · 2d87f0cd30](https://github.com/zicojiao/ai-math-tutor/tree/2d87f0cd30dec5e2c552aafccb121161906bea8c) | [MIT](https://github.com/zicojiao/ai-math-tutor/blob/2d87f0cd30dec5e2c552aafccb121161906bea8c/LICENSE#L1-L21) | 白板布局与部分规则有实现，长期错因追踪是路线图 |
| [anojaagnanes/mathmate-ai · 5abd6fd013](https://github.com/anojaagnanes/mathmate-ai/tree/5abd6fd013bf6ad94bef952a7b81d5270389b4f0) | [MIT](https://github.com/anojaagnanes/mathmate-ai/blob/5abd6fd013bf6ad94bef952a7b81d5270389b4f0/LICENSE#L1-L21) | 原型有真实逻辑，数学校验有范围限制 |
| [Tanweer-Ahmed-Chiktay/Lyrn_OS · 7b17903101](https://github.com/Tanweer-Ahmed-Chiktay/Lyrn_OS/tree/7b17903101373b3fc01cc663db7e2aa9268eb261) | [专有许可，第 2–6 节](https://github.com/Tanweer-Ahmed-Chiktay/Lyrn_OS/blob/7b17903101373b3fc01cc663db7e2aa9268eb261/LICENSE#L1-L49) | 可阅读，明确未授予开源许可，排除复用 |

### OpenNote · 读不清先核对，提示和解答分开

1. **已实现，非稳定版默认能力。** [stepCheck.ts · math.checkWork 注册](https://github.com/XrxcGH/OpenNote/blob/103b71fd1f55af50bb9a8ac2142ee06295f3ef59/app/src/features/page/registrations/stepCheck.ts#L9-L18)、[tutor.ts · hint/explain 注册](https://github.com/XrxcGH/OpenNote/blob/103b71fd1f55af50bb9a8ac2142ee06295f3ef59/app/src/features/page/registrations/tutor.ts#L22-L45) 接到实际命令。[math/flags.ts · flag](https://github.com/XrxcGH/OpenNote/blob/103b71fd1f55af50bb9a8ac2142ee06295f3ef59/app/src/features/math/flags.ts#L20-L49) 与 [tutor/flags.ts · TUTOR_FLAGS](https://github.com/XrxcGH/OpenNote/blob/103b71fd1f55af50bb9a8ac2142ee06295f3ef59/app/src/features/tutor/flags.ts#L1-L16) 对 stable 均关闭，不能据源码称正式版已默认开放。
2. **分行与疑读。** [rows.ts · rowsOf](https://github.com/XrxcGH/OpenNote/blob/103b71fd1f55af50bb9a8ac2142ee06295f3ef59/app/src/features/page/stepcheck/rows.ts#L37-L75) 用行中心和高度的中位数匹配，最多截取 60 行。[recognize.ts · readClusters/recognizeMath/readWith](https://github.com/XrxcGH/OpenNote/blob/103b71fd1f55af50bb9a8ac2142ee06295f3ef59/app/src/features/intel/math/recognize.ts#L76-L118) 统计未读出的字符簇，[gather.ts · inkLines](https://github.com/XrxcGH/OpenNote/blob/103b71fd1f55af50bb9a8ac2142ee06295f3ef59/app/src/features/page/stepcheck/gather.ts#L103-L130) 保留行框。[run.ts · checkMyWork](https://github.com/XrxcGH/OpenNote/blob/103b71fd1f55af50bb9a8ac2142ee06295f3ef59/app/src/features/page/stepcheck/run.ts#L38-L80) 先试算，再让未读、空白或不能解析为数学的手写行进入 [ConfirmLines.tsx · Confirm/confirmLines](https://github.com/XrxcGH/OpenNote/blob/103b71fd1f55af50bb9a8ac2142ee06295f3ef59/app/src/features/page/stepcheck/ConfirmLines.tsx#L8-L51)，编辑后重算，取消不展示判定。这是缺失或解析异常信号，不能检出所有“读错但合法”的符号。墨学继续按既有上限显式拦截，避免静默截断。
3. **首错有边界。** [check.ts · checkSteps](https://github.com/XrxcGH/OpenNote/blob/103b71fd1f55af50bb9a8ac2142ee06295f3ef59/app/src/features/math/stepcheck/check.ts#L675-L704) 将超时或无法判断标为未核验，前面出错后仍能跟上一步的行会标明沿用前步。[ladder.ts · planFor](https://github.com/XrxcGH/OpenNote/blob/103b71fd1f55af50bb9a8ac2142ee06295f3ef59/app/src/features/tutor/ladder.ts#L139-L177) 优先使用指定错误行，否则取首个明确错误，再处理其他疑点。该逻辑依赖本地数学分析，不能套用为墨学模型输出的正确性证明。
4. **四级与泄题。** [ladder.ts · ruleHint/guardedRuleHint](https://github.com/XrxcGH/OpenNote/blob/103b71fd1f55af50bb9a8ac2142ee06295f3ef59/app/src/features/tutor/ladder.ts#L229-L279) 逐步给位置、规则、引导问题、下一步，若下一步就是答案则收住。[engine.ts · acceptable/tutorReply](https://github.com/XrxcGH/OpenNote/blob/103b71fd1f55af50bb9a8ac2142ee06295f3ef59/app/src/features/tutor/engine.ts#L110-L155) 和 [guard.ts · leaks](https://github.com/XrxcGH/OpenNote/blob/103b71fd1f55af50bb9a8ac2142ee06295f3ef59/app/src/features/tutor/guard.ts#L575-L611)、[claimsAnswer](https://github.com/XrxcGH/OpenNote/blob/103b71fd1f55af50bb9a8ac2142ee06295f3ef59/app/src/features/tutor/guard.ts#L776-L798) 检查已知答案或直接宣告结果的措辞。云端不合格回退本地，设备分支可再试一次。[session.ts · nextHint/showSolution](https://github.com/XrxcGH/OpenNote/blob/103b71fd1f55af50bb9a8ac2142ee06295f3ef59/app/src/features/tutor/session.ts#L211-L258) 每级可重新调用，完整解答要求尝试和确认。[tutor.test.ts · 末步泄题用例](https://github.com/XrxcGH/OpenNote/blob/103b71fd1f55af50bb9a8ac2142ee06295f3ef59/app/src/features/tutor/tutor.test.ts#L166-L191) 是测试意图，未在本机运行。不能推断四级只调用一次，也无法证明英文规则覆盖中文。上文“一次取类别、四次本地展开”是墨学自己的预算设计。
5. **画布分层。** [overlay.ts · markButton](https://github.com/XrxcGH/OpenNote/blob/103b71fd1f55af50bb9a8ac2142ee06295f3ef59/app/src/features/page/stepcheck/overlay.ts#L110-L145) 基于行框右侧定位，[showMarks](https://github.com/XrxcGH/OpenNote/blob/103b71fd1f55af50bb9a8ac2142ee06295f3ef59/app/src/features/page/stepcheck/overlay.ts#L195-L222) 将标记放在文档层，详情另挂页面。[stepCheck.module.css · layer/mark](https://github.com/XrxcGH/OpenNote/blob/103b71fd1f55af50bb9a8ac2142ee06295f3ef59/app/src/features/page/stepcheck/stepCheck.module.css#L4-L32) 容器穿透但按钮仍可接收事件。未见该定位函数做密集行碰撞检测，也不能据此推断 Android 笔事件能穿透按钮。

### ai-math-tutor · 借鉴候选位置，不依赖整板和固定时限

1. **焦点与校验范围。** [board-understanding.ts · buildBoardUnderstanding](https://github.com/zicojiao/ai-math-tutor/blob/2d87f0cd30dec5e2c552aafccb121161906bea8c/apps/web/lib/math-tutor/board-understanding.ts#L10-L46) 按学生图形排序，最多 40 个，选中优先于最近修改再到末项。图形和数学步骤未必一一对应。[canvas_solution.ts · createCanvasSolutionCommandWithGemini](https://github.com/zicojiao/ai-math-tutor/blob/2d87f0cd30dec5e2c552aafccb121161906bea8c/apps/agent/src/canvas_solution.ts#L44-L58) 先尝试 [createDeterministicSolutionCommand](https://github.com/zicojiao/ai-math-tutor/blob/2d87f0cd30dec5e2c552aafccb121161906bea8c/apps/agent/src/canvas_solution.ts#L104-L120) 的限定题型，[createActiveLinearCorrection](https://github.com/zicojiao/ai-math-tutor/blob/2d87f0cd30dec5e2c552aafccb121161906bea8c/apps/agent/src/canvas_solution.ts#L331-L370) 直接检查活动项文本，可能给出正确值。生成结果解析异常可走 [createClarifyingCanvasCommand](https://github.com/zicojiao/ai-math-tutor/blob/2d87f0cd30dec5e2c552aafccb121161906bea8c/apps/agent/src/canvas_solution.ts#L947-L963)。活动项纠正无法证明首错，也不适合作为无剧透提示。
2. **真正接入的避让。** [math-tutor-workspace.tsx · canvas.apply_actions](https://github.com/zicojiao/ai-math-tutor/blob/2d87f0cd30dec5e2c552aafccb121161906bea8c/apps/web/components/math-tutor/math-tutor-workspace.tsx#L553-L558) 经 [applyTutorActions](https://github.com/zicojiao/ai-math-tutor/blob/2d87f0cd30dec5e2c552aafccb121161906bea8c/apps/web/components/math-tutor/math-tutor-workspace.tsx#L376-L388)、[apply-tutor-actions.ts · applyTutorActionBatch](https://github.com/zicojiao/ai-math-tutor/blob/2d87f0cd30dec5e2c552aafccb121161906bea8c/apps/web/lib/math-tutor/apply-tutor-actions.ts#L508-L521) 调用 [tutor-action-layout.ts · layoutTutorActions](https://github.com/zicojiao/ai-math-tutor/blob/2d87f0cd30dec5e2c552aafccb121161906bea8c/apps/web/lib/math-tutor/tutor-action-layout.ts#L59-L106)。[actionHintRect](https://github.com/zicojiao/ai-math-tutor/blob/2d87f0cd30dec5e2c552aafccb121161906bea8c/apps/web/lib/math-tutor/tutor-action-layout.ts#L332-L381) 优先目标图形边界，[placeRect](https://github.com/zicojiao/ai-math-tutor/blob/2d87f0cd30dec5e2c552aafccb121161906bea8c/apps/web/lib/math-tutor/tutor-action-layout.ts#L152-L220) 尝试多个区域并检查占位。[shouldFreelyOverlayTarget/getOccupiedRects](https://github.com/zicojiao/ai-math-tutor/blob/2d87f0cd30dec5e2c552aafccb121161906bea8c/apps/web/lib/math-tutor/tutor-action-layout.ts#L425-L443) 允许部分标记覆盖目标，[窄屏布局样本](https://github.com/zicojiao/ai-math-tutor/blob/2d87f0cd30dec5e2c552aafccb121161906bea8c/apps/web/lib/math-tutor/tutor-action-layout.test.ts#L100-L116) 还明确允许放到视口外，因此不能宣称绝不遮挡。[本地 hint-card 演示](https://github.com/zicojiao/ai-math-tutor/blob/2d87f0cd30dec5e2c552aafccb121161906bea8c/apps/web/components/math-tutor/math-tutor-workspace.tsx#L453-L478) 是固定动作，不能用作识别效果证据。
3. **缓存与计划。** [agent.ts · 缓存时限](https://github.com/zicojiao/ai-math-tutor/blob/2d87f0cd30dec5e2c552aafccb121161906bea8c/apps/agent/src/agent.ts#L19-L21)、[Agent 构造器内 getCanvasSnapshot](https://github.com/zicojiao/ai-math-tutor/blob/2d87f0cd30dec5e2c552aafccb121161906bea8c/apps/agent/src/agent.ts#L49-L91) 复用约 3 秒上下文和视觉摘要，[writeCanvasSolution](https://github.com/zicojiao/ai-math-tutor/blob/2d87f0cd30dec5e2c552aafccb121161906bea8c/apps/agent/src/agent.ts#L173-L179) 写后清缓存。[prepare_screenshot/get_screenshot_chunk](https://github.com/zicojiao/ai-math-tutor/blob/2d87f0cd30dec5e2c552aafccb121161906bea8c/apps/web/components/math-tutor/math-tutor-workspace.tsx#L501-L550) 和 [前端缓存时限](https://github.com/zicojiao/ai-math-tutor/blob/2d87f0cd30dec5e2c552aafccb121161906bea8c/apps/web/components/math-tutor/math-tutor-workspace.tsx#L70-L73) 的 60 秒用于截图分块传输。两种时限都不保证内容未变或用户次数不超限。[Roadmap](https://github.com/zicojiao/ai-math-tutor/blob/2d87f0cd30dec5e2c552aafccb121161906bea8c/README.md#L455-L462) 仍将长期错因记忆、更强苏格拉底策略列为计划，所核对的焦点与缓存代码不支持将其记作已交付。

### MathMate AI · 有边界的首错、记忆和变式

1. **先核对再检查。** [handwriting.tsx · edit/readImage](https://github.com/anojaagnanes/mathmate-ai/blob/5abd6fd013bf6ad94bef952a7b81d5270389b4f0/frontend/src/components/handwriting.tsx#L44-L70) 改字即撤销确认，本地快读模式可命中 [work-ocr-cache.ts · WorkOcrCache.key/get/set](https://github.com/anojaagnanes/mathmate-ai/blob/5abd6fd013bf6ad94bef952a7b81d5270389b4f0/frontend/src/lib/work-ocr-cache.ts#L1-L15) 的精确图片缓存，最多 5 项。[submit](https://github.com/anojaagnanes/mathmate-ai/blob/5abd6fd013bf6ad94bef952a7b81d5270389b4f0/frontend/src/components/handwriting.tsx#L111-L113) 要求已确认。注意快读无文本会自动尝试上传到其后端，[main.py · upload](https://github.com/anojaagnanes/mathmate-ai/blob/5abd6fd013bf6ad94bef952a7b81d5270389b4f0/backend/app/main.py#L325-L349) 按配置选择提供方，不能照搬到墨学。[providers.py · MetaAIProvider.request](https://github.com/anojaagnanes/mathmate-ai/blob/5abd6fd013bf6ad94bef952a7b81d5270389b4f0/backend/app/providers.py#L99-L126) 命中缓存后不再预扣，否则用 [meta_usage.py · reserve](https://github.com/anojaagnanes/mathmate-ai/blob/5abd6fd013bf6ad94bef952a7b81d5270389b4f0/backend/app/meta_usage.py#L14-L31) 按会话与总量预留预算。该分支的服务端记账不等于所有识别都受同一限制。
2. **有后端调用和测试。** [main.py · review_work_route](https://github.com/anojaagnanes/mathmate-ai/blob/5abd6fd013bf6ad94bef952a7b81d5270389b4f0/backend/app/main.py#L586-L602) 经 [orchestrator.py · TeachingSession.review](https://github.com/anojaagnanes/mathmate-ai/blob/5abd6fd013bf6ad94bef952a7b81d5270389b4f0/backend/app/agents/orchestrator.py#L5-L10)、[agents/maths.py · MathsAgent.review](https://github.com/anojaagnanes/mathmate-ai/blob/5abd6fd013bf6ad94bef952a7b81d5270389b4f0/backend/app/agents/maths.py#L4-L6)、[math_runtime.py · calculate/_worker](https://github.com/anojaagnanes/mathmate-ai/blob/5abd6fd013bf6ad94bef952a7b81d5270389b4f0/backend/app/math_runtime.py#L11-L29)、[maths.py · review_work](https://github.com/anojaagnanes/mathmate-ai/blob/5abd6fd013bf6ad94bef952a7b81d5270389b4f0/backend/app/maths.py#L9-L11) 到 [work_review.py · review_work](https://github.com/anojaagnanes/mathmate-ai/blob/5abd6fd013bf6ad94bef952a7b81d5270389b4f0/backend/app/work_review.py#L18-L74)。规范化改变输入会要求复核，疑问符号或受限定义域可停止判定。[线性分支](https://github.com/anojaagnanes/mathmate-ai/blob/5abd6fd013bf6ad94bef952a7b81d5270389b4f0/backend/app/work_review.py#L75-L105) 以首行唯一解为参照，找出首个不等价变形，其后均标依赖。纯数字等式独立判断，[fraction_work.py · fraction_review](https://github.com/anojaagnanes/mathmate-ai/blob/5abd6fd013bf6ad94bef952a7b81d5270389b4f0/backend/app/fraction_work.py#L8-L29) 另有分支。[test_work_review.py · 首错、规范化与不支持用例](https://github.com/anojaagnanes/mathmate-ai/blob/5abd6fd013bf6ad94bef952a7b81d5270389b4f0/backend/tests/test_work_review.py#L9-L44) 可作样例思路。首行若已抄错或后面另有独立错误，该策略会漏判。墨学应保留独立错误，不能一刀切忽略所有后续行。
3. **练习有范围。** [main.py · work_memory](https://github.com/anojaagnanes/mathmate-ai/blob/5abd6fd013bf6ad94bef952a7b81d5270389b4f0/backend/app/main.py#L557-L565) 按错误类别计数，分数加法的复习示例固定。上面线性分支也只有固定结构练习。[work_practice_route](https://github.com/anojaagnanes/mathmate-ai/blob/5abd6fd013bf6ad94bef952a7b81d5270389b4f0/backend/app/main.py#L627-L655) 的连续变式限分数题，[practice.py · PracticeAgent.generate_with_provider/generate/public](https://github.com/anojaagnanes/mathmate-ai/blob/5abd6fd013bf6ad94bef952a7b81d5270389b4f0/backend/app/agents/practice.py#L14-L57) 参考近期作答避重、调难，按有理数重新算答案，对外题目剔除答案。不能称为通用自适应出题。[作者列出的原型范围与计划](https://github.com/anojaagnanes/mathmate-ai/blob/5abd6fd013bf6ad94bef952a7b81d5270389b4f0/README.md#L278-L302) 也未声称生产验证。墨学已按复习进度加权，本轮无需另建记录库或复制固定题库。

### Lyrn_OS · 公开可读，专有许可，仅作事实核验

[LICENSE 第 2–4 节](https://github.com/Tanweer-Ahmed-Chiktay/Lyrn_OS/blob/7b17903101373b3fc01cc663db7e2aa9268eb261/LICENSE#L4-L34) 将通常阅读与特定评审授权区分，明确限制产品使用、改编和再分发。不能把公开仓库或其中的开源依赖当作整个项目的开源许可。未取用其代码、素材或提示词。

- [whiteboard.mjs · buildBoardImage/getVisualContext](https://github.com/Tanweer-Ahmed-Chiktay/Lyrn_OS/blob/7b17903101373b3fc01cc663db7e2aa9268eb261/whiteboard.mjs#L92-L129) 可附加白板图，[app.js · checkPaperWalkthrough](https://github.com/Tanweer-Ahmed-Chiktay/Lyrn_OS/blob/7b17903101373b3fc01cc663db7e2aa9268eb261/app.js#L2992-L3035) 检查输入后调用观察服务。[api/studio.js · handler 的 observe 分支](https://github.com/Tanweer-Ahmed-Chiktay/Lyrn_OS/blob/7b17903101373b3fc01cc663db7e2aa9268eb261/api/studio.js#L34-L94) 依据场景边界提供落点，并由模型描述首个问题。这里没有可验证的逐行首错求解或逐矩形避让保证。
- [app.js · createLessonOpeningPlan/buildFallbackSteps](https://github.com/Tanweer-Ahmed-Chiktay/Lyrn_OS/blob/7b17903101373b3fc01cc663db7e2aa9268eb261/app.js#L340-L366) 同时存在服务入口和本地后备内容。[api/tutor.js · handler 的 lesson-plan 分支](https://github.com/Tanweer-Ahmed-Chiktay/Lyrn_OS/blob/7b17903101373b3fc01cc663db7e2aa9268eb261/api/tutor.js#L40-L68) 请求分段讲解并限制返回段数，允许示范题在末段给出答案。三至四段讲解不能当作四级防剧透提示的证据。

## 验证与交接边界

- **已做** 只读核对四个固定提交、墨学 Kotlin 源码、测试定义及交接文档。只新增此报告。未运行第三方代码，未连接模拟器或触发构建，未调用收费模型、上传项目或用户材料。未发布、未开 PR。
- **协议样本待开发者运行** 用 `InkTutorTest`、`StudyCoachTest` 覆盖上述输入矩阵，另验重复字段、非法枚举、超时、取消、并发、预算用尽、命中缓存和重试。不能以样本判定数学准确率。
- **设备回放待开发者运行** 仅隔离模拟器开发包。现有 `InkCoachDeviceTest.actualRendererProducesMarksOutsideInkAndLeavesOriginalUntouched` 验的是编号位图，`confirmedCheckUsesProviderAndCardSurvivesReopenGradeAndDelete` 使用假提供方，均不证明实时批注对齐。补充第 3 项界面回放。涉及学习资料或错题时跑 `LearningTest`、`DualPenTest`、`RainDeskTest` 离线用例及 classroom 浏览器回归，涉及平移时加 `PaperPanTest`、`NotebookScrollPenTest` 相关手势用例。无须连真实课堂。
- **真实识别未验证** 仅在用户授权范围内另测合成单栏、缺笔符号、上下标、分数、双栏与回改题，分别记录判读、首错定位、独立错因和实际次数。只记汇总，禁止记录正文、图片、密钥。扫屏专用测试与伴学链路分开，不能互相替代。
