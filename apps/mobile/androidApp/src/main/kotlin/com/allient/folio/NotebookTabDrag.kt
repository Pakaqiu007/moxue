package com.allient.folio

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.compose.ui.zIndex

internal const val TAB_LONG_PRESS_LIFT_MS = 240L
internal const val TAB_LIFT_CARD_SCALE = 1.07f

private fun TabSplitState.dropLayout(density: Density): MultiPaneDropLayout? = with(density) {
    val editor = root?.takeIf { it.isAttached } ?: return null
    val canvas = paper?.takeIf { it.isAttached } ?: return null
    val (width, height) = editor.size
    val top = editor.localPositionOf(canvas, Offset.Zero).y
    if (width <= 0 || height <= top) return null

    val paneIds = desk.paneOrder.toList().ifEmpty { listOf(MAIN_PANE_ID) }
    val paperLeft = desk.lastPaperLeftPx.takeIf { it >= 0f && desk.lastPaperWidthPx > 0f } ?: 0f
    val paperWidth = desk.lastPaperWidthPx.takeIf { it > 0f } ?: width.toFloat()
    val bounds = if (desk.lastPaneBoundsX.size == paneIds.size && desk.lastPaneBoundsX.all { it.second > it.first }) {
        desk.lastPaneBoundsX
    } else {
        val slice = paperWidth / paneIds.size
        List(paneIds.size) { i -> (paperLeft + i * slice) to (paperLeft + (i + 1) * slice) }
    }
    val availDp = desk.availableWidthDp.takeIf { it > 0f } ?: width.toDp().value
    val maxPanes = maxAllowedSplitPanes(availDp)
    MultiPaneDropLayout(
        paperLeft = paperLeft,
        paperTop = top,
        paperWidth = paperWidth,
        paperHeight = (height - top).coerceAtLeast(1f),
        paneIds = paneIds,
        paneBoundsX = bounds,
        canAddPane = paneIds.size < maxPanes,
        maxPanes = maxPanes,
    )
}

/**
 * Observe the tab before its clickable children. Supports BOTH:
 * 1) Quick downward pull (zero sticky dead-zone, never fights horizontal LazyRow scrolling)
 * 2) Short long-press (~240ms) lift with immediate haptic pulse + elevated floating card.
 * Works smoothly with Touch, Stylus, and Mouse.
 */
@Composable
internal fun Modifier.pullNotebookTab(tab: DocumentTab, state: TabSplitState?): Modifier {
    if (state == null) return this
    var item by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val haptic = LocalHapticFeedback.current
    return onGloballyPositioned { item = it }.pointerInput(state, tab.id) {
        val slop = viewConfiguration.touchSlop
        val lift = maxOf(10.dp.toPx(), slop * 1.15f)
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            val allowedType = down.type == PointerType.Touch ||
                down.type == PointerType.Stylus ||
                down.type == PointerType.Mouse
            if (!allowedType || down.isConsumed || state.preview != null) return@awaitEachGesture
            val close = if (state.rtl) down.position.x < 36.dp.toPx() else down.position.x >= size.width - 36.dp.toPx()
            if (close) return@awaitEachGesture
            val from = item?.takeIf { it.isAttached } ?: return@awaitEachGesture
            val root = state.root?.takeIf { it.isAttached } ?: return@awaitEachGesture
            var motion = TabMotion.Pending
            var active = false
            var lastLocalPos = down.position
            val downAtMs = System.currentTimeMillis()
            try {
                while (true) {
                    val event = if (!active && motion == TabMotion.Pending) {
                        val elapsed = System.currentTimeMillis() - downAtMs
                        val remaining = (TAB_LONG_PRESS_LIFT_MS - elapsed).coerceAtLeast(1L)
                        val next = withTimeoutOrNull(remaining) { awaitPointerEvent(PointerEventPass.Initial) }
                        if (next == null) {
                            // Long-press threshold reached while finger/stylus stays on tab: lift immediately!
                            if (!root.isAttached || !from.isAttached) break
                            val dropLayout = state.dropLayout(this@pointerInput) ?: break
                            val at = root.localPositionOf(from, lastLocalPos)
                            motion = TabMotion.Lifted
                            active = true
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            state.preview = TabPreview(tab, at, dropLayout)
                            continue
                        }
                        next
                    } else {
                        awaitPointerEvent(PointerEventPass.Initial)
                    }
                    val change = event.changes.singleOrNull() ?: break
                    if (change.id != down.id || change.isConsumed || !root.isAttached || !from.isAttached) break
                    if (active && state.preview == null) break // system back or a second finger cancelled
                    lastLocalPos = change.position
                    val delta = change.position - down.position
                    val prevMotion = motion
                    motion = classifyTabPullMotion(motion, delta.x, delta.y, slop, lift)
                    if (motion == TabMotion.Scroll || motion == TabMotion.Cancelled) break
                    if (motion == TabMotion.Pending) {
                        if (!change.pressed) break
                        continue
                    }
                    // Consume once pulling downward or lifted so LazyRow/click never fight the drag.
                    change.consume()
                    if (motion == TabMotion.Lifted) {
                        val dropLayout = state.dropLayout(this@pointerInput) ?: break
                        val at = root.localPositionOf(from, change.position)
                        if (!active && prevMotion != TabMotion.Lifted) {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        }
                        if (!change.pressed) {
                            if (active && event.type == PointerEventType.Release) {
                                dropLayout.hit(at.x, at.y)?.let { target ->
                                    state.request = TabRequest.DropTarget(tab.id, target)
                                }
                            }
                            break
                        }
                        state.preview = TabPreview(tab, at, dropLayout)
                        active = true
                    }
                    if (!change.pressed) break
                }
            } finally {
                if (active) state.preview = null
            }
        }
    }
}

