package io.github.gap19.demic.core.pipeline

import io.github.gap19.demic.core.model.GlyphPosition
import io.github.gap19.demic.core.model.GlyphSpacing
import io.github.gap19.demic.core.model.ProbedPage
import kotlin.math.abs

data class StrippedPagesResult(
    val pages: List<ProbedPage>,
    val strippedLineCount: Int
)

data class StrippedPage(
    val page: ProbedPage,
    val strippedLineCount: Int
)

/**
 * Lightweight per-page summary used to detect running headers and footers without
 * retaining every glyph of long documents in memory.
 */
data class PageMarginInfo(
    val pageIndex: Int,
    val topTemplates: Set<String>,
    val bottomTemplates: Set<String>,
    val fontBuckets: Map<Int, Int>
)

data class BoilerplateStats(
    val repeatedTop: Set<String>,
    val repeatedBottom: Set<String>,
    val bodyFontSize: Float
)

class BoilerplateStripper {

    private data class MarginLine(
        val pageIndex: Int,
        val isTop: Boolean,
        val normalizedTemplate: String,
        val rawText: String,
        val glyphIndices: List<Int>
    )

    /** Convenience path for callers that already hold every page in memory. */
    fun strip(pages: List<ProbedPage>): StrippedPagesResult {
        if (pages.isEmpty()) return StrippedPagesResult(pages, 0)
        val stats = buildStats(pages.map { analyze(it) })
        var total = 0
        val out = pages.map { page ->
            val result = stripPage(page, stats)
            total += result.strippedLineCount
            result.page
        }
        return StrippedPagesResult(out, total)
    }

    fun analyze(page: ProbedPage): PageMarginInfo {
        val keep = BooleanArray(page.glyphs.size) { true }
        removeRotatedMarginStamps(page, keep)
        val lines = groupMarginLines(page, keep)
        val top = lines.filter { it.isTop && it.normalizedTemplate.isNotBlank() }.map { it.normalizedTemplate }.toSet()
        val bottom = lines.filter { !it.isTop && it.normalizedTemplate.isNotBlank() }.map { it.normalizedTemplate }.toSet()

        val buckets = mutableMapOf<Int, Int>()
        if (page.pageIndex < FONT_SAMPLE_PAGES) {
            for (g in page.glyphs) {
                if (g.unicode.isNotBlank() && g.fontSizePt in 6f..22f) {
                    val bucket = (g.fontSizePt * 2f).toInt()
                    buckets[bucket] = (buckets[bucket] ?: 0) + 1
                }
            }
        }
        return PageMarginInfo(page.pageIndex, top, bottom, buckets)
    }

    fun buildStats(infos: List<PageMarginInfo>): BoilerplateStats {
        val pageCount = infos.size
        val minPagesForRunning = when {
            pageCount >= 6 -> 3
            pageCount >= 2 -> 2
            else -> Int.MAX_VALUE
        }
        val topCounts = mutableMapOf<String, Int>()
        val bottomCounts = mutableMapOf<String, Int>()
        val fontCounts = mutableMapOf<Int, Int>()
        for (info in infos) {
            info.topTemplates.forEach { topCounts[it] = (topCounts[it] ?: 0) + 1 }
            info.bottomTemplates.forEach { bottomCounts[it] = (bottomCounts[it] ?: 0) + 1 }
            info.fontBuckets.forEach { (k, v) -> fontCounts[k] = (fontCounts[k] ?: 0) + v }
        }
        val bodyFont = (fontCounts.maxByOrNull { it.value }?.key ?: 20) / 2f
        return BoilerplateStats(
            repeatedTop = topCounts.filterValues { it >= minPagesForRunning }.keys,
            repeatedBottom = bottomCounts.filterValues { it >= minPagesForRunning }.keys,
            bodyFontSize = bodyFont
        )
    }

