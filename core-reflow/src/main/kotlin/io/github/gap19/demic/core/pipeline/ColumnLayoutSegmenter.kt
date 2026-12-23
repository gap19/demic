package io.github.gap19.demic.core.pipeline

import io.github.gap19.demic.core.model.GlyphPosition
import io.github.gap19.demic.core.model.GlyphSpacing
import io.github.gap19.demic.core.model.NormalizedRect
import io.github.gap19.demic.core.model.ProbedPage
import io.github.gap19.demic.core.model.ResolvedDocumentProfile
import kotlin.math.abs

data class TextLineSegment(
    val pageIndex: Int,
    val glyphs: List<GlyphPosition>,
    val text: String,
    val x0: Float,
    val y0: Float,
    val x1: Float,
    val y1: Float,
    val baselineY: Float,
    val medianFontSize: Float,
    val boldRatio: Float,
    val italicRatio: Float,
    val mathRatio: Float,
    val columnIndex: Int,
    val columnLeftX: Float,
    val columnRightX: Float
) {
    val width: Float get() = (x1 - x0).coerceAtLeast(0f)
    val height: Float get() = (y1 - y0).coerceAtLeast(0f)
    val centerX: Float get() = (x0 + x1) * 0.5f
    val centerY: Float get() = (y0 + y1) * 0.5f

    fun normalizedRect(pageW: Float, pageH: Float): NormalizedRect = NormalizedRect(
        x0 = (x0 / pageW).coerceIn(0f, 1f),
        y0 = (y0 / pageH).coerceIn(0f, 1f),
        x1 = (x1 / pageW).coerceIn(0f, 1f),
        y1 = (y1 / pageH).coerceIn(0f, 1f)
    )
}

data class PageColumnLayout(
    val pageIndex: Int,
    val widthPt: Float,
    val heightPt: Float,
    val isTwoColumnPage: Boolean,
    val gutterX: Float?,
    val orderedLines: List<TextLineSegment>
)

class ColumnLayoutSegmenter {

    private data class RawSegment(
        val glyphs: List<GlyphPosition>,
        val text: String,
        val x0: Float,
        val y0: Float,
        val x1: Float,
        val y1: Float,
        val baselineY: Float,
        val medianFontSize: Float,
        val boldRatio: Float,
        val italicRatio: Float,
        val mathRatio: Float
    )

    private data class VisualRow(
        val baselineY: Float,
        val segments: List<RawSegment>
    )

