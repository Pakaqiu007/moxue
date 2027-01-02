package com.allient.folio

import kotlin.math.abs

/** Immutable page references are shared with the editor's undo stack. Only commit allocates points. */
internal class InsertSpaceEngine(val plan: SpacePlan) {
    data class Edit(val before: NotebookPage, val after: NotebookPage, val splitY: Float, val deltaY: Float)
    private val page = plan.page
    // A fitted PDF can be split by SpacePlan, but never squeeze away its source rows.
    private val sheets = if (plan.infinite) emptyList() else page.images.filter {
        it.rotation == 0f && (it.gaps.isNotEmpty() || it.layerId == TEMPLATE_LAYER || page.isFittedPicture(it))
    }

    /** A negative drag can consume only empty paper immediately above the line. Leave the
     * sheet and template at their existing height; transfer unused space to the bottom. */
    fun clamp(splitY: Float, deltaY: Float): Float {
        if (!deltaY.isFinite() || deltaY == 0f || plan.lineAt(splitY, 0f) != splitY) return 0f
        if (deltaY > 0f) return deltaY
        var floor = if (plan.infinite) -100000f else 0f
        val index = plan.forbidden.binarySearch { if (it.endInclusive <= splitY) -1 else 1 }.inv() - 1
        if (index >= 0) floor = maxOf(floor, plan.forbidden[index].endInclusive)
        for (image in sheets) if (image.y < splitY) floor = maxOf(floor, image.y + image.height)
        return deltaY.coerceAtLeast((floor - splitY).coerceAtMost(0f))
    }

    fun edit(splitY: Float, deltaY: Float): Edit? {
        val dy = clamp(splitY, deltaY)
        if (dy == 0f) return null
        val after = if (!plan.infinite && dy > 0f) plan.insert(splitY, dy) ?: return null
            else translate(splitY, dy) ?: return null
        if (after == page) return null
        return Edit(page, after, splitY, dy)
    }

    private fun translate(line: Float, dy: Float): NotebookPage? {
        // Match NotebookJsonReader's coordinate domain. Never partially move or silently clamp a member.
        val range = if (plan.infinite) -100000f..100000f else 0f..1f
        val strokes = page.strokes.map { stroke ->
            if (stroke.points.isEmpty() || stroke.bounds.top < line) stroke else {
                if (stroke.bounds.top + dy !in range || stroke.bounds.bottom + dy !in range) return null
                stroke.copy(points = stroke.points.map { it.copy(y = it.y + dy) })
            }
        }
        val texts = page.texts.mapIndexed { i, t ->
            if (plan.textTop(i) < line) t else if (t.y + dy !in range) return null else t.copy(y = t.y + dy)
        }
        val images = page.images.map {
            if (it.y < line) it else if (it.y + dy !in range) return null else it.copy(y = it.y + dy)
        }
        val blocks = page.blocks.map {
            if (it.y < line) it else if (it.y + dy !in range) return null else it.copy(y = it.y + dy)
        }
        return page.copy(strokes = strokes, texts = texts, images = images, blocks = blocks)
    }
}

/** One gesture, at most one commit. Cancel is idempotent and invalidates late pointer events. */
internal class InsertSpaceController(private val engine: InsertSpaceEngine) {
    sealed interface State
    data object Idle : State
    data object Armed : State
    data class Dragging(val splitY: Float, val deltaY: Float) : State
    var state: State = Idle
        private set

    fun toggle() { state = if (state == Idle) Armed else Idle }
    fun cancel() { state = Idle }
    fun abortDrag() { if (state is Dragging) state = Armed }
    fun begin(splitY: Float) {
        if (state == Armed && engine.plan.lineAt(splitY, 0f) == splitY) state = Dragging(splitY, 0f)
    }
    fun move(deltaY: Float, pageHeightDp: Float): Float {
        val drag = state as? Dragging ?: return 0f
        val dy = engine.clamp(drag.splitY, deltaY)
        val shown = if (pageHeightDp.isFinite() && pageHeightDp > 0f && abs(dy) * pageHeightDp >= 8f) dy else 0f
        state = drag.copy(deltaY = shown)
        return shown
    }
    fun finish(): InsertSpaceEngine.Edit? {
        val drag = state as? Dragging
        cancel()
        return drag?.let { engine.edit(it.splitY, it.deltaY) }
    }
}
