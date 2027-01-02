package com.allient.folio.home

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.allient.folio.FolioColors
import kotlin.math.roundToInt

/** Logical drop destination for a dragged notebook or infinite-canvas card on the home screen. */
sealed interface HomeDropTarget {
    /** Stable key used to register and unregister window-coordinate bounds. */
    val registrationKey: String

    /** True when this target lives in the left navigation sidebar. */
    val inSidebar: Boolean

    data class Folder(
        val folderId: String,
        val folderName: String,
        override val inSidebar: Boolean = true,
    ) : HomeDropTarget {
        override val registrationKey: String
            get() = if (inSidebar) "sidebar:folder:$folderId" else "grid:folder:$folderId"
    }

    /** Library root ("笔记" row in sidebar) or parent folder tile inside a subfolder grid. */
    data class RootLibrary(
        val targetFolderId: String? = null,
        val label: String = "笔记",
        override val inSidebar: Boolean = true,
    ) : HomeDropTarget {
        override val registrationKey: String
            get() = if (inSidebar) "sidebar:root" else "grid:parent"
    }

    data object Favorites : HomeDropTarget {
        override val registrationKey: String = "sidebar:favorites"
        override val inSidebar: Boolean = true
    }

    data object Trash : HomeDropTarget {
        override val registrationKey: String = "sidebar:trash"
        override val inSidebar: Boolean = true
    }
}

/** Immutable snapshot of the notebook/canvas card currently being dragged. */
@Immutable
data class HomeDragItem(
    val noteId: String,
    val title: String,
    val currentFolderId: String?,
    val favorite: Boolean,
    val infinite: Boolean,
)

/** Window-space hit rectangle registered for a [HomeDropTarget]. */
@Immutable
data class RegisteredDropTarget(
    val target: HomeDropTarget,
    val bounds: Rect,
)

/** Result resolved when the user releases a dragged card. */
sealed interface HomeDropOutcome {
    /** Released over empty area or while the sidebar is hidden; cancel cleanly without mutating data. */
    data object Cancelled : HomeDropOutcome

    /** Move the note into [folderId] (null means unfiled library root). */
    data class MoveToFolder(
        val noteId: String,
        val noteTitle: String,
        val folderId: String?,
        val destinationName: String,
        val toRoot: Boolean = false,
    ) : HomeDropOutcome

    /** Note already resides in [folderId] (or already at root); skip mutating gracefully. */
    data class AlreadyInFolder(
        val noteId: String,
        val noteTitle: String,
        val folderId: String?,
        val destinationName: String,
    ) : HomeDropOutcome

    /** Star/favorite the note (only emitted when it is not yet favorited). */
    data class AddToFavorites(
        val noteId: String,
        val noteTitle: String,
    ) : HomeDropOutcome

    /** Note is already favorited; skip toggling so dropping never accidentally unfavorites it. */
    data class AlreadyFavorited(
        val noteId: String,
        val noteTitle: String,
    ) : HomeDropOutcome

    /** Move the note to Trash; the host should surface an Undo action calling restore. */
    data class MoveToTrash(
        val noteId: String,
        val noteTitle: String,
    ) : HomeDropOutcome
}

/**
 * Pure window-coordinate hit test against registered drop targets.
 *
 * - Rejects non-finite coordinates and empty/invalid rectangles.
 * - Filters out sidebar targets when [sidebarVisible] is false.
 * - Breaks ties deterministically (sidebar first, then smallest area, then key).
 */
internal fun hitTestHomeDropTarget(
    pointerInWindow: Offset,
    targets: Collection<RegisteredDropTarget>,
    sidebarVisible: Boolean = true,
): HomeDropTarget? {
    if (!pointerInWindow.x.isFinite() || !pointerInWindow.y.isFinite()) return null
    val hits = targets.filter { entry ->
        if (entry.target.inSidebar && !sidebarVisible) return@filter false
        val rect = entry.bounds
        rect.width > 0f && rect.height > 0f &&
            rect.left.isFinite() && rect.top.isFinite() &&
            rect.right.isFinite() && rect.bottom.isFinite() &&
            pointerInWindow.x >= rect.left && pointerInWindow.x < rect.right &&
            pointerInWindow.y >= rect.top && pointerInWindow.y < rect.bottom
    }
    if (hits.isEmpty()) return null
    return hits.minWith(
        compareBy<RegisteredDropTarget>(
            { if (it.target.inSidebar) 0 else 1 },
            { it.bounds.width * it.bounds.height },
            { it.target.registrationKey },
        ),
    ).target
}

