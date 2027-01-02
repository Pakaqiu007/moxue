package com.allient.folio

import kotlin.math.abs

internal enum class TabSide(val label: String) {
    Left("左侧"), Right("右侧");
    val opposite get() = if (this == Left) Right else Left
}

/** The first axis past slop wins for the whole gesture, even if the finger later changes direction. */
internal enum class TabMotion { Pending, Scroll, Pull, Lifted, Cancelled }

internal fun TabMotion.move(dx: Float, dy: Float, slop: Float, lift: Float): TabMotion = when {
    this == TabMotion.Pending && abs(dx) >= slop && abs(dx) >= abs(dy) -> TabMotion.Scroll
    this == TabMotion.Pending && dy <= -slop -> TabMotion.Cancelled
    this == TabMotion.Pending && dy < slop -> this
    this == TabMotion.Pending || this == TabMotion.Pull -> if (dy >= lift) TabMotion.Lifted else TabMotion.Pull
    else -> this
}

/** Local editor pixels. The toolbar, outside the window and the resize grip are all safe release zones. */
internal data class TabTargets(val width: Int, val height: Int, val top: Float, val seam: Float, val gap: Float) {
    fun hit(x: Float, y: Float): TabSide? = when {
        !x.isFinite() || !y.isFinite() || x < 0 || x >= width || y < top || y >= height -> null
        x < seam - gap -> TabSide.Left
        x > seam + gap -> TabSide.Right
        else -> null
    }
}

internal sealed interface TabPlacement {
    data class Pick(val side: TabSide) : TabPlacement
    data class Open(val id: String, val side: TabSide, val focusSide: Boolean) : TabPlacement
    data class Navigate(val id: String) : TabPlacement
    data class Reposition(val side: TabSide, val focusSide: Boolean) : TabPlacement
}

/** Position only the secondary editor when exchanging places. Neither page changes ownership. */
internal fun planTabPlacement(
    main: String, other: String?, otherSide: TabSide, dragged: String, target: TabSide,
    tabs: List<DocumentTab>, available: (String) -> Boolean,
): TabPlacement? {
    if (main == other || !available(main) || (other != null && !available(other))) return null
    if (tabs.none { it.id == dragged && it.deletedAt == 0L } || !available(dragged)) return null
    if (other != null) return when (dragged) {
        main -> TabPlacement.Reposition(target.opposite, false)
        other -> TabPlacement.Reposition(target, true)
        else -> if (target == otherSide) TabPlacement.Open(dragged, target, true) else TabPlacement.Navigate(dragged)
    }
    if (dragged != main) return TabPlacement.Open(dragged, target, true)
    val previous = tabs.asSequence()
        .filter { it.id != main && it.deletedAt == 0L && it.openedAt > 0 && available(it.id) }
        .maxByOrNull { it.openedAt }
    return if (previous != null) TabPlacement.Open(previous.id, target.opposite, false)
    else TabPlacement.Pick(target.opposite)
}