    fun segmentPage(
        page: ProbedPage,
        profile: ResolvedDocumentProfile = ResolvedDocumentProfile.ARTICLE
    ): PageColumnLayout {
        val activeGlyphs = page.glyphs.filter { it.unicode.isNotEmpty() && abs(it.rotationDeg) < 35f }
        if (activeGlyphs.isEmpty()) {
            return PageColumnLayout(page.pageIndex, page.widthPt, page.heightPt, false, null, emptyList())
        }

        val rawSegments = buildRawSegments(activeGlyphs, profile)
        if (rawSegments.isEmpty()) {
            return PageColumnLayout(page.pageIndex, page.widthPt, page.heightPt, false, null, emptyList())
        }

        val contentLeft = rawSegments.minOf { it.x0 }
        val contentRight = rawSegments.maxOf { it.x1 }
        val contentWidth = (contentRight - contentLeft).coerceAtLeast(1f)

        val rows = groupIntoVisualRows(rawSegments)
        val gutter = findBestCentralGutter(rows, page.widthPt, contentWidth, profile)

        if (gutter == null) {
            val orderedSingle = mergeSameRowSegments(
                segments = rawSegments,
                maxSpan = page.widthPt,
                wideSingleColumn = profile == ResolvedDocumentProfile.DISSERTATION,
                mergePageNumberTails = true
            )
                .sortedWith(compareBy<RawSegment> { it.baselineY }.thenBy { it.x0 })
                .map { seg ->
                    seg.toLineSegment(page.pageIndex, 0, contentLeft, contentRight)
                }
            return PageColumnLayout(page.pageIndex, page.widthPt, page.heightPt, false, null, orderedSingle)
        }

        // Partition rows into horizontal bands separated by rows that cross the central gutter
        val bands = mutableListOf<Pair<Boolean, MutableList<VisualRow>>>()
        for (row in rows) {
            val crossesGutter = row.segments.any { seg ->
                seg.x0 < gutter - 4f && seg.x1 > gutter + 4f
            }
            val last = bands.lastOrNull()
            if (last == null || last.first != crossesGutter) {
                bands.add(crossesGutter to mutableListOf(row))
            } else {
                last.second.add(row)
            }
        }

        val ordered = mutableListOf<TextLineSegment>()
        var twoColLineCount = 0
        var twoColFullLineCount = 0

        for ((isCrossingBand, bandRows) in bands) {
            val bandSegs = bandRows.flatMap { it.segments }
            if (isCrossingBand) {
                val merged = mergeSameRowSegments(bandSegs, page.widthPt)
                    .sortedWith(compareBy<RawSegment> { it.baselineY }.thenBy { it.x0 })
                for (seg in merged) {
                    ordered.add(seg.toLineSegment(page.pageIndex, 0, contentLeft, contentRight))
                }
            } else {
                val leftSegs = bandSegs.filter { (it.x0 + it.x1) * 0.5f < gutter }
                val rightSegs = bandSegs.filter { (it.x0 + it.x1) * 0.5f >= gutter }

                val isValidTwoColBand = isValidTwoColumnBand(leftSegs, rightSegs, gutter, contentWidth)
                if (isValidTwoColBand) {
                    val leftColLeft = leftSegs.minOf { it.x0 }
                    val leftColRight = leftSegs.maxOf { it.x1 }
                    val rightColLeft = rightSegs.minOf { it.x0 }
                    val rightColRight = rightSegs.maxOf { it.x1 }

                    val mergedLeft = mergeSameRowSegments(leftSegs, gutter - leftColLeft + 12f)
                        .sortedWith(compareBy<RawSegment> { it.baselineY }.thenBy { it.x0 })
                    val mergedRight = mergeSameRowSegments(rightSegs, page.widthPt - gutter + 12f)
                        .sortedWith(compareBy<RawSegment> { it.baselineY }.thenBy { it.x0 })

                    val leftSpan = (leftColRight - leftColLeft).coerceAtLeast(1f)
                    val rightSpan = (rightColRight - rightColLeft).coerceAtLeast(1f)
                    for (seg in mergedLeft) {
                        ordered.add(seg.toLineSegment(page.pageIndex, 1, leftColLeft, leftColRight))
                        twoColLineCount++
                        if (seg.x1 - seg.x0 >= leftSpan * PROSE_LINE_FILL) twoColFullLineCount++
                    }
                    for (seg in mergedRight) {
                        ordered.add(seg.toLineSegment(page.pageIndex, 2, rightColLeft, rightColRight))
                        twoColLineCount++
                        if (seg.x1 - seg.x0 >= rightSpan * PROSE_LINE_FILL) twoColFullLineCount++
                    }
                } else {
                    val merged = mergeSameRowSegments(bandSegs, page.widthPt)
                        .sortedWith(compareBy<RawSegment> { it.baselineY }.thenBy { it.x0 })
                    for (seg in merged) {
                        ordered.add(seg.toLineSegment(page.pageIndex, 0, contentLeft, contentRight))
                    }
                }
            }
        }

        // Real two-column prose fills most of each column width; table pages split at a central cell gap do not.
        val isTwoColPage = twoColLineCount >= 8 &&
            twoColLineCount * 3 >= ordered.size &&
            twoColFullLineCount * 100 >= twoColLineCount * 35
        return PageColumnLayout(
            pageIndex = page.pageIndex,
            widthPt = page.widthPt,
            heightPt = page.heightPt,
            isTwoColumnPage = isTwoColPage,
            gutterX = if (isTwoColPage) gutter else null,
            orderedLines = ordered
        )
    }

    private fun groupIntoVisualRows(segments: List<RawSegment>): List<VisualRow> {
        val sorted = segments.sortedWith(compareBy<RawSegment> { it.baselineY }.thenBy { it.x0 })
        val groups = mutableListOf<MutableList<RawSegment>>()
        for (seg in sorted) {
            val last = groups.lastOrNull()
            if (last == null) {
                groups.add(mutableListOf(seg))
            } else {
                val ref = last.first()
                val tol = baselineRowTolerance(ref.medianFontSize, seg.medianFontSize)
                if (abs(seg.baselineY - ref.baselineY) <= tol) {
                    last.add(seg)
                } else {
                    groups.add(mutableListOf(seg))
                }
            }
        }
        return groups.map { rowSegs ->
            VisualRow(
                baselineY = rowSegs.map { it.baselineY }.average().toFloat(),
                segments = rowSegs.sortedBy { it.x0 }
            )
        }
    }