/** Whether [target] is a meaningful drop destination for [item] (controls subtle receivable border). */
internal fun isDropTargetReceivable(item: HomeDragItem, target: HomeDropTarget): Boolean = when (target) {
    is HomeDropTarget.Folder -> item.currentFolderId != target.folderId
    is HomeDropTarget.RootLibrary -> item.currentFolderId != target.targetFolderId
    HomeDropTarget.Favorites -> !item.favorite
    HomeDropTarget.Trash -> true
}

/** Pure action mapping when [item] is released over [target]. */
internal fun resolveHomeDropOutcome(
    item: HomeDragItem,
    target: HomeDropTarget?,
): HomeDropOutcome = when (target) {
    null -> HomeDropOutcome.Cancelled
    is HomeDropTarget.Folder -> {
        if (item.currentFolderId == target.folderId) {
            HomeDropOutcome.AlreadyInFolder(item.noteId, item.title, target.folderId, target.folderName)
        } else {
            HomeDropOutcome.MoveToFolder(
                noteId = item.noteId,
                noteTitle = item.title,
                folderId = target.folderId,
                destinationName = target.folderName,
                toRoot = false,
            )
        }
    }
    is HomeDropTarget.RootLibrary -> {
        if (item.currentFolderId == target.targetFolderId) {
            HomeDropOutcome.AlreadyInFolder(item.noteId, item.title, target.targetFolderId, target.label)
        } else {
            HomeDropOutcome.MoveToFolder(
                noteId = item.noteId,
                noteTitle = item.title,
                folderId = target.targetFolderId,
                destinationName = target.label,
                toRoot = target.targetFolderId == null,
            )
        }
    }
    HomeDropTarget.Favorites -> {
        if (item.favorite) {
            HomeDropOutcome.AlreadyFavorited(item.noteId, item.title)
        } else {
            HomeDropOutcome.AddToFavorites(item.noteId, item.title)
        }
    }
    HomeDropTarget.Trash -> HomeDropOutcome.MoveToTrash(item.noteId, item.title)
}

/** Live hover prompt shown on both the hovered sidebar row and floating preview card. */
internal fun hoverHintFor(item: HomeDragItem, target: HomeDropTarget): String = when (target) {
    is HomeDropTarget.Folder ->
        if (item.currentFolderId == target.folderId) "已在「${target.folderName}」中"
        else "松手移入「${target.folderName}」"
    is HomeDropTarget.RootLibrary ->
        if (item.currentFolderId == target.targetFolderId) "已在根目录"
        else if (target.targetFolderId == null) "松手移出文件夹"
        else "松手移入「${target.label}」"
    HomeDropTarget.Favorites ->
        if (item.favorite) "已在收藏中" else "松手加入收藏"
    HomeDropTarget.Trash -> "松手移入回收站"
}

/** User feedback copy shown in the snackbar after releasing a dragged card (null = silent). */
internal fun feedbackMessageFor(outcome: HomeDropOutcome): String? = when (outcome) {
    HomeDropOutcome.Cancelled -> null
    is HomeDropOutcome.MoveToFolder ->
        if (outcome.toRoot) "已将「${outcome.noteTitle}」移回根目录"
        else "已移入「${outcome.destinationName}」"
    is HomeDropOutcome.AlreadyInFolder ->
        if (outcome.folderId == null) null
        else "「${outcome.noteTitle}」已在「${outcome.destinationName}」中"
    is HomeDropOutcome.AddToFavorites -> "已将「${outcome.noteTitle}」加入收藏"
    is HomeDropOutcome.AlreadyFavorited -> "「${outcome.noteTitle}」已在收藏中"
    is HomeDropOutcome.MoveToTrash -> "已将「${outcome.noteTitle}」移入回收站"
}

