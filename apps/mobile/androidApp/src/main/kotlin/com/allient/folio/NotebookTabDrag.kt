package com.allient.folio

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.compose.ui.zIndex
import kotlin.math.roundToInt

private fun TabSplitState.targets(density: Density): TabTargets? = with(density) {
    val editor = root?.takeIf { it.isAttached } ?: return null
    val canvas = paper?.takeIf { it.isAttached } ?: return null
    val (width, height) = editor.size
    val top = editor.localPositionOf(canvas, Offset.Zero).y
    if (width <= 0 || height <= top) return null
    val side = panel.splitWidth(width.toDp()).toPx()
    val seam = when {
        !desk.docked -> width / 2f
        otherSide == TabSide.Left -> side - 10.dp.toPx()
        else -> width - side + 10.dp.toPx()
    }
    TabTargets(width, height, top, seam, 12.dp.toPx())
}

/** Observe the tab before its clickable children. A horizontal gesture always remains with LazyRow. */
@Composable
internal fun Modifier.pullNotebookTab(tab: DocumentTab, state: TabSplitState?): Modifier {
    if (state == null) return this
    var item by remember { mutableStateOf<LayoutCoordinates?>(null) }
    return onGloballyPositioned { item = it }.pointerInput(state, tab.id) {
        val slop = viewConfiguration.touchSlop
        val lift = maxOf(18.dp.toPx(), slop * 2)
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            if (down.type != PointerType.Touch || down.isConsumed || state.preview != null) return@awaitEachGesture
            val other = state.desk.id
            val otherSide = state.otherSide
            val close = if (state.rtl) down.position.x < 36.dp.toPx() else down.position.x >= size.width - 36.dp.toPx()
            val from = item?.takeIf { it.isAttached } ?: return@awaitEachGesture
            val root = state.root?.takeIf { it.isAttached } ?: return@awaitEachGesture
            var motion = TabMotion.Pending
            var active = false
            try {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.singleOrNull() ?: break
                    if (change.id != down.id || change.isConsumed || !root.isAttached || !from.isAttached) break
                    if (active && state.preview == null) break // system back or an additional contact
                    val delta = change.position - down.position
                    motion = motion.move(delta.x, delta.y, slop, lift)
                    if (motion == TabMotion.Scroll) break
                    if (motion == TabMotion.Pending) {
                        if (!change.pressed) break
                        continue
                    }
                    // Cancel both the tab click and the close button, even on a short pull that returns.
                    change.consume()
                    if (motion == TabMotion.Lifted && !close) {
                        val targets = state.targets(this@pointerInput) ?: break
                        val at = root.localPositionOf(from, change.position)
                        if (!change.pressed) {
                            if (active && event.type == PointerEventType.Release) {
                                targets.hit(at.x, at.y)?.let { state.request = TabRequest.Drop(tab.id, it, other, otherSide) }
                            }
                            break
                        }
                        state.preview = TabPreview(tab, at, targets)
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
    if (state.desk.id == null) return
    @Composable fun action(text: String, label: String, tag: String, request: TabRequest) {
        Box(Modifier.widthIn(min = 48.dp).fillMaxHeight().clip(RoundedCornerShape(8.dp))
            .clickable(role = Role.Button) { state.request = request }
            .testTag(tag).semantics { contentDescription = label }.padding(horizontal = 8.dp),
            contentAlignment = Alignment.Center) {
            Text(text, fontSize = 13.sp, maxLines = 1, color = FolioColors.SageText)
        }
    }
    action("交换", "交换左右笔记", "notebook-split-swap", TabRequest.Swap)
    action("退出", "退出双开，保留主本", "notebook-split-exit", TabRequest.Exit)
}

/** Only this small overlay reads the moving pointer. No page capture, I/O or re-layout of either ink view. */
@Composable
internal fun TabSplitPreview(state: TabSplitState) {
    val preview = state.preview ?: return
    val bounds = preview.targets
    val side = bounds.hit(preview.at.x, preview.at.y)
    val density = LocalDensity.current
    BackHandler { state.preview = null }
    Box(Modifier.fillMaxSize().zIndex(20f).pointerInput(state) {
        // The original pointer is still captured by the tab. A new contact cancels the drag.
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            state.preview = null
            down.consume()
        }
    }) {
        val accent = FolioColors.Sage
        val shape = RoundedCornerShape(14.dp)
        with(density) {
            for (target in TabSide.entries) {
                val selected = target == side
                val sourceSide = when (preview.tab.id) {
                    state.main -> state.otherSide.opposite
                    state.desk.id -> state.otherSide
                    else -> null
                }
                val action = when {
                    !selected -> target.label
                    !state.desk.docked -> "松开放在${target.label}"
                    sourceSide == null -> "松开替换${target.label}"
                    target == sourceSide -> "已在${target.label}"
                    else -> "松开交换"
                }
                val left = if (target == TabSide.Left) 0f else bounds.seam
                val right = if (target == TabSide.Left) bounds.seam else bounds.width.toFloat()
                val tag = if (target == TabSide.Left) "left" else "right"
                Box(Modifier.absoluteOffset(left.toDp(), bounds.top.toDp())
                    .size((right - left).toDp(), (bounds.height - bounds.top).toDp()).padding(6.dp)
                    .background(accent.copy(alpha = if (selected) .16f else .035f), shape)
                    .border(if (selected) 2.dp else 1.dp, accent.copy(alpha = if (selected) 1f else .42f), shape),
                    contentAlignment = Alignment.TopCenter) {
                    key(target, selected) {
                        Text(action,
                            Modifier.padding(top = 12.dp).then(if (selected) Modifier.testTag("notebook-drop-$tag") else Modifier)
                                .background(if (selected) FolioColors.SageStrong else FolioColors.Surface, RoundedCornerShape(18.dp))
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                            color = if (selected) FolioColors.OnAccent else FolioColors.SageText, maxLines = 1, fontSize = 13.sp)
                    }
                }
            }
            val width = minOf(214.dp, bounds.width.toDp() - 12.dp).coerceAtLeast(0.dp)
            val x = (preview.at.x - width.toPx() / 2).coerceIn(0f, bounds.width - width.toPx())
            val y = (preview.at.y - 78.dp.toPx()).coerceIn(0f, maxOf(0f, bounds.height - 56.dp.toPx()))
            Row(Modifier.absoluteOffset { IntOffset(x.roundToInt(), y.roundToInt()) }.width(width).height(54.dp)
                .shadow(8.dp, shape).background(FolioColors.Surface, shape).border(1.dp, ChromeLine, shape)
                .testTag("notebook-tab-preview").semantics { contentDescription = "拖动笔记标签" }.padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                InkSymbol(InkIcon.SplitCurrent, Modifier.size(20.dp), FolioColors.SageText)
                Column(Modifier.weight(1f)) {
                    Text(preview.tab.title, color = ChromeInk, fontSize = 13.sp, fontWeight = FontWeight.Medium,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(if (side == null) "移到纸面分屏，松开取消" else "上移到工具栏取消",
                        color = FolioColors.Muted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}
