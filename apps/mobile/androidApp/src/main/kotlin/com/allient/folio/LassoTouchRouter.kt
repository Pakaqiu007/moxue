package com.allient.folio

import kotlin.math.hypot

/** Which part of an active selection a pointer landed on. */
internal enum class SelectionHitTarget {
    None,
    ActionButton,
    CornerResize,
    RotateKnob,
    SideStretch,
    MoveBody,
}

internal data class SelectionHitResult(
    val target: SelectionHitTarget,
    val cornerIndex: Int = -1,
    val stretchAxis: Int = 0,
    val stretchSide: Int = 0, // -1 = left/top, +1 = right/bottom
    val actionIndex: Int = -1,
)

/** How a single-finger ACTION_DOWN should be routed when single-finger scrolling (stylus-only writing) is active. */
internal enum class FingerLassoRoute {
    /** Finger hit an active selection body/handle/action bar (or MoveSelection mode) -> grab and manipulate selection, never scroll canvas. */
    ManipulateSelection,
    /** Finger landed outside an active selection -> drag scrolls/pans canvas preserving selection; short tap dismisses selection. */
    DismissOnTapOrNavigateCanvas,
    /** No active selection -> normal canvas scroll/pan behavior. */
    NavigateCanvas,
}

/**
 * Pure-Kotlin hit-testing and touch routing for lasso/transform selections so finger and stylus
 * share identical manipulation capabilities (with generous finger handle hit targets) while keeping
 * single-finger canvas scroll/fling completely intact outside the selection.
 */
internal object LassoTouchRouter {
    const val FINGER_CORNER_DP = 34f
    const val STYLUS_CORNER_DP = 30f
    const val FINGER_ROTATE_DP = 30f
    const val STYLUS_ROTATE_DP = 22f
    const val FINGER_SIDE_DP = 28f
    const val STYLUS_SIDE_DP = 24f
    const val FINGER_ACTION_PAD_DP = 4f

    fun hitTest(
        px: Float,
        py: Float,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        actionRects: List<FloatArray>,
        rotateX: Float,
        rotateY: Float,
        zoom: Float,
        density: Float,
        isFinger: Boolean,
        allowTransformFrame: Boolean,
        allowMoveBody: Boolean,
    ): SelectionHitResult {
        val d = density / zoom.coerceAtLeast(0.01f)
        val width = (right - left).coerceAtLeast(0f)
        val height = (bottom - top).coerceAtLeast(0f)

        // 1. Action bar buttons first (exact hit, then small finger comfort pad).
        for (i in actionRects.indices) {
            val r = actionRects[i]
            if (px >= r[0] && px <= r[2] && py >= r[1] && py <= r[3]) {
                return SelectionHitResult(SelectionHitTarget.ActionButton, actionIndex = i)
            }
        }
        if (isFinger && actionRects.isNotEmpty()) {
            val pad = FINGER_ACTION_PAD_DP * d
            var bestIdx = -1
            var bestDist = Float.MAX_VALUE
            for (i in actionRects.indices) {
                val r = actionRects[i]
                if (px >= r[0] - pad && px <= r[2] + pad && py >= r[1] - pad && py <= r[3] + pad) {
                    val dist = hypot(px - (r[0] + r[2]) * 0.5f, py - (r[1] + r[3]) * 0.5f)
                    if (dist < bestDist) {
                        bestDist = dist
                        bestIdx = i
                    }
                }
            }
            if (bestIdx >= 0) return SelectionHitResult(SelectionHitTarget.ActionButton, actionIndex = bestIdx)
        }

        if (allowTransformFrame) {
            val cornerReach = (if (isFinger) FINGER_CORNER_DP else STYLUS_CORNER_DP) * d
            val innerInsetX = minOf(cornerReach, width * 0.3f)
            val innerInsetY = minOf(cornerReach, height * 0.3f)
            val inCenterMoveZone = px in (left + innerInsetX)..(right - innerInsetX) &&
                py in (top + innerInsetY)..(bottom - innerInsetY)

            // 2. Corner resize handles: always keep the central move zone free for small selections,
            // while preserving the full comfort radius around/outside each corner.
            if (!inCenterMoveZone) {
                val cornersX = floatArrayOf(left, right, right, left)
                val cornersY = floatArrayOf(top, top, bottom, bottom)
                var bestCorner = -1
                var bestDist = Float.MAX_VALUE
                for (i in 0 until 4) {
                    val dist = hypot(px - cornersX[i], py - cornersY[i])
                    if (dist < bestDist) {
                        bestDist = dist
                        bestCorner = i
                    }
                }
                val insideBox = px in left..right && py in top..bottom
                val effectiveCornerRadius = if (insideBox) minOf(cornerReach, minOf(width, height) * 0.35f).coerceAtLeast(10f * d) else cornerReach
                if (bestCorner >= 0 && bestDist <= effectiveCornerRadius) {
                    return SelectionHitResult(SelectionHitTarget.CornerResize, cornerIndex = bestCorner)
                }
            }

            // 3. Rotation knob (never steals a touch inside the central move zone of a compact selection)
            val rotateReach = (if (isFinger) FINGER_ROTATE_DP else STYLUS_ROTATE_DP) * d
            if (!inCenterMoveZone && hypot(px - rotateX, py - rotateY) <= rotateReach) {
                return SelectionHitResult(SelectionHitTarget.RotateKnob)
            }

            // 4. Side stretch bars (outside the central move zone)
            val sideReach = (if (isFinger) FINGER_SIDE_DP else STYLUS_SIDE_DP) * d
            val sideMiddleInsetX = minOf(sideReach, width * 0.3f)
            val sideMiddleInsetY = minOf(sideReach, height * 0.3f)
            val inSideCenter = px in (left + sideMiddleInsetX)..(right - sideMiddleInsetX) &&
                py in (top + sideMiddleInsetY)..(bottom - sideMiddleInsetY)
            if (!inSideCenter) {
                val cx = (left + right) * 0.5f
                val cy = (top + bottom) * 0.5f
                when {
                    hypot(px - left, py - cy) <= sideReach ->
                        return SelectionHitResult(SelectionHitTarget.SideStretch, stretchAxis = 1, stretchSide = -1)
                    hypot(px - right, py - cy) <= sideReach ->
                        return SelectionHitResult(SelectionHitTarget.SideStretch, stretchAxis = 1, stretchSide = 1)
                    hypot(px - cx, py - top) <= sideReach ->
                        return SelectionHitResult(SelectionHitTarget.SideStretch, stretchAxis = 2, stretchSide = -1)
                    hypot(px - cx, py - bottom) <= sideReach ->
                        return SelectionHitResult(SelectionHitTarget.SideStretch, stretchAxis = 2, stretchSide = 1)
                }
            }
        }

        // 5. Selection body (move)
        if (allowMoveBody && px in left..right && py in top..bottom) {
            return SelectionHitResult(SelectionHitTarget.MoveBody)
        }
        return SelectionHitResult(SelectionHitTarget.None)
    }

    fun routeSingleFingerDown(
        hasSelection: Boolean,
        selectionTool: Boolean,
        hitTarget: SelectionHitTarget,
        isMoveSelectionMode: Boolean,
    ): FingerLassoRoute {
        if (!hasSelection || !selectionTool) return FingerLassoRoute.NavigateCanvas
        if (hitTarget != SelectionHitTarget.None || isMoveSelectionMode) return FingerLassoRoute.ManipulateSelection
        return FingerLassoRoute.DismissOnTapOrNavigateCanvas
    }
}
