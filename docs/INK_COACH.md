# 墨学手写伴学 · 识别与记忆接口

工作区为 `C:\Users\leon\orca\projects\墨学`，Android 源码包为 `apps/mobile/androidApp/src/main/kotlin/com/allient/folio`。画布和课堂通过下列接口使用原生识别结果。无需改采样或前缓冲路径。

## 本轮接入

| 结果 | 界面与后续操作 |
| --- | --- |
| `InkResult.NeedsReview(version, source, step, reason)` | 检查版本，清除旧报告与评分入口。用 `reason.label` 说明疑点，显示刚确认的预览。STEM 用题干图，ANSWER 用编号图，step 可空。没有评分、卡片或记忆，不展示通过或错误。 |
| `Ready` 且为 HINT | 取 `val o = report.overlays.single()`，初值 1，显示 `o.hintAt(level)`。逐次本地展开，达到 `o.hintCount` 就停。未展开内容不进入通知或无障碍树。按 version、action、box.step 隔离进度，改笔换页重置，缩放不重置。 |
| `Ready` 且为 CHECK | `report.firstError` 决定“建议先看第 n 步”的位置。独立错步见 `independentErrors`，全部条目见 `overlays`。非空的 `dependsOnStep` 表示沿用前错，不另记错因。无错仅提示“本次未发现错误”。只在 `report.canArchive(currentVersion)` 且用户确认时归档。 |

待核对时不得把已消费的预览再次交给 confirm。取消即停。用户可核对后重写、补充或重选，递增 revision 并 invalidate，再 bind、prepare，待用户确认后重新提交。题干改为文字或换图需更换 questionId。若原文无误也可显式重新预览并重试，仍按实际发送计数。图片题干待核对时只扣 1 次，不发答题图、不缓存猜测。答题待核对时复用已清晰转写的同题题干，不缓存疑读报告。不会自动重试或把用户核对视作判分。

用 `inkTutor(context, budgetMode.limit, transport)` 初始化，切换模式时调用 `tutor.setLimit(mode.limit)`。已用次数和缓存不清零，调低到已用量以下会拦截后续发送。确认前检查能否覆盖整次请求，每次发送前还会重新检查。已发出的请求计费尝试不会撤回。缓存命中、离线转写和本地揭示均不扣看图次数。

### 模型返回样本

每次只能返回一个 JSON 对象。来源由客户端请求决定，模型不得指定。待核对原因只允许 symbol、layout、context。题干不得含行号，答题的 symbol 必须给出本次编号，layout 和 context 可省略行号。与题干、评分或标签混写，引用未展示步骤，或包含其他字段，一律拒绝整包。

```json
{"status":"needs_review","reason":"symbol","step":2}
```

HINT 每次只选本次编号图里的一行，按顺序返回 2 至 4 条不同的 hints。首条用于纸面追问，后续只在明确展开时显示，末条可为带 □ 的局部式。没有额外的“再提示”请求。编号不连续时只自查目标行，缺上下文转待核对。方向可省略，若有则只接受 balance、sign、domain、unit、general。旧版仅有 direction 时使用相应四级本地提示。更早的 shortTip、detail、knowledgeTag 三字段校验后全部丢弃，回退通用四级提示。

```json
{"steps":[{"step":2,"type":"hint","direction":"balance","mark":"circle","span":"left","hints":["左边的常数项怎样消去？","两边同时减去哪个数？","2x + 3 − □ = 11 − □"]}]}
```

HINT 与 CHECK 共用 `CanvasHintOverlay.mark` 和 `span`。InkMark 取 UNDERLINE、CIRCLE、ARROW、BRACKET，InkSpan 取 WHOLE、LEFT、MIDDLE、RIGHT，JSON 使用小写。缺省为整行下划线。位置不确定时省略 span 或用 whole。左右和中间均相对于投影后的行框粗略分区，不定位单字或符号。禁止回传坐标，未知枚举拒绝整包。CHECK 独立错误的短引导用 `o.guide ?: o.shortTip`，详细纠正仅在终检查看。CHECK 的 hintCount 为 0。

终检中的 consequence 只可指向更早且同包存在的独立 error，不可串联、重复或附带错因。旧格式 error 继续视为独立错步。按行号排序仅用于建议，不能据此证明数学上的首错。LearningStore 在写入前复查版本与依赖，只以独立错步生成知识点和纠正正文，同题仍更新原卡并保留评分。全局 mistakeTags 按协议仅列独立错因，服务端语义准确性仍需人工核对。

