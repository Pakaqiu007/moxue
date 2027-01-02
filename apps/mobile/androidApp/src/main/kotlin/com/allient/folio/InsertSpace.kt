package com.allient.folio

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import kotlin.math.abs
import kotlin.math.roundToInt

/** The selected paper, including its transform. Nothing is written to a view during a preview. */
internal class SpaceSession private constructor(
    val view: InkCanvasView,
    val side: DeskPage?,
    val plan: SpacePlan,
    val paper: RectF,
    val clip: RectF,
) {
    val controller = InsertSpaceController(InsertSpaceEngine(plan)).apply { toggle() }
    fun unchanged(): Boolean = view.isAttachedToWindow && view.isShown &&
        view.onScreen(RectF(0f, 0f, 1f, 1f)) == paper && view.matchesPage(plan.page)

    companion object {
        private fun InkCanvasView.matchesPage(page: NotebookPage) = !writing && !hasPendingEdits &&
            strokes == page.strokes && texts == page.texts && blocks == page.blocks && images == page.images &&
            layers == page.layers && paperGaps == page.gaps

        fun start(
            view: InkCanvasView?, side: DeskPage?, main: () -> NotebookPage, origin: Offset, size: IntSize,
            error: (String) -> Unit,
        ): SpaceSession? {
            fun refuse(text: String): SpaceSession? { error(text); return null }
            if (view == null || !view.isShown || view.width <= 0 || view.height <= 0)
                return refuse("请先打开可写的纸面")
            view.flushInput()
            val page = if (side != null) side.latest() else main()
            if (page == null || !view.matchesPage(page)) return refuse("页面正在更新，请稍后再试")
            if (page.images.any { view.visibleLayer(it.layerId) && view.spaceImages[it.path] == null })
                return refuse("底图未加载完成，暂时无法预览")
            if (page.layers.none { it.visible && !it.locked }) return refuse("请先选择可写图层")
            val paper = view.onScreen(RectF(0f, 0f, 1f, 1f))
            val local = Rect()
            if (!view.getLocalVisibleRect(local)) return refuse("请先将当前页移到可见区域")
            val window = IntArray(2).also(view::getLocationInWindow)
            val clip = RectF(local).apply { offset(window[0].toFloat(), window[1].toFloat()) }
            if (side == null && !clip.intersect(origin.x, origin.y, origin.x + size.width, origin.y + size.height))
                return refuse("请先将当前页移到可见区域")
            if (!view.infiniteCanvas && !RectF.intersects(clip, paper)) return refuse("请先将纸张移到可见区域")
            val plan = SpacePlan(page, view.pageShape, view.infiniteCanvas) {
                val box = view.textPageBounds(it)
                (box.top / view.pageHeight)..(box.bottom / view.pageHeight)
            }
            return SpaceSession(view, side, plan, paper, clip)
        }
    }
}

/** A height change also moves a boxed question. Retire annotations for the previous geometry. */
@Composable
internal fun FollowSpaceChanges(coach: InkCoachState, noteId: String, page: NotebookPage, side: Boolean) {
    var previous by remember(noteId, page.id, side) { mutableStateOf(page.gaps) }
    LaunchedEffect(noteId, page.id, side, page.gaps) {
        val before = previous
        previous = page.gaps
        if (before == page.gaps || coach.activePageId != page.id || coach.activeNoteId != noteId) return@LaunchedEffect
        coach.setArea(coach.answerArea?.onResizedSheet(before, page.gaps), practiceAnswer = !side)
    }
}