    private fun findBestCentralGutter(
        rows: List<VisualRow>,
        pageWidth: Float,
        contentWidth: Float,
        profile: ResolvedDocumentProfile = ResolvedDocumentProfile.ARTICLE
    ): Float? {
        if (rows.size < 6) return null
        val searchMin = (pageWidth * 0.43f).toInt()
        val searchMax = (pageWidth * 0.57f).toInt()
        if (searchMax <= searchMin) return null

        var bestX = -1f
        var bestSplitRowCount = 0
        var bestClearance = 0f

        var x = searchMin
        while (x <= searchMax) {
            val xf = x.toFloat()
            var dualRows = 0
            var crossingRows = 0
            var leftOnlyRows = 0
            var rightOnlyRows = 0
            var leftMax = 0f
            var rightMin = pageWidth
            val leftWidths = mutableListOf<Float>()
            val rightWidths = mutableListOf<Float>()

            for (row in rows) {
                val crosses = row.segments.any { it.x0 < xf - 3f && it.x1 > xf + 3f }
                if (crosses) {
                    if (row.segments.any { (it.x1 - it.x0) >= contentWidth * 0.35f }) {
                        crossingRows++
                    }
                    continue
                }
                val left = row.segments.filter { it.x1 <= xf + 3f }
                val right = row.segments.filter { it.x0 >= xf - 3f }
                if (left.isNotEmpty() && right.isNotEmpty()) {
                    dualRows++
                    val lEnd = left.maxOf { it.x1 }
                    val rStart = right.minOf { it.x0 }
                    if (lEnd > leftMax) leftMax = lEnd
                    if (rStart < rightMin) rightMin = rStart
                    leftWidths.add(lEnd - left.minOf { it.x0 })
                    rightWidths.add(right.maxOf { it.x1 } - rStart)
                } else if (left.isNotEmpty()) {
                    leftOnlyRows++
                } else if (right.isNotEmpty()) {
                    rightOnlyRows++
                }
            }

            val clearance = rightMin - leftMax
            val avgL = if (leftWidths.isNotEmpty()) leftWidths.average().toFloat() else 0f
            val avgR = if (rightWidths.isNotEmpty()) rightWidths.average().toFloat() else 0f
            val totalCleanSideRows = dualRows + minOf(leftOnlyRows, rightOnlyRows)

            val minDual = if (profile == ResolvedDocumentProfile.DISSERTATION) 8 else 4
            val minClearance = if (profile == ResolvedDocumentProfile.DISSERTATION) 11f else 7f
            val crossingDominated = if (profile == ResolvedDocumentProfile.DISSERTATION) {
                crossingRows > dualRows
            } else {
                crossingRows >= dualRows * 4 && dualRows <= 4
            }

            if (!crossingDominated &&
                dualRows >= minDual &&
                clearance >= minClearance &&
                avgL >= contentWidth * 0.14f &&
                avgR >= contentWidth * 0.14f
            ) {
                if (totalCleanSideRows > bestSplitRowCount ||
                    (totalCleanSideRows == bestSplitRowCount && clearance > bestClearance)
                ) {
                    bestSplitRowCount = totalCleanSideRows
                    bestClearance = clearance
                    bestX = (leftMax + rightMin) * 0.5f
                }
            }
            x += 2
        }

        return if (bestX > 0f) bestX else null
    }

    private fun isValidTwoColumnBand(
        leftSegs: List<RawSegment>,
        rightSegs: List<RawSegment>,
        gutter: Float,
        contentWidth: Float
    ): Boolean {
        if (leftSegs.size < 3 || rightSegs.size < 3) return false
        val leftMax = leftSegs.maxOf { it.x1 }
        val rightMin = rightSegs.minOf { it.x0 }
        if (rightMin - leftMax < 6f) return false
        val leftSpan = leftMax - leftSegs.minOf { it.x0 }
        val rightSpan = rightSegs.maxOf { it.x1 } - rightMin
        return leftSpan >= contentWidth * 0.15f && rightSpan >= contentWidth * 0.15f
    }