    fun stripPage(page: ProbedPage, stats: BoilerplateStats): StrippedPage {
        val keep = BooleanArray(page.glyphs.size) { true }
        var stripped = 0
        if (removeRotatedMarginStamps(page, keep) > 0) stripped++

        for (ml in groupMarginLines(page, keep)) {
            val trimmed = ml.rawText.trim()
            val isRepeated = if (ml.isTop) ml.normalizedTemplate in stats.repeatedTop else ml.normalizedTemplate in stats.repeatedBottom
            val isStandalonePageNumber = PAGE_NUMBER_REGEX.matches(trimmed)
            val isFirstPageCopyright = page.pageIndex == 0 && !ml.isTop &&
                isCopyrightBoilerplate(trimmed, page, ml.glyphIndices, stats.bodyFontSize)
            if (isRepeated || isStandalonePageNumber || isFirstPageCopyright) {
                for (idx in ml.glyphIndices) keep[idx] = false
                stripped++
            }
        }

        if (page.pageIndex == 0) {
            stripped += stripFirstPagePublisherBlocks(page, keep, stats.bodyFontSize)
        }

        // Peer-review line numbers along the left edge
        val leftEdgeLines = groupLeftEdgeNumbers(page, keep)
        if (leftEdgeLines.size >= 8) {
            for (indices in leftEdgeLines) {
                for (idx in indices) keep[idx] = false
                stripped++
            }
        }

        val filtered = page.glyphs.filterIndexed { index, _ -> keep[index] }
        return StrippedPage(page.copy(glyphs = filtered), stripped)
    }

    private fun removeRotatedMarginStamps(page: ProbedPage, keep: BooleanArray): Int {
        var removed = 0
        for (i in page.glyphs.indices) {
            val g = page.glyphs[i]
            val inLateralMargin = g.x < page.widthPt * 0.085f || g.x > page.widthPt * 0.915f
            if (inLateralMargin && abs(g.rotationDeg) >= 45f) {
                keep[i] = false
                removed++
            }
        }
        return removed
    }

    private fun groupMarginLines(page: ProbedPage, keep: BooleanArray): List<MarginLine> {
        val topThreshold = page.heightPt * 0.088f
        val bottomThreshold = page.heightPt * 0.912f

        val candidates = mutableListOf<Pair<Int, GlyphPosition>>()
        for (i in page.glyphs.indices) {
            if (!keep[i]) continue
            val g = page.glyphs[i]
            val yCenter = g.y + g.height * 0.5f
            val inTop = yCenter < topThreshold
            val inBottom = yCenter > bottomThreshold
            if (inTop || inBottom) candidates.add(i to g)
        }
        if (candidates.isEmpty()) return emptyList()

        val sorted = candidates.sortedWith(compareBy<Pair<Int, GlyphPosition>> { it.second.baselineY }.thenBy { it.second.x })
        val lines = mutableListOf<MutableList<Pair<Int, GlyphPosition>>>()
        for (item in sorted) {
            val last = lines.lastOrNull()
            if (last == null) {
                lines.add(mutableListOf(item))
            } else {
                val ref = last.first().second
                val tol = maxOf(3.0f, minOf(24f, ref.fontSizePt) * 0.45f)
                if (abs(item.second.baselineY - ref.baselineY) <= tol) last.add(item) else lines.add(mutableListOf(item))
            }
        }

        return lines.mapNotNull { lineItems ->
            val ordered = lineItems.sortedBy { it.second.x }
            val text = buildSimpleText(ordered.map { it.second }).trim()
            if (text.isEmpty()) return@mapNotNull null
            val avgY = ordered.map { it.second.y + it.second.height * 0.5f }.average().toFloat()
            val isTop = avgY < topThreshold
            if (!isTop && avgY <= bottomThreshold) return@mapNotNull null
            MarginLine(
                pageIndex = page.pageIndex,
                isTop = isTop,
                normalizedTemplate = normalizeTemplate(text),
                rawText = text,
                glyphIndices = ordered.map { it.first }
            )
        }
    }