/** Clamps the floating preview card offset inside the root container so it never clips off-screen. */
internal fun clampFloatingCardOffset(
    pointerInRoot: Offset,
    cardWidthPx: Int,
    cardHeightPx: Int,
    rootSize: IntSize,
    liftPx: Int,
    marginPx: Int,
): IntOffset {
    val maxX = (rootSize.width - cardWidthPx - marginPx).coerceAtLeast(marginPx)
    val maxY = (rootSize.height - cardHeightPx - marginPx).coerceAtLeast(marginPx)
    val x = (pointerInRoot.x - cardWidthPx / 2f).roundToInt().coerceIn(marginPx, maxX)
    val y = (pointerInRoot.y - cardHeightPx - liftPx).roundToInt().coerceIn(marginPx, maxY)
    return IntOffset(x, y)
}

/** Compose state holder coordinating card pickup, window-space hit testing, and drop resolution. */
@Stable
internal class HomeCardDragState {
    var activeItem by mutableStateOf<HomeDragItem?>(null)
        private set

    var pointerInWindow by mutableStateOf(Offset.Zero)
        private set

    var sidebarVisible by mutableStateOf(false)

    var hoveredTarget by mutableStateOf<HomeDropTarget?>(null)
        private set

    private val registeredTargets = mutableStateMapOf<String, RegisteredDropTarget>()

    val isDragging: Boolean get() = activeItem != null

    fun registerTarget(target: HomeDropTarget, boundsInWindow: Rect) {
        if (boundsInWindow.width > 0f && boundsInWindow.height > 0f) {
            registeredTargets[target.registrationKey] = RegisteredDropTarget(target, boundsInWindow)
        } else {
            registeredTargets.remove(target.registrationKey)
        }
        if (isDragging) refreshHover()
    }

    fun unregisterTarget(registrationKey: String) {
        if (registeredTargets.remove(registrationKey) != null && isDragging) {
            refreshHover()
        }
    }

    fun clearSidebarTargets() {
        val keys = registeredTargets.keys.filter { registeredTargets[it]?.target?.inSidebar == true }
        if (keys.isNotEmpty()) {
            keys.forEach { registeredTargets.remove(it) }
            if (isDragging) refreshHover()
        }
    }

    fun start(item: HomeDragItem, startInWindow: Offset) {
        activeItem = item
        pointerInWindow = startInWindow
        refreshHover()
    }

    fun moveTo(positionInWindow: Offset): HomeDropTarget? {
        if (!isDragging) return null
        pointerInWindow = positionInWindow
        refreshHover()
        return hoveredTarget
    }

    fun moveBy(delta: Offset): HomeDropTarget? {
        if (!isDragging) return null
        pointerInWindow += delta
        refreshHover()
        return hoveredTarget
    }

    fun finish(): HomeDropOutcome {
        val item = activeItem ?: return HomeDropOutcome.Cancelled
        val target = hitTestHomeDropTarget(pointerInWindow, registeredTargets.values, sidebarVisible)
        activeItem = null
        hoveredTarget = null
        pointerInWindow = Offset.Zero
        return resolveHomeDropOutcome(item, target)
    }

    fun cancel() {
        activeItem = null
        hoveredTarget = null
        pointerInWindow = Offset.Zero
    }

    fun isTargetHovered(target: HomeDropTarget): Boolean =
        isDragging && hoveredTarget?.registrationKey == target.registrationKey

    fun isTargetReceivable(target: HomeDropTarget): Boolean {
        val item = activeItem ?: return false
        return isDropTargetReceivable(item, target)
    }

    private fun refreshHover() {
        hoveredTarget = if (isDragging) {
            hitTestHomeDropTarget(pointerInWindow, registeredTargets.values, sidebarVisible)
        } else {
            null
        }
    }
}

@Composable
internal fun rememberHomeCardDragState(): HomeCardDragState = remember { HomeCardDragState() }

/**
 * Floating thumbnail preview card following the fingertip/stylus during a home-screen drag.
 * Displays the card preview, note title, and live destination pill (folder / favorites / trash).
 */
