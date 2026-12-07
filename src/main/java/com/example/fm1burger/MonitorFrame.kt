package com.example.fm1burger

/**
 * 3.90 FM MONITOR with one FM-1: the frame round its screen. Pure Kotlin, no Android classes, so a plain JVM can check it
 * (tools/vacuum_check/MirrorCheck.kt). It only says where things go; FmMonitor.kt draws them.
 *
 * The look is the owner's colour concept (the two first pictures): a header bar on top, the FM-1's screen in the middle
 * (a square slot), four panels round it (1 RECORD and 3 SONG MODE on the left, 2 SYNC and 4 SYSTEM INFO on the right) and a
 * hazard band at the bottom. A tall display has no room at the sides: it gets the header, the screen and the band only.
 * Nothing here touches sound; the panels are frames (SYNC and SYSTEM INFO show what the app already knows, no audio).
 */
object MonitorFrame {
    // colours (ARGB), from the colour concept
    const val PANEL_BG = 0xFF0A1520.toInt()
    const val CYAN = 0xFF5BC0D6.toInt()
    const val TITLE = 0xFFFFC896.toInt()
    const val FLAG = 0xFFB8352A.toInt()
    const val HAZARD = 0xFFE8B923.toInt()
    const val HAZARD_BG = 0xFF14141A.toInt()
    const val STRIPE_RED = 0xFFE5483A.toInt()
    const val STRIPE_ORANGE = 0xFFF08A3C.toInt()
    const val STRIPE_BLUE = 0xFF4FA3D9.toInt()

    val PANEL_TITLES = listOf("RECORD", "SYNC", "SONG MODE", "SYSTEM INFO")

    /** [panels] is empty on a display with no room at the sides; else 4 cells: 0 left top, 1 right top, 2 left bottom, 3 right bottom. */
    class Layout(
        val head: MonitorGrid.Cell,
        val foot: MonitorGrid.Cell,
        val slot: MonitorGrid.Cell,
        val panels: List<MonitorGrid.Cell>
    )

    /** The frame on a display [w] x [h]: a header [head] high, a band [foot] high at the bottom, [gap] between the parts,
     * and panels at least [minPanelW] wide (else none). The screen's slot is a square. */
    fun layout(w: Int, h: Int, head: Int, foot: Int, gap: Int, minPanelW: Int): Layout {
        val hh = minOf(head, h)
        val ff = minOf(foot, maxOf(0, h - hh))
        val headCell = MonitorGrid.Cell(0, 0, w, hh)
        val footCell = MonitorGrid.Cell(0, h - ff, w, h)
        val ay0 = hh + gap
        val ay1 = h - ff - gap
        val ah = maxOf(0, ay1 - ay0)
        if (w >= h) {
            val pw = (w - ah - 4 * gap) / 2
            if (pw >= minPanelW && ah > 0) {
                val x0 = (w - ah) / 2
                val slot = MonitorGrid.Cell(x0, ay0, x0 + ah, ay0 + ah)
                val half = (ah - gap) / 2
                val top0 = ay0
                val top1 = ay0 + half
                val bot0 = ay0 + half + gap
                val l0 = gap
                val l1 = gap + pw
                val r0 = w - gap - pw
                val r1 = w - gap
                val panels = listOf(
                    MonitorGrid.Cell(l0, top0, l1, top1), MonitorGrid.Cell(r0, top0, r1, top1),
                    MonitorGrid.Cell(l0, bot0, l1, ay1), MonitorGrid.Cell(r0, bot0, r1, ay1)
                )
                return Layout(headCell, footCell, slot, panels)
            }
        }
        val s = maxOf(0, minOf(w - 2 * gap, ah))
        val x0 = (w - s) / 2
        val y0 = ay0 + (ah - s) / 2
        return Layout(headCell, footCell, MonitorGrid.Cell(x0, y0, x0 + s, y0 + s), emptyList())
    }
}