/** Last sibling of the editor. It owns the gesture before the pen, page swipe and list can see it. */
@Composable
internal fun SpaceOverlay(
    session: SpaceSession, current: () -> Boolean, close: () -> Unit,
    canUndo: Boolean, canRedo: Boolean, undo: () -> Unit, redo: () -> Unit,
    error: (String) -> Unit, commit: (NotebookPage) -> Unit,
) {
    val controller = session.controller
    DisposableEffect(session) { onDispose { controller.cancel() } }
    fun cancel() { controller.cancel(); close() }
    BackHandler { cancel() }
    val stale = "页面已变化，本次未插入"
    var hint by remember(session) { mutableStateOf("下拉留空，上推收紧，拉回取消") }
    if (!current()) {
        LaunchedEffect(session) { close(); error(stale) }
        return
    }
    fun finish(action: () -> Unit) {
        val valid = current() && session.unchanged()
        close()
        if (valid) action() else error(stale)
    }
    fun submit() {
        val gesture = controller.state as? InsertSpaceController.Dragging
        if (gesture == null || gesture.deltaY == 0f) { cancel(); return }
        finish {
            val result = controller.finish()
            if (result == null) error("没有可移动内容或超出范围") else commit(result.after)
        }
    }
    key(session) { PaperGestureOverlay(session.clip) {
        AndroidView(
            modifier = Modifier.fillMaxSize().testTag("insert-space-preview"),
            factory = { SpaceDragView(it, session) },
            update = { overlay ->
                overlay.onHint = { hint = it }
                overlay.onInsert = ::submit
                overlay.onCancel = ::cancel
            },
        )
        Surface(Modifier.align(Alignment.TopCenter).widthIn(max = 480.dp).fillMaxWidth(),
            shape = androidx.compose.foundation.shape.RoundedCornerShape(18.dp), color = FolioColors.Surface, shadowElevation = 3.dp) {
            Row(Modifier.padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).padding(start = 4.dp)) {
                    Text(if (session.side == null) "插入空白" else "副页 · 插入空白", fontSize = 14.sp,
                        color = ChromeInk, maxLines = 1)
                    Text(hint, fontSize = 11.sp, lineHeight = 14.sp, color = ChromeMuted,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                TextButton({ finish(undo) }, enabled = canUndo, modifier = Modifier.testTag("space-undo")) { Text("撤销") }
                TextButton({ finish(redo) }, enabled = canRedo, modifier = Modifier.testTag("space-redo")) { Text("重做") }
                TextButton(::cancel, modifier = Modifier.testTag("space-cancel")) { Text("取消") }
                TextButton(::submit, modifier = Modifier.testTag("space-done")) { Text("完成") }
            }
        }
    } }
}

/** Native one-pointer surface so a system CANCEL, second contact or palm rejection can never commit. */
internal class SpaceDragView(context: Context, private val session: SpaceSession) : View(context) {
    var onInsert: () -> Unit = {}
    var onCancel: () -> Unit = {}
    var onHint: (String) -> Unit = {}
    private val density = resources.displayMetrics.density
    private val controller = session.controller
    private val plan = session.plan
    private val paper = RectF(session.paper)
    private val clip = RectF(session.clip)
    private val shown = RectF()
    private val brush = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private var line = Float.NaN
    private var aligned = false
    private var downY = 0f
    private var positioning = false
    private var extra = 0f
    private var finger = MotionEvent.INVALID_POINTER_ID
    private var submitted = false
    private var preview: SpacePreview? = null
    private val lineY get() = paper.top + line * paper.height()
    private val handleX get() = shown.left + minOf(20f * density, shown.width() / 2f)
    private val normalHint = "拖圆点定位，下拉留空，上推收紧"