@Composable
internal fun HomeFloatingDragOverlay(
    dragState: HomeCardDragState,
    rootOrigin: Offset,
    rootSize: IntSize,
    notePreview: @Composable (String, Modifier) -> Unit,
) {
    val item = dragState.activeItem ?: return
    val style = LocalHomeStyle.current
    val density = LocalDensity.current
    val hovered = dragState.hoveredTarget

    var lifted by remember(item.noteId) { mutableStateOf(false) }
    LaunchedEffect(item.noteId) { lifted = true }
    val scale by animateFloatAsState(
        targetValue = if (lifted) 1.04f else 0.94f,
        animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMedium),
    )

    val borderColor by animateColorAsState(
        targetValue = when (hovered) {
            HomeDropTarget.Trash -> FolioColors.Danger
            HomeDropTarget.Favorites -> FolioColors.Favourite
            else -> style.accent
        },
    )
    val pillBackground by animateColorAsState(
        targetValue = when (hovered) {
            HomeDropTarget.Trash -> FolioColors.DangerContainer
            HomeDropTarget.Favorites -> FolioColors.FavouriteSoft
            is HomeDropTarget.Folder, is HomeDropTarget.RootLibrary -> style.soft
            null -> FolioColors.SurfaceRaised
        },
    )
    val pillForeground by animateColorAsState(
        targetValue = when (hovered) {
            HomeDropTarget.Trash -> FolioColors.OnDangerContainer
            HomeDropTarget.Favorites -> HomeInk
            is HomeDropTarget.Folder, is HomeDropTarget.RootLibrary -> style.accent
            null -> HomeMuted
        },
    )

    val cardWidthDp = 196.dp
    val approxHeightPx = with(density) { 104.dp.roundToPx() }
    val cardWidthPx = with(density) { cardWidthDp.roundToPx() }
    val liftPx = with(density) { 18.dp.roundToPx() }
    val marginPx = with(density) { 8.dp.roundToPx() }
    val offset = clampFloatingCardOffset(
        pointerInRoot = dragState.pointerInWindow - rootOrigin,
        cardWidthPx = cardWidthPx,
        cardHeightPx = approxHeightPx,
        rootSize = rootSize,
        liftPx = liftPx,
        marginPx = marginPx,
    )

    Surface(
        modifier = Modifier
            .zIndex(50f)
            .offset { offset }
            .width(cardWidthDp)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .testTag("home-drag-preview"),
        shape = RoundedCornerShape(style.card),
        color = FolioColors.Surface,
        shadowElevation = 16.dp,
        border = BorderStroke(2.dp, borderColor),
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .width(38.dp)
                        .aspectRatio(.75f)
                        .clip(RoundedCornerShape(style.item / 2))
                        .border(1.dp, HomeLine, RoundedCornerShape(style.item / 2))
                        .background(FolioColors.Tile),
                    contentAlignment = Alignment.Center,
                ) {
                    notePreview(item.noteId, Modifier.fillMaxSize().padding(2.dp))
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        text = item.title,
                        fontSize = 13.sp,
                        lineHeight = 17.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = HomeInk,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = if (item.infinite) "画布" else "笔记",
                        modifier = Modifier.padding(top = 2.dp),
                        fontSize = 11.sp,
                        lineHeight = 14.sp,
                        color = HomeMuted,
                        maxLines = 1,
                    )
                }
            }

            val hintText = if (hovered != null) {
                hoverHintFor(item, hovered)
            } else if (dragState.sidebarVisible) {
                "拖至左侧栏文件夹 / 收藏 / 回收站"
            } else {
                "拖至文件夹卡片或松手取消"
            }
            val hintSymbol = when (hovered) {
                HomeDropTarget.Trash -> Symbol.Trash
                HomeDropTarget.Favorites -> Symbol.Star
                is HomeDropTarget.Folder -> Symbol.Folder
                is HomeDropTarget.RootLibrary -> Symbol.Notes
                null -> null
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(style.item / 2))
                    .background(pillBackground)
                    .padding(horizontal = 8.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (hintSymbol != null) {
                    HomeSymbol(
                        symbol = hintSymbol,
                        modifier = Modifier.size(14.dp),
                        folderFill = hovered == HomeDropTarget.Favorites,
                        tint = pillForeground,
                    )
                }
                Text(
                    text = hintText,
                    fontSize = 11.sp,
                    lineHeight = 14.sp,
                    fontWeight = if (hovered != null) FontWeight.SemiBold else FontWeight.Normal,
                    color = pillForeground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