    private fun buildRawSegments(
        glyphs: List<GlyphPosition>,
        profile: ResolvedDocumentProfile = ResolvedDocumentProfile.ARTICLE
    ): List<RawSegment> {
        val byY = glyphs.sortedWith(compareBy<GlyphPosition> { it.baselineY }.thenBy { it.x })
        val rows = mutableListOf<MutableList<GlyphPosition>>()

        for (g in byY) {
            var placed = false
            for (i in rows.lastIndex downTo maxOf(0, rows.lastIndex - 3)) {
                val row = rows[i]
                val ref = row.first()
                val tol = baselineRowTolerance(ref.fontSizePt, g.fontSizePt)
                if (abs(g.baselineY - ref.baselineY) <= tol) {
                    row.add(g)
                    placed = true
                    break
                }
            }
            if (!placed) {
                rows.add(mutableListOf(g))
            }
        }
        absorbSatelliteScriptRows(rows)

        val gapScale = if (profile == ResolvedDocumentProfile.DISSERTATION) 1.55f else 1.0f
        val segments = mutableListOf<RawSegment>()
        for (row in rows) {
            val sorted = row.sortedBy { it.x }
            val current = mutableListOf<GlyphPosition>()
            for (g in sorted) {
                if (current.isEmpty()) {
                    current.add(g)
                } else {
                    val prev = current.last()
                    val gap = g.x - prev.xEnd
                    val minFont = minOf(prev.fontSizePt, g.fontSizePt).coerceAtLeast(6f)
                    val styleJump = abs(prev.fontSizePt - g.fontSizePt) > 1.2f
                    val splitThreshold = if (styleJump) {
                        maxOf(9.5f, minFont * 1.15f) * gapScale
                    } else {
                        maxOf(11.0f, minFont * 1.25f) * gapScale
                    }
                    if (gap > splitThreshold) {
                        makeRawSegment(current)?.let { segments.add(it) }
                        current.clear()
                    }
                    current.add(g)
                }
            }
            makeRawSegment(current)?.let { segments.add(it) }
        }
        return segments
    }

    /**
     * Re-attaches superscript and subscript glyph rows (footnote markers, affiliation numbers,
     * exponents, chemical indices) to the text row they belong to. Without this, a raised
     * marker such as "result¹" becomes its own visual row and is reflowed as a stray line.
     */
    private fun absorbSatelliteScriptRows(rows: MutableList<MutableList<GlyphPosition>>) {
        if (rows.size < 2) return
        var idx = 0
        while (idx < rows.size) {
            val sat = rows[idx]
            val nonBlank = sat.filter { it.unicode.isNotBlank() }
            if (nonBlank.isEmpty() || nonBlank.size > 6) {
                idx++
                continue
            }
            val satFont = nonBlank.map { it.fontSizePt }.sorted()[nonBlank.size / 2]
            val satBase = nonBlank.map { it.baselineY }.sorted()[nonBlank.size / 2]
            val satX0 = nonBlank.minOf { it.x }
            val satX1 = nonBlank.maxOf { it.xEnd }

            var bestHost = -1
            var bestDist = Float.MAX_VALUE
            for (h in maxOf(0, idx - 2)..minOf(rows.lastIndex, idx + 2)) {
                if (h == idx) continue
                val host = rows[h].filter { it.unicode.isNotBlank() }
                if (host.size < 3) continue
                val hostFont = host.map { it.fontSizePt }.sorted()[host.size / 2]
                if (satFont > hostFont * 0.88f) continue
                val hostBase = host.map { it.baselineY }.sorted()[host.size / 2]
                val shift = satBase - hostBase
                val withinScript = (shift < 0f && -shift <= hostFont * 0.58f) || (shift >= 0f && shift <= hostFont * 0.38f)
                if (!withinScript) continue
                val hostX0 = host.minOf { it.x }
                val hostX1 = host.maxOf { it.xEnd }
                if (satX1 < hostX0 - hostFont * 0.6f || satX0 > hostX1 + hostFont * 1.2f) continue
                val dist = abs(shift)
                if (dist < bestDist) {
                    bestDist = dist
                    bestHost = h
                }
            }
            if (bestHost >= 0) {
                rows[bestHost].addAll(sat)
                rows.removeAt(idx)
            } else {
                idx++
            }
        }
    }