```json
{"steps":[{"step":2,"type":"error","shortTip":"核对符号","detail":"在等式左右写出相同运算","knowledgeTag":"等式","mark":"underline","span":"right","guide":"右边也减去同一项了吗？"},{"step":3,"type":"consequence","dependsOnStep":2}],"summary":"复查等式变形","problemType":"方程","mistakeTags":["移项符号"]}
```

变式题沿用 PracticeItem。生成一次后仅显示 question，手动揭示 hint 与 explanation。短提示通过校验则保留，方向代码走本地模板，无法安全展示的普通文本回退通用句式。富文本与明显带解答的题干拒绝整包。

```json
{"items":[{"question":"解方程 2x+3=11","hint":"先核对常数项的符号","explanation":"两边同时减去3，再除以2，解得x=4"}]}
```

`PaperHintPolicy.kt` 限定单行 3 至 48 字的中文追问或操作，检查归一化文本、控制字符、富文本、直接答案、额外行号与题干外数字。仅最后一级可单列未完成式，有等号时右侧须有 □。新 HINT 和 CHECK 的 guide 校验失败返回 INVALID_RESPONSE，计入已发送次数，不缓存结果。限制可能拒绝有效句子，尤其是复杂公式或只写在草稿上的数字。规则无法证明数学正确性，也无法排除所有语义剧透。所有字段仅作文本展示，不拼接进 HTML、脚本或链接。

## 编辑器调用

- `InkCoachContract.kt`、`InkSteps.kt` 定义版本、行号、页面比例坐标及裁剪。每个编辑器会话持有一个 `val tutor = inkTutor(context, limit)`，预算由用户选定，跨页共用。用稳定的 noteId、真实 page.id 和题目 ID 建立 InkQuestion，替换题干时换题目 ID。每次笔迹提交、橡擦、撤销、切题、切页、切主副本、修改答题区都同步递增 revision，调用 `tutor.invalidate(revision)`，清覆盖层并取消旧协程。缩放平移仅重投影。
- 点击时先 flushInput，读取当前页面及经用户选定的可见答题区。用 `view.inkViewport(left,top).document(rect)` 把覆盖层像素换成文档范围。页面左上为原点，横纵分别除页面宽高。left、top 是 View 在覆盖层内的位置。后台构建快照时传入从 UI 线程读取的 view.pageShape 和不可变笔迹列表。

```kotlin
val v = InkVersion(InkQuestion(noteId, page.id, questionId), revision)
val snapshot = withContext(Dispatchers.Default) {
    inkSheet(v, page, area, aspect, startedMs)
}
if (!tutor.bind(snapshot)) return@launch
val result = tutor.prepare(InkRequest(v, InkAction.HINT, stem))
```

- `InkTutorSession.kt`、`AndroidInkTutor.kt` 处理会话与原生识别。stem 可用 `InkStem.Text(text)`、`pictures.coachStem(pictureId)` 或 `InkStem.Picture { capturedJpeg }`。使用 StudyRoom 的 QuestionPictures 和 historyIO。prepare 不联网，命中缓存直接返回 Ready。Preview 要展示 answerJpeg 和非空的 stemJpeg，用户确认后调用 `tutor.confirm(result.value)`。每个预览只能确认一次，失败重新 prepare。busy 时拒绝并发。页面变更后检查 report.version，调用 `overlay.project(current, view.inkViewport(left,top))`，null 时丢弃。
- 首次图片题干消耗一次，随后一次提示或终检各消耗一次。文本题干直接跳过读图。预算不足会在预览前拦截，网络失败或无效输出计入尝试次数，未配置模型不扣次数。显示 `tutor.budget` 的 used、limit、busy。提示与终检缓存分开，同版本可从 HINT 切 CHECK。旧题干及结果只保留各 16 份内存缓存。
- 离线按钮用 `tutor.offline(v)`。先调用 HandwritingRecognizer.readInstalled，缺包、失败或空结果时，AndroidInkTutor 用无编号的选区笔迹位图和 CourseOcr 备用识别，最多 32 行。该路径不下载语言包，不调用教师，不消耗预算。使用 `InkResult.Offline.source.label` 区分 HANDWRITING 与 OCR，文本仅供核对，不生成点评、评分或记忆。两者均失败时显示 OFFLINE_UNAVAILABLE，区域过大时提示 TOO_MANY_STEPS。OCR 对手写、上下标和公式可能漏读或误读。
- `CoachProtocol.kt` 严格校验 JSON 和本次允许的 step。提示最多裁最近两行，终检一次处理全部编号行，最多 32 步。独立错步含 type、shortTip、detail、knowledgeTag，终检另含 summary、problemType、mistakeTags。调用既有 RemoteTeacher，60 秒超时。STALE 静默丢弃，BUSY 等待，EMPTY 或 TOO_MANY_STEPS 请重选区域，其他错误显示重试或配置入口。禁止把原始返回或图片写日志。