    private fun groupLeftEdgeNumbers(page: ProbedPage, keep: BooleanArray): List<List<Int>> {
        val leftBound = page.widthPt * 0.082f
        val candidates = mutableListOf<Pair<Int, GlyphPosition>>()
        for (i in page.glyphs.indices) {
            if (!keep[i]) continue
            val g = page.glyphs[i]
            if (g.x < leftBound && g.xEnd < page.widthPt * 0.11f) candidates.add(i to g)
        }
        if (candidates.size < 8) return emptyList()
        val sorted = candidates.sortedWith(compareBy<Pair<Int, GlyphPosition>> { it.second.baselineY }.thenBy { it.second.x })
        val groups = mutableListOf<MutableList<Pair<Int, GlyphPosition>>>()
        for (item in sorted) {
            val last = groups.lastOrNull()
            if (last == null || abs(item.second.baselineY - last.first().second.baselineY) > 4f) {
                groups.add(mutableListOf(item))
            } else {
                last.add(item)
            }
        }
        return groups.mapNotNull { group ->
            val txt = group.sortedBy { it.second.x }.joinToString("") { it.second.unicode }.trim()
            if (NUMERIC_LINE_NO_REGEX.matches(txt)) group.map { it.first } else null
        }
    }

    private data class SmallPageSegment(
        val x0: Float,
        val y0: Float,
        val y1: Float,
        val text: String,
        val glyphIndices: List<Int>
    )

    private class SegmentCluster(
        val x0: Float,
        val y0: Float,
        var y1: Float,
        val segments: MutableList<SmallPageSegment>
    )

    /**
     * Strips column-local publisher copyright blocks and ACM self-citation boxes on page 1
     * without grouping across the central gutter into adjacent body prose.
     */
    private fun stripFirstPagePublisherBlocks(
        page: ProbedPage,
        keep: BooleanArray,
        bodyFontSize: Float
    ): Int {
        val maxFootnoteFont = bodyFontSize * 0.91f
        val minY = page.heightPt * 0.30f
        val candidates = mutableListOf<Pair<Int, GlyphPosition>>()
        for (i in page.glyphs.indices) {
            if (!keep[i]) continue
            val g = page.glyphs[i]
            if (abs(g.rotationDeg) >= 35f || g.unicode.isEmpty()) continue
            if (g.y + g.height * 0.5f >= minY) candidates.add(i to g)
        }
        if (candidates.isEmpty()) return 0

        val byBaseline = candidates.sortedWith(compareBy<Pair<Int, GlyphPosition>> { it.second.baselineY }.thenBy { it.second.x })
        val rows = mutableListOf<MutableList<Pair<Int, GlyphPosition>>>()
        for (item in byBaseline) {
            var placed = false
            for (rIdx in rows.lastIndex downTo maxOf(0, rows.lastIndex - 3)) {
                val ref = rows[rIdx].first().second
                val tol = maxOf(2.8f, minOf(24f, ref.fontSizePt, item.second.fontSizePt) * 0.45f)
                if (abs(item.second.baselineY - ref.baselineY) <= tol) {
                    rows[rIdx].add(item)
                    placed = true
                    break
                }
            }
            if (!placed) rows.add(mutableListOf(item))
        }

        val smallSegments = mutableListOf<SmallPageSegment>()
        for (row in rows) {
            val ordered = row.sortedBy { it.second.x }
            val current = mutableListOf<Pair<Int, GlyphPosition>>()
            fun flushSegment() {
                if (current.isEmpty()) return
                val nonBlank = current.filter { it.second.unicode.isNotBlank() }
                if (nonBlank.isNotEmpty()) {
                    val avgFont = nonBlank.map { it.second.fontSizePt }.average().toFloat()
                    val text = buildSimpleText(current.map { it.second }).trim()
                    if (text.isNotEmpty() && avgFont <= maxFootnoteFont) {
                        smallSegments.add(
                            SmallPageSegment(
                                x0 = current.minOf { it.second.x },
                                y0 = current.minOf { it.second.y },
                                y1 = current.maxOf { it.second.yEnd },
                                text = text,
                                glyphIndices = current.map { it.first }
                            )
                        )
                    }
                }
                current.clear()
            }
            for (item in ordered) {
                if (current.isNotEmpty() && item.second.x - current.last().second.xEnd > 11.0f) {
                    flushSegment()
                }
                current.add(item)
            }
            flushSegment()
        }
        if (smallSegments.isEmpty()) return 0

        val clusters = mutableListOf<SegmentCluster>()
        val maxColDrift = page.widthPt * 0.14f
        val maxVertGap = bodyFontSize * 1.55f
        for (seg in smallSegments.sortedWith(compareBy<SmallPageSegment> { it.y0 }.thenBy { it.x0 })) {
            val target = clusters.lastOrNull { c ->
                abs(seg.x0 - c.x0) <= maxColDrift && seg.y0 - c.y1 <= maxVertGap
            }
            if (target != null) {
                target.segments.add(seg)
                target.y1 = maxOf(target.y1, seg.y1)
            } else {
                clusters.add(SegmentCluster(seg.x0, seg.y0, seg.y1, mutableListOf(seg)))
            }
        }

        var strippedLines = 0
        for (cluster in clusters) {
            val combined = cluster.segments.joinToString(" ") { it.text }.lowercase().trim()
            val isAcmSelfCitation = combined.startsWith("acm reference format:") || combined.startsWith("acm reference format ")
            val isBottomCopyright = cluster.y0 >= page.heightPt * 0.72f && hasCopyrightMarkers(combined)
            if (isAcmSelfCitation || isBottomCopyright) {
                for (seg in cluster.segments) {
                    for (idx in seg.glyphIndices) keep[idx] = false
                    strippedLines++
                }
            }
        }
        return strippedLines
    }