    private fun mergeSameRowSegments(
        segments: List<RawSegment>,
        maxSpan: Float,
        wideSingleColumn: Boolean = false,
        mergePageNumberTails: Boolean = false
    ): List<RawSegment> {
        if (segments.size <= 1) return segments
        val sorted = segments.sortedWith(compareBy<RawSegment> { it.baselineY }.thenBy { it.x0 })
        val out = mutableListOf<RawSegment>()
        for (seg in sorted) {
            val prev = out.lastOrNull()
            val sameRow = prev != null &&
                abs(seg.baselineY - prev.baselineY) <= baselineRowTolerance(prev.medianFontSize, seg.medianFontSize) &&
                seg.x0 >= prev.x1 - 2f &&
                (seg.x1 - prev.x0) <= maxSpan
            val maxGap = if (prev != null && wideSingleColumn) {
                // Allow merging stretched justified words OR right-aligned page numbers on ToC lines
                val rightIsPageNum = PAGE_TAIL_REGEX.matches(seg.text.trim())
                if (rightIsPageNum) maxSpan else maxOf(64f, prev.medianFontSize * 5.2f)
            } else if (prev != null) {
                // Right-aligned ToC page numbers on single-column pages stay attached to their entry
                val rightIsTocPageNum = mergePageNumberTails &&
                    PAGE_TAIL_REGEX.matches(seg.text.trim()) &&
                    prev.text.trim().length >= 4 &&
                    prev.text.trim().any { it.isLetter() }
                if (rightIsTocPageNum) maxSpan else maxOf(24f, prev.medianFontSize * 3.0f)
            } else {
                0f
            }
            if (prev != null && sameRow && (seg.x0 - prev.x1) <= maxGap) {
                val combined = (prev.glyphs + seg.glyphs).sortedBy { it.x }
                makeRawSegment(combined)?.let { out[out.lastIndex] = it }
            } else {
                out.add(seg)
            }
        }
        return out
    }

    private fun makeRawSegment(glyphs: List<GlyphPosition>): RawSegment? {
        if (glyphs.isEmpty()) return null
        val sb = StringBuilder()
        var prev: GlyphPosition? = null
        for (g in glyphs) {
            if (prev != null && GlyphSpacing.shouldInsertSpace(prev, g)) {
                sb.append(' ')
            }
            sb.append(g.unicode)
            prev = g
        }
        val text = sb.toString().trim()
        if (text.isEmpty()) return null

        val nonBlank = glyphs.filter { it.unicode.isNotBlank() }
        if (nonBlank.isEmpty()) return null

        val sortedFonts = nonBlank.map { it.fontSizePt }.sorted()
        val medianFont = sortedFonts[sortedFonts.size / 2]
        val boldRatio = nonBlank.count { it.isBold }.toFloat() / nonBlank.size
        val italicRatio = nonBlank.count { it.isItalic }.toFloat() / nonBlank.size
        val mathRatio = nonBlank.count { it.isMathFont }.toFloat() / nonBlank.size
        val medianBaseline = nonBlank.map { it.baselineY }.sorted().let { it[it.size / 2] }

        return RawSegment(
            glyphs = glyphs.toList(),
            text = text,
            x0 = glyphs.minOf { it.x },
            y0 = glyphs.minOf { it.y },
            x1 = glyphs.maxOf { it.xEnd },
            y1 = glyphs.maxOf { it.yEnd },
            baselineY = medianBaseline,
            medianFontSize = medianFont,
            boldRatio = boldRatio,
            italicRatio = italicRatio,
            mathRatio = mathRatio
        )
    }

    private fun RawSegment.toLineSegment(
        pageIndex: Int,
        columnIndex: Int,
        colLeft: Float,
        colRight: Float
    ): TextLineSegment = TextLineSegment(
        pageIndex = pageIndex,
        glyphs = glyphs,
        text = text,
        x0 = x0,
        y0 = y0,
        x1 = x1,
        y1 = y1,
        baselineY = baselineY,
        medianFontSize = medianFontSize,
        boldRatio = boldRatio,
        italicRatio = italicRatio,
        mathRatio = mathRatio,
        columnIndex = columnIndex,
        columnLeftX = colLeft,
        columnRightX = colRight
    )

    companion object {
        private val PAGE_TAIL_REGEX = Regex("^(?:\\d{1,4}|[ivxlcdmIVXLCDM]{1,7})$")
        private const val PROSE_LINE_FILL = 0.70f

        /**
         * Baseline tolerance for grouping glyphs into one visual row. Probes report font sizes in
         * rendered page points, so the classic 45% of the smaller size is safe; the clamp guards
         * against pathological sizes from broken fonts swallowing neighbouring lines.
         */
        private fun baselineRowTolerance(fontA: Float, fontB: Float): Float {
            val refFont = minOf(fontA, fontB).coerceIn(5f, 24f)
            return maxOf(2.8f, refFont * 0.45f)
        }
    }
}