## 记忆和回写

`StudyCoach.kt`、`LocalStudyCoach.kt`、`LearningStore.kt` 复用 learning.db v2。用户确认后在学习 IO 线程执行 `store.archive(report, currentVersion)`，只收有错步的终检。相同题目更新同一卡片，保留评分。删除和评分沿用已有 dropCard、grade。用 `store.memories(100, offset)` 分页读取，按用户选择传给 `LocalStudyCoach(teacherTransport(context)).analyze(selected)`。按卡 ID 和规范化标签去重，逾期、复习失败和有错因的卡权重较高，连续掌握降低权重。plan 使用本地纪元日。仅确认后调用 generate(goal)，只发主题、题型、结构化错因标签和数量，不发原文、卡 ID 或图像。捕获 CoachFailure.error，取消继续向上传播。用 `PracticeDraft(noteId, page.id, item, area).insert(noteId, page, layerId)` 生成含题干的新页状态，交由现有 applyPage 纳入撤销栈。

旧笔迹只有单笔相对时间。新笔可按 stroke.id 记录单调时钟落笔毫秒传入 startedMs，旧笔按存储顺序排在新笔之前。多栏、跨行长笔、上下标和极密公式需要预览确认。编号图只绘制选区内可见手写，分行排列，排除背景图片、图形和文本框。出题和批改均未跑真实收费服务，协议样本不代表模型准确率。

## 复验

从根目录执行。测试文件在 androidApp 的 src/test 和 src/androidTest，包括 PaperHintTest、InkTutorTest、StudyCoachTest、InkCoachUiLogicTest、InkCoachDeviceTest、LearningTest、DualPenTest、RainDeskTest。课堂预览修复在 classroom/style.css，已重建 assets/classroom/index.html。

```powershell
$tools = "$env:LOCALAPPDATA\MoxueTools"
$env:JAVA_HOME = "$tools\jdk-21.0.13.1+2"
$env:ANDROID_HOME = "$tools\sdk"
Push-Location apps/mobile
& "$tools\gradle-9.9.4\bin\gradle.bat" --offline --no-configuration-cache --max-workers=4 :androidApp:testDebugUnitTest --rerun :androidApp:assembleDebug :androidApp:assembleDebugAndroidTest :shared:testAndroidHostTest :link:test
Pop-Location
Push-Location classroom
npm.cmd ci --offline --no-audit --no-fund
node build.mjs
node test.mjs
Pop-Location
```

设备仅用专用空白 API 34 模拟器。先跳过首次领域选择、关闭系统全屏提示。安装 debug 和 androidTest 两个 APK，执行以下命令，替换设备序列号。排除 RainDeskTest 的手动联网二维码用例。

```powershell
$adb = "$env:ANDROID_HOME\platform-tools\adb.exe"
$serial = 'emulator-5586'
$apk = 'apps/mobile/androidApp/build/outputs/apk'
& $adb -s $serial install -r "$apk/debug/androidApp-debug.apk"
& $adb -s $serial install -r "$apk/androidTest/debug/androidApp-debug-androidTest.apk"
$tests = @('InkCoachDeviceTest','LearningTest','DualPenTest','RainDeskTest#offlineLessonSharesFollowLogicWithoutOnlineSession','RainDeskTest#onlyEnrolledLiveClassesAreListed','RainDeskTest#timelineWinsAndPagesAreOneBased','RainDeskTest#mediaScope','RainDeskTest#snapshotCombinesLockedPageAndHandwriting')
$classes = ($tests | ForEach-Object { "com.allient.folio.$_" }) -join ','
& $adb -s $serial shell am instrument -w -e class $classes org.moxue.notes.dev.test/androidx.test.runner.AndroidJUnitRunner
```

## 纸面批注与离线回退复验

本轮避开正在运行的 Android 打包任务。以已有 debug 类库、Android SDK 37.2 和本地缓存依赖为类路径，使用 Kotlin 2.5.0 的 `K2JVMCompiler -jvm-target 11` 在独立临时目录编译当前源码，含 AndroidInkTutor、CourseOcr、会话、协议、记忆和测试。运行 `org.junit.runner.JUnitCore` 通过 50 项，PaperHintTest 10 项、InkTutorTest 28 项、StudyCoachTest 6 项、InkCoachUiLogicTest 6 项。可在 apps/mobile 用以下命令复跑相同测试集。