@Composable
internal fun TabSplitButtons(state: TabSplitState) {
    if (!state.desk.isMultiPane) return
    @Composable fun action(text: String, label: String, tag: String, request: TabRequest) {
        Box(
            Modifier.widthIn(min = 42.dp).fillMaxHeight().clip(RoundedCornerShape(8.dp))
                .clickable(role = Role.Button) { state.request = request }
                .testTag(tag).semantics { contentDescription = label }.padding(horizontal = 7.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(text, fontSize = 12.sp, maxLines = 1, color = FolioColors.SageText, fontWeight = FontWeight.Medium)
        }
    }
    if (state.desk.canAddPane()) {
        action("+分屏", "新增分屏窗格", "notebook-split-add", TabRequest.AddPane)
    }
    action(
        if (state.desk.paneCount == 2) "交换" else "轮换",
        if (state.desk.paneCount == 2) "交换左右笔记" else "轮换分屏顺序",
        "notebook-split-swap",
        TabRequest.Swap,
    )
    action("退出", "退出分屏，保留主本", "notebook-split-exit", TabRequest.Exit)
}

/**
 * 120Hz smooth drag preview overlay:
 * - Zero re-layout of underlying ink canvases; floating card moves purely via `graphicsLayer`.
 * - Distinct pop-up scale (`1.07x`), bold theme border, high shadow, and clear translucent drop
 *   zone preview with centered high-contrast capsule prompt and haptic ticks on zone switches.
 */
@Composable
internal fun TabSplitPreview(state: TabSplitState) {
    val preview = state.preview ?: return
    val layout = preview.dropLayout
    val target = layout.hit(preview.at.x, preview.at.y)
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current

    // Gentle haptic tick whenever crossing into a different drop zone.
    val targetKey = when (target) {
        is MultiPaneDropTarget.InsertAt -> "insert-${target.insertIndex}"
        is MultiPaneDropTarget.ReplacePane -> "replace-${target.paneId}"
        null -> "none"
    }
    LaunchedEffect(targetKey) {
        if (targetKey != "none") {
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        }
    }

    // Immediate visible pop-in animation when the tab lifts off the bar.
    var appeared by remember(preview.tab.id) { mutableStateOf(false) }
    LaunchedEffect(preview.tab.id) { appeared = true }
    val cardScale by animateFloatAsState(
        targetValue = if (appeared) TAB_LIFT_CARD_SCALE else 0.94f,
        animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMedium),
        label = "tab-lift-scale",
    )
    val zoneHighlightAlpha by animateFloatAsState(
        targetValue = if (target != null) 0.24f else 0.0f,
        animationSpec = tween(durationMillis = 120),
        label = "drop-zone-alpha",
    )

    BackHandler { state.preview = null }
    Box(
        Modifier.fillMaxSize().zIndex(24f).pointerInput(state) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                state.preview = null
                down.consume()
            }
        },
    ) {
        val accent = FolioColors.Sage
        val strongAccent = FolioColors.SageStrong
        val shape = RoundedCornerShape(16.dp)
        with(density) {
            // Subtle backdrop guide showing the paper split canvas is ready to receive the tab.
            Box(
                Modifier
                    .absoluteOffset(layout.paperLeft.toDp(), layout.paperTop.toDp())
                    .size(layout.paperWidth.toDp(), layout.paperHeight.toDp())
                    .background(FolioColors.Scrim.copy(alpha = 0.08f)),
            )

            // Faint outlines of existing panes (or left/right halves in single pane) for clear spatial affordance.
            if (layout.paneIds.size == 1 && layout.canAddPane) {
                val halfW = layout.paperWidth * 0.5f
                for (i in 0..1) {
                    val left = layout.paperLeft + i * halfW
                    val isSelected = target is MultiPaneDropTarget.InsertAt && target.insertIndex == i
                    if (!isSelected) {
                        Box(
                            Modifier
                                .absoluteOffset(left.toDp(), layout.paperTop.toDp())
                                .size(halfW.toDp(), layout.paperHeight.toDp())
                                .padding(8.dp)
                                .background(accent.copy(alpha = 0.05f), shape)
                                .border(1.dp, accent.copy(alpha = 0.32f), shape),
                            contentAlignment = Alignment.Center,
                        ) {
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = FolioColors.Surface.copy(alpha = 0.84f),
                                border = androidx.compose.foundation.BorderStroke(1.dp, accent.copy(alpha = 0.35f)),
                            ) {
                                Text(
                                    text = if (i == 0) "拖到左侧分屏" else "拖到右侧分屏",
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                    color = FolioColors.SageText,
                                    fontSize = 12.sp,
                                )
                            }
                        }
                    }
                }
            }

            // Vivid highlighted drop target preview box + centered bold prompt capsule.
            if (target != null) {
                val r = target.rect
                val dropTag = when (target) {
                    is MultiPaneDropTarget.InsertAt -> when {
                        target.insertIndex == 0 -> "notebook-drop-left"
                        target.insertIndex >= layout.paneIds.size -> "notebook-drop-right"
                        else -> "notebook-drop-insert-${target.insertIndex}"
                    }
                    is MultiPaneDropTarget.ReplacePane -> "notebook-drop-replace-${target.paneIndex}"
                }
                Box(
                    Modifier
                        .absoluteOffset(r.left.toDp(), r.top.toDp())
                        .size(r.width.toDp(), r.height.toDp())
                        .padding(6.dp)
                        .background(accent.copy(alpha = zoneHighlightAlpha), shape)
                        .border(2.5.dp, strongAccent, shape),
                    contentAlignment = Alignment.Center,
                ) {
                    Surface(
                        modifier = Modifier.testTag(dropTag),
                        shape = RoundedCornerShape(999.dp),
                        color = strongAccent,
                        shadowElevation = 6.dp,
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(7.dp),
                        ) {
                            InkSymbol(InkIcon.SplitCurrent, Modifier.size(16.dp), FolioColors.OnAccent)
                            Text(
                                text = target.label,
                                color = FolioColors.OnAccent,
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }

            // High-contrast elevated floating tab card following finger/stylus at 120Hz via graphicsLayer.
            val totalW = (layout.paperLeft + layout.paperWidth).coerceAtLeast(240f)
            val totalH = (layout.paperTop + layout.paperHeight).coerceAtLeast(200f)
            val cardWidthDp = minOf(232.dp, totalW.toDp() - 16.dp).coerceAtLeast(140.dp)
            val cardHeightDp = 56.dp
            val cardWPx = cardWidthDp.toPx()
            val cardHPx = cardHeightDp.toPx()
            val tx = (preview.at.x - cardWPx * 0.5f).coerceIn(8f, (totalW - cardWPx - 8f).coerceAtLeast(8f))
            val ty = (preview.at.y - cardHPx - 16.dp.toPx()).coerceIn(6f, (totalH - cardHPx - 8f).coerceAtLeast(6f))

            Row(
                Modifier
                    .graphicsLayer {
                        translationX = tx
                        translationY = ty
                        scaleX = cardScale
                        scaleY = cardScale
                    }
                    .width(cardWidthDp)
                    .height(cardHeightDp)
                    .shadow(16.dp, shape)
                    .background(FolioColors.Surface, shape)
                    .border(2.dp, strongAccent, shape)
                    .testTag("notebook-tab-preview")
                    .semantics { contentDescription = "正在拖动笔记标签：${preview.tab.title}" }
                    .padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    Modifier
                        .size(32.dp)
                        .clip(RoundedCornerShape(9.dp))
                        .background(FolioColors.AccentSoft),
                    contentAlignment = Alignment.Center,
                ) {
                    InkSymbol(InkIcon.SplitCurrent, Modifier.size(18.dp), strongAccent)
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        text = preview.tab.title,
                        color = ChromeInk,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = target?.label ?: "拖到下方画布分屏 · 上移取消",
                        color = if (target != null) FolioColors.SageText else FolioColors.Muted,
                        fontSize = 11.sp,
                        fontWeight = if (target != null) FontWeight.Medium else FontWeight.Normal,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}
