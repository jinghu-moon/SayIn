package seeyuer.sayin.ui

import kotlin.math.roundToInt

internal data class DraftBreakPoint(
    val offset: Int,
    val visibleEnd: Int,
    val endWidth: Float,
    val nextWidth: Float,
    val endStretch: Float,
    val nextStretch: Float,
)

internal data class DraftBrokenLine(
    val start: Int,
    val end: DraftBreakPoint,
)

/**
 * Fixed-width Knuth–Plass with rigid glyphs, bounded stretch, and legal breakpoints.
 * The final line uses natural spacing. This editor variant scores underfull lines
 * too, so narrow drafts do not need to stretch protected spaces to find a path.
 */
internal fun knuthPlassDraftLines(
    points: List<DraftBreakPoint>,
    width: Float,
    em: Float,
    justify: Boolean,
): List<DraftBrokenLine>? {
    val cost = DoubleArray(points.size) { Double.POSITIVE_INFINITY }
    val predecessor = IntArray(points.size) { -1 }
    cost[0] = 0.0
    for (end in 1 until points.size) {
        val last = end == points.lastIndex
        val target = points[end]
        for (start in end - 1 downTo 0) {
            val source = points[start]
            val advance = target.endWidth - source.nextWidth
            if (advance > width) break
            if (source.offset >= target.visibleEnd || !cost[start].isFinite()) continue

            val slack = width - advance
            val stretch = (target.endStretch - source.nextStretch).coerceAtLeast(0f)
            val ratio = if (last) {
                // Penalize a lone character/very short word on the final line.
                if (start == 0) 0f else ((2f * em - advance) / em).coerceAtLeast(0f)
            } else if (justify) {
                (slack / stretch.coerceAtLeast(em / 2f)).coerceAtMost(1f) +
                    ((slack - stretch).coerceAtLeast(0f) / em)
            } else {
                slack / em
            }
            val badness = (100.0 * ratio * ratio * ratio).coerceAtMost(10_000.0).roundToInt()
            val demerit = 10.0 + badness
            val total = cost[start] + demerit * demerit
            if (total < cost[end]) {
                cost[end] = total
                predecessor[end] = start
            }
        }
    }

    if (predecessor.last() < 0) return null
    return buildList {
        var end = points.lastIndex
        while (end > 0) {
            val start = predecessor[end]
            add(DraftBrokenLine(points[start].offset, points[end]))
            end = start
        }
        reverse()
    }
}
