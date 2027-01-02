package com.allient.folio

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal data class FlatOutlineRow(
    val node: DocOutlineNode,
    val depth: Int,
    val resolvedPageIndex: Int?,
    val resolvedPageId: String?,
)

internal fun flattenOutlineTree(
    nodes: List<DocOutlineNode>,
    expanded: Set<String>,
    pages: List<NotebookPage>,
    depth: Int = 0,
): List<FlatOutlineRow> {
    val pageIndexById = pages.mapIndexed { idx, p -> p.id to idx }.toMap()
    fun walk(list: List<DocOutlineNode>, level: Int): List<FlatOutlineRow> = list.flatMap { node ->
        val resolvedIdx = node.pageId?.let(pageIndexById::get)
            ?: node.pageIndex?.takeIf { it in pages.indices }
        val resolvedId = resolvedIdx?.let { pages[it].id } ?: node.pageId
        val row = FlatOutlineRow(node, level, resolvedIdx, resolvedId)
        if (node.children.isNotEmpty() && node.id in expanded) {
            listOf(row) + walk(node.children, level + 1)
        } else {
            listOf(row)
        }
    }
    return walk(nodes, depth)
}

internal fun initialExpandedOutlineIds(nodes: List<DocOutlineNode>): Set<String> =
    nodes.filter { it.children.isNotEmpty() }.map { it.id }.toSet()

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun DocumentOverviewSidebar(
    notebook: Notebook,
    currentPageId: String,
    currentPageIndex: Int,
    paneBadge: String?,
    onJumpToPage: (pageId: String, pageIndex: Int) -> Unit,
    onOpenPageGrid: (() -> Unit)?,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val revision = NotebookOutlineStore.revision
    val meta = remember(notebook.id, revision) { NotebookOutlineStore.read(context, notebook.id) }
    val bookmarkSet = remember(meta.bookmarks) { meta.bookmarks.toSet() }
    var activeTab by remember { mutableIntStateOf(0) }
    var expandedIds by remember(notebook.id, meta.pdfOutlines) {
        mutableStateOf(initialExpandedOutlineIds(meta.pdfOutlines))
    }
    var showAddOutlineDialog by remember { mutableStateOf(false) }
    var outlineTitleDraft by remember { mutableStateOf("") }
    var pendingDeleteCustom by remember { mutableStateOf<CustomOutlineItem?>(null) }

    if (showAddOutlineDialog) {
        AlertDialog(
            onDismissRequest = { showAddOutlineDialog = false },
            title = { Text("添加到目录（第 ${currentPageIndex + 1} 页）", fontSize = 16.sp, fontWeight = FontWeight.SemiBold) },
            text = {
                OutlinedTextField(
                    value = outlineTitleDraft,
                    onValueChange = { outlineTitleDraft = it },
                    modifier = Modifier.fillMaxWidth().testTag("doc-add-outline-input"),
                    placeholder = { Text("例如：第一章 线性方程组") },
                    singleLine = true,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val title = outlineTitleDraft.trim()
                        if (title.isNotEmpty()) {
                            NotebookOutlineStore.addCustomOutline(context, notebook.id, title, currentPageId, currentPageIndex)
                            showAddOutlineDialog = false
                            outlineTitleDraft = ""
                        }
                    },
                    enabled = outlineTitleDraft.isNotBlank(),
                    modifier = Modifier.testTag("doc-add-outline-confirm"),
                ) { Text("保存", color = FolioColors.SageText) }
            },
            dismissButton = {
                TextButton(onClick = { showAddOutlineDialog = false }) { Text("取消") }
            },
        )
    }

    pendingDeleteCustom?.let { item ->
        AlertDialog(
            onDismissRequest = { pendingDeleteCustom = null },
            title = { Text("删除自定义目录", fontSize = 16.sp, fontWeight = FontWeight.SemiBold) },
            text = { Text("确定删除「${item.title}」吗？不会影响笔记页面本身。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        NotebookOutlineStore.removeCustomOutline(context, notebook.id, item.id)
                        pendingDeleteCustom = null
                    },
                    modifier = Modifier.testTag("doc-delete-outline-confirm"),
                ) { Text("删除", color = FolioColors.Danger) }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteCustom = null }) { Text("取消") }
            },
        )
    }

    Column(
        modifier
            .fillMaxHeight()
            .background(FolioColors.Surface)
            .testTag("doc-overview-sidebar"),
    ) {
        // Header row: title + optional pane badge + close button
        Row(
            Modifier
                .fillMaxWidth()
                .height(44.dp)
                .padding(start = 14.dp, end = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "文档概览",
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = ChromeInk,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (paneBadge != null) {
                Spacer(Modifier.width(6.dp))
                Text(
                    paneBadge,
                    Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(FolioColors.AccentSoft)
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Medium,
                    color = FolioColors.SageText,
                    maxLines = 1,
                )
            }
            Spacer(Modifier.weight(1f))
            InkToolButton(
                InkIcon.Close,
                "收起目录",
                onClose,
                modifier = Modifier.testTag("doc-sidebar-close"),
                buttonSize = 34.dp,
                iconSize = 18.dp,
                tag = "Close sidebar",
            )
        }

        // Minimalist 3-tab segmented icon bar (Thumbnails / Outline / Bookmarks)
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val tabs = listOf(
                Triple(0, InkIcon.PageGrid, "缩略图" to "doc-tab-thumbnails"),
                Triple(1, InkIcon.ReaderTabList, "目录" to "doc-tab-outline"),
                Triple(2, InkIcon.ReaderBookmark, "书签" to "doc-tab-bookmarks"),
            )
            for ((idx, icon, metaTag) in tabs) {
                val (label, tag) = metaTag
                val isSelected = activeTab == idx
                Box(
                    Modifier
                        .weight(1f)
                        .height(34.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (isSelected) FolioColors.AccentSoft else Color.Transparent)
                        .clickable(role = Role.Tab) { activeTab = idx }
                        .testTag(tag)
                        .semantics { contentDescription = label; selected = isSelected },
                    contentAlignment = Alignment.Center,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        InkSymbol(
                            icon,
                            Modifier.size(16.dp),
                            color = if (isSelected) FolioColors.SageStrong else ChromeMuted,
                        )
                        Text(
                            label,
                            fontSize = 11.sp,
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (isSelected) FolioColors.SageText else ChromeMuted,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
        HorizontalDivider(color = ChromeLine)

        when (activeTab) {
            0 -> {
                // Tab 0: Lazy vertical thumbnails with active highlight & quick bookmark toggle
                val listState = rememberLazyListState()
                LaunchedEffect(notebook.id) {
                    if (currentPageIndex in notebook.pages.indices) {
                        listState.scrollToItem(currentPageIndex)
                    }
                }
                LazyColumn(
                    state = listState,
                    modifier = Modifier.weight(1f).fillMaxWidth().testTag("doc-thumbnails-list"),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    itemsIndexed(notebook.pages, key = { _, p -> p.id }) { index, sheet ->
                        val isCurrent = sheet.id == currentPageId
                        val isBookmarked = sheet.id in bookmarkSet
                        val pageRatio = 1f / pageHeightRatio(notebook.widePageAspect ?: 0f)
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("doc-thumb-${index + 1}")
                                .clickable(role = Role.Button) { onJumpToPage(sheet.id, index) },
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Box(
                                modifier = Modifier
                                    .widthIn(max = 168.dp)
                                    .fillMaxWidth()
                                    .aspectRatio(pageRatio.coerceIn(0.55f, 1.85f))
                                    .clip(RoundedCornerShape(8.dp))
                                    .border(
                                        width = if (isCurrent) 2.dp else 1.dp,
                                        color = if (isCurrent) FolioColors.SageStrong else ChromeLine,
                                        shape = RoundedCornerShape(8.dp),
                                    ),
                            ) {
                                NotebookPageThumbnail(
                                    page = sheet,
                                    modifier = Modifier.fillMaxSize(),
                                    bordered = false,
                                    pageAspect = notebook.widePageAspect,
                                )
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .padding(5.dp)
                                        .size(26.dp)
                                        .clip(CircleShape)
                                        .background(
                                            if (isBookmarked) FolioColors.SageStrong.copy(alpha = 0.92f)
                                            else FolioColors.Surface.copy(alpha = 0.82f),
                                        )
                                        .border(
                                            width = 0.8.dp,
                                            color = if (isBookmarked) FolioColors.SageStrong else ChromeLine,
                                            shape = CircleShape,
                                        )
                                        .clickable(role = Role.Button) {
                                            NotebookOutlineStore.toggleBookmark(context, notebook.id, sheet.id)
                                        }
                                        .testTag("doc-thumb-bookmark-${index + 1}")
                                        .semantics { contentDescription = if (isBookmarked) "取消第${index + 1}页书签" else "收藏第${index + 1}页书签" },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    InkSymbol(
                                        if (isBookmarked) InkIcon.BookmarkFilled else InkIcon.ReaderBookmark,
                                        Modifier.size(14.dp),
                                        color = if (isBookmarked) FolioColors.OnAccent else ChromeMuted,
                                    )
                                }
                            }
                            Spacer(Modifier.height(5.dp))
                            Text(
                                "${index + 1}",
                                fontSize = 12.sp,
                                fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (isCurrent) FolioColors.SageText else ChromeMuted,
                            )
                        }
                    }
                }
                if (onOpenPageGrid != null) {
                    HorizontalDivider(color = ChromeLine)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(44.dp)
                            .clickable(role = Role.Button, onClick = onOpenPageGrid)
                            .testTag("doc-open-grid"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        InkSymbol(InkIcon.PageGrid, Modifier.size(16.dp), color = FolioColors.SageText)
                        Spacer(Modifier.width(6.dp))
                        Text("网格管理", fontSize = 13.sp, color = FolioColors.SageText, fontWeight = FontWeight.Medium)
                    }
                }
            }

            1 -> {
                // Tab 1: PDF Native Multi-level Outline + Custom Outline Entries + Legacy Page Outlines
                val flatPdfRows = remember(meta.pdfOutlines, expandedIds, notebook.pages) {
                    flattenOutlineTree(meta.pdfOutlines, expandedIds, notebook.pages)
                }
                val pageIndexById = remember(notebook.pages) {
                    notebook.pages.mapIndexed { i, p -> p.id to i }.toMap()
                }
                val legacyPageOutlines = remember(notebook.pages) {
                    notebook.pages.mapIndexedNotNull { idx, p ->
                        p.outline.trim().takeIf { it.isNotEmpty() }?.let { Triple(p.id, idx, it) }
                    }
                }
                val hasAnyOutline = flatPdfRows.isNotEmpty() || meta.customOutlines.isNotEmpty() || legacyPageOutlines.isNotEmpty()

                Box(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp)) {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .clickable(role = Role.Button) {
                                outlineTitleDraft = ""
                                showAddOutlineDialog = true
                            }
                            .testTag("doc-add-outline"),
                        shape = RoundedCornerShape(10.dp),
                        color = FolioColors.AccentSoft,
                        border = BorderStroke(1.dp, FolioColors.Sage.copy(alpha = 0.28f)),
                    ) {
                        Row(
                            Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center,
                        ) {
                            InkSymbol(InkIcon.PlusSmall, Modifier.size(15.dp), color = FolioColors.SageText)
                            Spacer(Modifier.width(4.dp))
                            Text(
                                "将第 ${currentPageIndex + 1} 页加入目录",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                color = FolioColors.SageText,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }

                if (!hasAnyOutline) {
                    Box(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 18.dp), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("— 暂无目录 —", fontSize = 13.sp, color = ChromeMuted, modifier = Modifier.testTag("doc-outline-empty"))
                            Text(
                                "点击上方按钮可为当前页自建章节导航",
                                fontSize = 11.sp,
                                color = ChromeMuted.copy(alpha = 0.8f),
                            )
                        }
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.weight(1f).fillMaxWidth().testTag("doc-outline-list"),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        if (flatPdfRows.isNotEmpty()) {
                            itemsIndexed(flatPdfRows, key = { _, row -> "pdf-${row.node.id}" }) { _, row ->
                                val hasKids = row.node.children.isNotEmpty()
                                val isExpanded = row.node.id in expandedIds
                                val isCurrent = row.resolvedPageIndex != null && row.resolvedPageIndex == currentPageIndex
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(if (isCurrent) FolioColors.AccentSoft else Color.Transparent)
                                        .clickable(enabled = row.resolvedPageIndex != null && row.resolvedPageId != null) {
                                            val pid = row.resolvedPageId
                                            val pidx = row.resolvedPageIndex
                                            if (pid != null && pidx != null) onJumpToPage(pid, pidx)
                                        }
                                        .padding(
                                            start = (8 + row.depth.coerceAtMost(6) * 14).dp,
                                            end = 10.dp,
                                            top = 9.dp,
                                            bottom = 9.dp,
                                        )
                                        .testTag("doc-outline-node-${row.node.id}"),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    if (hasKids) {
                                        Box(
                                            modifier = Modifier
                                                .size(22.dp)
                                                .clip(CircleShape)
                                                .clickable {
                                                    expandedIds = if (isExpanded) expandedIds - row.node.id else expandedIds + row.node.id
                                                }
                                                .testTag("doc-outline-toggle-${row.node.id}"),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            InkSymbol(
                                                InkIcon.Next,
                                                Modifier.size(14.dp).rotate(if (isExpanded) 90f else 0f),
                                                color = ChromeMuted,
                                            )
                                        }
                                    } else {
                                        Spacer(Modifier.width(6.dp))
                                    }
                                    Text(
                                        row.node.title,
                                        modifier = Modifier.weight(1f).padding(horizontal = 4.dp),
                                        fontSize = if (row.depth == 0) 13.sp else 12.sp,
                                        fontWeight = if (isCurrent || row.depth == 0) FontWeight.Medium else FontWeight.Normal,
                                        color = if (isCurrent) FolioColors.SageText else ChromeInk,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    row.resolvedPageIndex?.let { idx ->
                                        Text(
                                            "${idx + 1}",
                                            fontSize = 11.sp,
                                            color = if (isCurrent) FolioColors.SageText else ChromeMuted,
                                        )
                                    }
                                }
                            }
                        }

                        if (meta.customOutlines.isNotEmpty()) {
                            if (flatPdfRows.isNotEmpty()) {
                                item(key = "custom-header") {
                                    Text(
                                        "自定义目录（长按可删除）",
                                        Modifier.padding(start = 10.dp, top = 12.dp, bottom = 4.dp),
                                        fontSize = 11.sp,
                                        color = ChromeMuted,
                                    )
                                }
                            }
                            itemsIndexed(meta.customOutlines, key = { _, item -> "custom-${item.id}" }) { _, item ->
                                val idx = pageIndexById[item.pageId] ?: item.pageIndex.takeIf { it in notebook.pages.indices }
                                val pid = idx?.let { notebook.pages[it].id }
                                val isCurrent = idx != null && idx == currentPageIndex
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(if (isCurrent) FolioColors.AccentSoft else Color.Transparent)
                                        .combinedClickable(
                                            onClick = { if (pid != null && idx != null) onJumpToPage(pid, idx) },
                                            onLongClick = { pendingDeleteCustom = item },
                                        )
                                        .padding(horizontal = 12.dp, vertical = 9.dp)
                                        .testTag("doc-custom-outline-${item.id}"),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        item.title,
                                        modifier = Modifier.weight(1f).padding(end = 6.dp),
                                        fontSize = 13.sp,
                                        fontWeight = if (isCurrent) FontWeight.Medium else FontWeight.Normal,
                                        color = if (isCurrent) FolioColors.SageText else ChromeInk,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    idx?.let {
                                        Text(
                                            "${it + 1}",
                                            fontSize = 11.sp,
                                            color = if (isCurrent) FolioColors.SageText else ChromeMuted,
                                        )
                                    }
                                }
                            }
                        }

                        if (legacyPageOutlines.isNotEmpty()) {
                            itemsIndexed(legacyPageOutlines, key = { _, item -> "page-outline-${item.first}" }) { _, (pid, idx, title) ->
                                val isCurrent = idx == currentPageIndex
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(if (isCurrent) FolioColors.AccentSoft else Color.Transparent)
                                        .clickable { onJumpToPage(pid, idx) }
                                        .padding(horizontal = 12.dp, vertical = 9.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        title,
                                        modifier = Modifier.weight(1f).padding(end = 6.dp),
                                        fontSize = 13.sp,
                                        color = if (isCurrent) FolioColors.SageText else ChromeInk,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text("${idx + 1}", fontSize = 11.sp, color = ChromeMuted)
                                }
                            }
                        }
                    }
                }
            }

            else -> {
                // Tab 2: Bookmarks
                val currentBookmarked = currentPageId in bookmarkSet
                Box(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp)) {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .clickable(role = Role.Button) {
                                NotebookOutlineStore.toggleBookmark(context, notebook.id, currentPageId)
                            }
                            .testTag("doc-toggle-current-bookmark"),
                        shape = RoundedCornerShape(10.dp),
                        color = if (currentBookmarked) FolioColors.SurfaceRaised else FolioColors.AccentSoft,
                        border = BorderStroke(1.dp, if (currentBookmarked) ChromeLine else FolioColors.Sage.copy(alpha = 0.28f)),
                    ) {
                        Row(
                            Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center,
                        ) {
                            InkSymbol(
                                if (currentBookmarked) InkIcon.BookmarkFilled else InkIcon.ReaderBookmark,
                                Modifier.size(15.dp),
                                color = FolioColors.SageText,
                            )
                            Spacer(Modifier.width(5.dp))
                            Text(
                                if (currentBookmarked) "取消第 ${currentPageIndex + 1} 页书签" else "收藏当前页（第 ${currentPageIndex + 1} 页）",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                color = FolioColors.SageText,
                                maxLines = 1,
                            )
                        }
                    }
                }

                val bookmarkedPages = remember(notebook.pages, bookmarkSet) {
                    notebook.pages.mapIndexedNotNull { idx, p -> if (p.id in bookmarkSet) idx to p else null }
                }
                if (bookmarkedPages.isEmpty()) {
                    Box(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 18.dp), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("— 暂无书签 —", fontSize = 13.sp, color = ChromeMuted, modifier = Modifier.testTag("doc-bookmarks-empty"))
                            Text(
                                "点上方按钮或缩略图右上角即可收藏页面",
                                fontSize = 11.sp,
                                color = ChromeMuted.copy(alpha = 0.8f),
                            )
                        }
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.weight(1f).fillMaxWidth().testTag("doc-bookmarks-list"),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        itemsIndexed(bookmarkedPages, key = { _, pair -> pair.second.id }) { _, (idx, sheet) ->
                            val isCurrent = sheet.id == currentPageId
                            val subtitle = meta.customOutlines.firstOrNull { it.pageId == sheet.id }?.title
                                ?: sheet.outline.trim().takeIf { it.isNotEmpty() }
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable { onJumpToPage(sheet.id, idx) }
                                    .testTag("doc-bookmark-item-${idx + 1}"),
                                shape = RoundedCornerShape(10.dp),
                                color = if (isCurrent) FolioColors.AccentSoft else FolioColors.SurfaceRaised,
                                border = BorderStroke(1.dp, if (isCurrent) FolioColors.SageStrong else ChromeLine),
                            ) {
                                Row(
                                    Modifier.padding(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    NotebookPageThumbnail(
                                        page = sheet,
                                        modifier = Modifier
                                            .width(42.dp)
                                            .aspectRatio((1f / pageHeightRatio(notebook.widePageAspect ?: 0f)).coerceIn(0.55f, 1.85f))
                                            .clip(RoundedCornerShape(5.dp)),
                                        pageAspect = notebook.widePageAspect,
                                    )
                                    Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                                        Text(
                                            "第 ${idx + 1} 页",
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = if (isCurrent) FolioColors.SageText else ChromeInk,
                                        )
                                        if (subtitle != null) {
                                            Text(
                                                subtitle,
                                                fontSize = 11.sp,
                                                color = ChromeMuted,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                    }
                                    Box(
                                        modifier = Modifier
                                            .size(30.dp)
                                            .clip(CircleShape)
                                            .clickable {
                                                NotebookOutlineStore.toggleBookmark(context, notebook.id, sheet.id)
                                            }
                                            .testTag("doc-bookmark-remove-${idx + 1}"),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        InkSymbol(InkIcon.BookmarkFilled, Modifier.size(16.dp), color = FolioColors.SageStrong)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
