package com.example.fm1burger

/**
 * 3.84 FM MONITOR with several FM-1s: how the screens share the display. Pure Kotlin, no Android classes, so a plain JVM
 * can check it (tools/vacuum_check/MirrorCheck.kt).
 *
 * One FM-1: its screen has the whole display (as before 3.84). Two: side by side on a wide display, one above the other on
 * a tall one. Three or four: a 2 x 2, row by row (with three, the last cell stays empty). At most [MAX] screens.
 * From two on, a bar at the top of the display is kept free (for the EXIT button and the title), and each cell has a
 * strip at its top for the FM-1's name.
 */
object MonitorGrid {
    const val MAX = 4

    /** A cell of the display: left, top, right, bottom (right and bottom are not inside). */
    class Cell(val l: Int, val t: Int, val r: Int, val b: Int) {
        val w: Int get() = r - l
        val h: Int get() = b - t
        fun has(x: Int, y: Int): Boolean = x >= l && x < r && y >= t && y < b
    }

    /** The cells of [n] screens (n of 1 to [MAX]; more is cut to [MAX], less than 1 is none) on a display [w] x [h]. */
    fun cells(n0: Int, w: Int, h: Int, bar: Int): List<Cell> {
        val n = minOf(n0, MAX)
        if (n < 1) return emptyList()
        if (n == 1) return listOf(Cell(0, 0, w, h))
        val top = minOf(bar, h)
        val ah = h - top
        if (n == 2) {
            return if (w >= ah) listOf(Cell(0, top, w / 2, h), Cell(w / 2, top, w, h))
            else listOf(Cell(0, top, w, top + ah / 2), Cell(0, top + ah / 2, w, h))
        }
        val cw = w / 2
        val ch = ah / 2
        return List(n) { i ->
            val col = i % 2
            val row = i / 2
            Cell(col * cw, top + row * ch, if (col == 1) w else cw, if (row == 1) h else top + ch)
        }
    }

    /** The side of the square the picture gets in [c], with [label] px at the top of the cell kept for the name. */
    fun side(c: Cell, label: Int): Int = maxOf(0, minOf(c.w, c.h - label))

    /** The picture's square in [c]: left, top and side (centred under the label). */
    fun picture(c: Cell, label: Int): IntArray {
        val s = side(c, label)
        return intArrayOf(c.l + (c.w - s) / 2, c.t + label + (c.h - label - s) / 2, s)
    }

    /** The index of the cell at (x, y), or -1. */
    fun hit(cells: List<Cell>, x: Int, y: Int): Int {
        for (i in cells.indices) if (cells[i].has(x, y)) return i
        return -1
    }
}
