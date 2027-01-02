package com.allient.folio

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember

/**
 * Two visible sheets can both publish ink before Compose delivers the next notebook.
 * Keep this frame's writes in order, including page insertion and the reading position.
 * A new notebook snapshot replaces the whole draft, so imports and undo still win.
 */
internal class PageWrites(initial: Notebook) {
    var current = initial
        private set

    fun viewed(id: String) {
        current = current.copy(lastViewedPageId = id)
    }

    fun replace(page: NotebookPage) {
        current = current.copy(updatedAt = System.currentTimeMillis(),
            pages = current.pages.map { if (it.id == page.id) page else it })
    }

    fun insert(open: NotebookPage, added: NotebookPage, position: String): Int {
        val pages = current.pages.toMutableList()
        val index = pages.indexOfFirst { it.id == open.id }
        if (index >= 0) pages[index] = open
        val at = when {
            index < 0 || position == "Last Page" -> pages.size
            position == "Before" -> index
            else -> index + 1
        }
        pages.add(at, added)
        current = current.copy(pages = pages, lastViewedPageId = added.id, updatedAt = System.currentTimeMillis())
        return at
    }
}

/** The open page as the editor has it, which may be ahead of the saved notebook by a stroke or two. */
private class EditedPage(saved: NotebookPage) : MutableState<NotebookPage> {
    private val state = mutableStateOf(saved)
    private val own = OwnEdits<NotebookPage>().apply { sent(saved) }

    override var value: NotebookPage
        get() = state.value
        set(next) { own.sent(next); state.value = next }

    /** Takes [saved] when it was changed elsewhere (an import, a note moved from another page), not when it is an own edit. */
    fun follow(saved: NotebookPage) { if (!own.returned(saved) && saved != value) value = saved }

    override fun component1() = value
    override fun component2(): (NotebookPage) -> Unit = { value = it }
}

/**
 * The page being edited, following [savedPage]. The effect runs after the frame that brought [savedPage]: a stroke
 * written meanwhile is already in the edited page, and putting the older page back lost it (issue #33).
 */
@Composable
internal fun rememberEditedPage(savedPage: NotebookPage): MutableState<NotebookPage> {
    val edited = remember(savedPage.id) { EditedPage(savedPage) }
    LaunchedEffect(savedPage) { edited.follow(savedPage) }
    return edited
}