    init { contentDescription = "插入空白预览" }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        val xy = IntArray(2).also(::getLocationInWindow)
        paper.set(session.paper); paper.offset(-xy[0].toFloat(), -xy[1].toFloat())
        clip.set(session.clip); clip.offset(-xy[0].toFloat(), -xy[1].toFloat())
        if (plan.infinite) shown.set(clip) else shown.setIntersect(paper, clip)
        if (line.isNaN() && !shown.isEmpty) choose(shown.centerY())
    }

    private fun choose(y: Float) {
        val at = (y.coerceIn(shown.top, shown.bottom) - paper.top) / paper.height()
        val nearest = plan.lineAt(at, 32f * density / paper.height())
            ?.takeIf { paper.top + it * paper.height() in shown.top..shown.bottom }
        aligned = nearest != null
        line = nearest ?: at
        onHint(when {
            !aligned -> "这里有内容，把红线移到空白处"
            line != at -> "已移到旁边的空白处，往下拉就能留空"
            else -> normalHint
        })
        invalidate()
    }

    private fun isSpacePointer(tool: Int) = tool == MotionEvent.TOOL_TYPE_FINGER ||
        tool == MotionEvent.TOOL_TYPE_STYLUS || tool == MotionEvent.TOOL_TYPE_MOUSE

    private fun stop() {
        finger = MotionEvent.INVALID_POINTER_ID
        extra = 0f
        positioning = false
        parent?.requestDisallowInterceptTouchEvent(false)
        invalidate()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (submitted || shown.isEmpty) return true
        when (event.actionMasked) {
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_POINTER_UP -> {
                stop()
                controller.abortDrag()
                onHint("已取消本次拖动，可重新下拉或点取消退出")
            }
            MotionEvent.ACTION_DOWN -> {
                if (!shown.contains(event.x, event.y) || event.pointerCount != 1 ||
                    !isSpacePointer(event.getToolType(0))) return true
                parent?.requestDisallowInterceptTouchEvent(true)
                finger = event.getPointerId(0)
                downY = event.y
                val near = abs(lineY - downY) <= 16f * density
                positioning = near && abs(event.x - handleX) <= 24f * density
                if (!near || !aligned) choose(downY)
                if (aligned && !positioning) controller.begin(line)
            }
            MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> {
                if (finger == MotionEvent.INVALID_POINTER_ID || event.getPointerId(0) != finger) return true
                if (positioning || !aligned) {
                    positioning = true
                    choose(event.y)
                } else {
                    val drag = event.y - downY
                    extra = controller.move(drag / paper.height(), paper.height() / density)
                    onHint(when {
                        overLimit() -> "最多延长到 3 倍纸高，请往回拖"
                        extra > 0f -> "松手插入约 ${(extra * 100).roundToInt()}% 页高，拉回取消"
                        extra < 0f -> "松手收紧，拉回取消"
                        else -> normalHint
                    })
                    invalidate()
                }
                if (event.actionMasked == MotionEvent.ACTION_UP) {
                    val moving = !positioning && aligned
                    val canceled = (event.flags and MotionEvent.FLAG_CANCELED) != 0
                    stop()
                    if (moving || canceled) {
                        submitted = true
                        if (canceled) onCancel() else onInsert()
                    }
                }
            }
        }
        return true
    }

    private fun overLimit() = !plan.infinite && extra > 0f && plan.page.heightScale * (1.0 + extra) > MAX_PAPER_SCALE

    private fun drawSource(canvas: Canvas) {
        val v = session.view
        canvas.save()
        if (plan.infinite) canvas.drawColor(InfinitePaper.parse(plan.page.template)?.background ?: Color.WHITE)
        canvas.translate(paper.left, paper.top)
        canvas.scale(v.zoom, v.zoom)
        if (plan.infinite) {
            val bounds = canvas.clipBounds
            NotebookRenderer.drawInfinitePattern(canvas, plan.page.template, v.width.toFloat(),
                bounds.left.toFloat(), bounds.top.toFloat(), bounds.right.toFloat(), bounds.bottom.toFloat(), v.zoom)
        }
        NotebookRenderer.drawPage(canvas, plan.page, v.width, v.pageHeight, v.context.filesDir,
            allowImageDecode = false, viewportZoom = v.zoom, imageBitmaps = v.spaceImages)
        canvas.restore()
    }

    override fun onDetachedFromWindow() {
        if (android.os.Build.VERSION.SDK_INT >= 29) preview?.release()
        preview = null
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        if (line.isNaN() || shown.isEmpty) return
        val limit = overLimit()
        val color = if (!aligned || limit) 0xffdf493d.toInt() else 0xff0e8c81.toInt()
        val dy = if (limit) 0f else extra * paper.height()
        val bottom = if (plan.infinite) clip.bottom else minOf(clip.bottom, paper.bottom + maxOf(0f, dy))
        canvas.save()
        canvas.clipRect(shown.left, shown.top, shown.right, bottom)
        if (dy != 0f) {
            // Original geometry, clipped below the chosen line. Never resample or write the PDF picture.
            canvas.save()
            if (canvas.clipRect(shown.left, lineY + dy, shown.right, bottom)) {
                canvas.translate(0f, dy)
                if (dy > 0f && android.os.Build.VERSION.SDK_INT >= 29 && canvas.isHardwareAccelerated) {
                    val cache = preview?.takeIf { it.valid } ?: SpacePreview(width, height, ::drawSource).also { preview = it }
                    cache.draw(canvas)
                } else drawSource(canvas)
            }
            canvas.restore()
        }
        if (dy > 0f) {
            brush.style = Paint.Style.FILL
            brush.color = InfinitePaper.parse(plan.page.template)?.background ?: PagePaper.argb(plan.page.paperColor)
            canvas.drawRect(shown.left, lineY, shown.right, lineY + dy, brush)
            brush.color = 0x240eaa98
            canvas.drawRect(shown.left, lineY, shown.right, lineY + dy, brush)
        }
        brush.style = Paint.Style.STROKE
        for (i in 0..if (dy != 0f) 1 else 0) {
            val y = lineY + i * dy
            brush.strokeWidth = 3.5f * density; brush.color = Color.WHITE
            canvas.drawLine(shown.left, y, shown.right, y, brush)
            brush.strokeWidth = 2f * density; brush.color = color
            canvas.drawLine(shown.left, y, shown.right, y, brush)
        }
        brush.style = Paint.Style.FILL
        canvas.drawCircle(handleX, lineY, 13f * density, brush)
        brush.color = Color.WHITE; brush.strokeWidth = 1.8f * density
        for (sign in -1..1 step 2) {
            val y = lineY + sign * 6f * density
            canvas.drawLine(handleX - 4f * density, lineY + sign * 2f * density, handleX, y, brush)
            canvas.drawLine(handleX + 4f * density, lineY + sign * 2f * density, handleX, y, brush)
        }
        canvas.restore()
    }
}