```powershell
& "$env:LOCALAPPDATA\MoxueTools\gradle-9.9.4\bin\gradle.bat" --offline --no-configuration-cache :androidApp:testDebugUnitTest --rerun --tests '*PaperHintTest' --tests '*InkTutorTest' --tests '*StudyCoachTest' --tests '*InkCoachUiLogicTest'
```

- 合成样本覆盖方程、去括号、几何和单位换算，含 2 至 4 层提示、旧格式、粗定位、题干外数值、答案泄露、富文本、异常编号、待核对互斥、预算、缓存重绑和过期结果。
- 已核对 ML Kit 16.0.1 依赖，并只读检查已有 debug APK。包内包含 Hani_ctc、Latn_ctc 光学模型和四种 ABI 的 libmlkit_google_ocr_pipeline.so。CourseOcr 使用随包的中文识别器。手写转写限时 15 秒，备用 OCR 在 IO 线程上等候至多 30 秒。取消或换页后不交付迟到结果。
- 本轮离线测试注入本机识别回调，验证优先级、失败、取消、版本与零网络请求。未验证设备上的识别耗时、精度、视图位置或正式包内容。未操作模拟器、调用收费模型、重新打包或发布。

## 上一轮底层复验记录

在 apps/mobile 使用上面的本地 Gradle，参数为 `--offline --no-configuration-cache --max-workers=3`。未操作模拟器、使用付费模型或发布。

- `:androidApp:testDebugUnitTest --rerun :androidApp:compileDebugAndroidTestKotlin` 通过。InkTutorTest 28 项、StudyCoachTest 6 项，零失败零跳过。用相同编译产物直接运行 `org.junit.runner.JUnitCore com.allient.folio.InkTutorTest com.allient.folio.StudyCoachTest` 再次通过 34 项。
- `--continue :link:test --rerun :androidApp:testDebugUnitTest --rerun :androidApp:compileDebugAndroidTestKotlin` 通过。link 33 项，伴学 34 项，Android 设备测试仅编译。
- `:shared:testAndroidHostTest --rerun` 在并行接入时通过 405/406 项。唯一失败为 `InterfaceColourTest.screensUseTheTokens`，定位到画布 InkCoach.kt 中的硬编码颜色。已通知 UI 负责人替换为主题颜色并复跑。
- 样本覆盖疑读互斥、混入标签、缺号、顺序颠倒、连带依赖、收卡门禁、旧提示泄露防护、级别上限、缓存重绑、确认前及请求中调额、超时重试、取消与迟到回包。归档验证到 LearningStore 共用的 canArchive 门禁和 independentErrors 过滤，未在本轮复跑 SQLite 设备用例。样本不能证明模型实际判读正确或界面无障碍树显示正确。

## 第一阶段历史结果

从原工作区当前文件复制并比对 1,071 份源码、资源、测试、配置与随附说明，保留了未提交版本。原工程保持只读。未迁入原工程的 .git、工作缓存、APK、密钥或签名材料。课堂内置 HTML 和 viewer 资源是 Android 运行所需的已跟踪文件。

- Gradle 离线编译 assembleDebug 和 assembleDebugAndroidTest 通过。testDebugUnitTest 实跑 21 项，含 InkTutorTest 16、StudyCoachTest 5。另用 :shared:testAndroidHostTest --rerun :link:test --rerun 实跑 406 和 33 项。共 460 项，无失败、无跳过。
- 专用 API 34 模拟器执行上述 am instrument，28/28 通过，含 InkCoachDeviceTest 2、LearningTest 18、DualPenTest 3、RainDeskTest 5。学习页首轮被系统全屏引导挡住，旧的测试定位和自动分屏流程也已更新。实测 WebView 收卡表单曾挤掉题图，修复后验证原图宽度和显示高度、收卡及复习。设备缺中文离线语音，覆盖的是明确提示不可用的路径。
- npm ci、node build.mjs、node test.mjs 通过，浏览器 5 组通过。apksigner verify 退出码 0，覆盖安装后 am start -S -W 冷启动状态 ok。未运行付费模型、联网二维码、真机笔键或发布流程。
- 测试机已关闭。如需复用本机隔离环境，在 PowerShell 设定 $env:ANDROID_AVD_HOME="$env:TEMP\mxInk16c3"，使用 SDK emulator.exe 启动 ink16，指定空闲端口并核对设备名。不要使用其他会话的设备。