    private fun isCopyrightBoilerplate(
        trimmed: String,
        page: ProbedPage,
        indices: List<Int>,
        bodyFontSize: Float
    ): Boolean {
        val avgFont = indices.map { page.glyphs[it].fontSizePt }.average().toFloat()
        if (avgFont > bodyFontSize * 0.92f) return false
        return hasCopyrightMarkers(trimmed.lowercase())
    }

    private fun hasCopyrightMarkers(lower: String): Boolean {
        return lower.contains("permission to make digital") ||
            lower.contains("acm isbn") ||
            lower.contains("all rights reserved") ||
            lower.contains("creativecommons.org") ||
            lower.contains("creative commons") ||
            lower.contains("personal or classroom use") ||
            lower.contains("digital object identifier") ||
            lower.contains("copyright held by") ||
            lower.startsWith("\u00a9 20") ||
            lower.startsWith("\u00a9 19") ||
            lower.contains(" \u00a9 20") ||
            lower.contains(" \u00a9 19") ||
            (lower.contains("ieee access") && lower.contains("volume")) ||
            lower.contains("https://doi.org/10.")
    }

    private fun normalizeTemplate(text: String): String {
        return text.lowercase()
            .replace(Regex("\\d+"), "#")
            // Front matter often numbers pages with roman numerals ("ii", "iii") in the same running footer
            .replace(TRAILING_ROMAN_PAGE_REGEX, "#")
            .replace(LEADING_ROMAN_PAGE_REGEX, "#")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    private fun buildSimpleText(glyphs: List<GlyphPosition>): String {
        val sb = StringBuilder()
        var prev: GlyphPosition? = null
        for (g in glyphs) {
            if (prev != null && GlyphSpacing.shouldInsertSpace(prev, g)) sb.append(' ')
            sb.append(g.unicode)
            prev = g
        }
        return sb.toString()
    }

    companion object {
        private const val FONT_SAMPLE_PAGES = 6
        private val PAGE_NUMBER_REGEX = Regex("^(?:\\d{1,4}|[ivxlcdmIVXLCDM]{1,6}|[pP]\\.?\\s*\\d{1,4}|-\\s*\\d{1,4}\\s*-)$")
        private val NUMERIC_LINE_NO_REGEX = Regex("^\\d{1,4}$")
        private val TRAILING_ROMAN_PAGE_REGEX = Regex("(?<=\\s)[ivxlcdm]{1,7}\\s*$")
        private val LEADING_ROMAN_PAGE_REGEX = Regex("^\\s*[ivxlcdm]{1,7}(?=\\s)")
    }
}
