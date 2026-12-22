package io.github.gap19.demic.core.pipeline

import io.github.gap19.demic.core.model.GlyphPosition
import io.github.gap19.demic.core.model.ProbedPage
import kotlin.math.abs

data class StrippedPagesResult(
    val pages: List<ProbedPage>,
    val strippedLineCount: Int
)

class BoilerplateStripper {

    private data class MarginLine(
        val pageIndex: Int,
        val isTop: Boolean,
        val normalizedTemplate: String,
        val rawText: String,
        val glyphIndices: List<Int>
    )

    fun strip(pages: List<ProbedPage>): StrippedPagesResult {
        if (pages.isEmpty()) return StrippedPagesResult(pages, 0)

        val bodyFontSize = estimateBodyFontSize(pages)
        val topTemplates = mutableMapOf<String, MutableSet<Int>>()
        val bottomTemplates = mutableMapOf<String, MutableSet<Int>>()
        val pageMarginLines = mutableMapOf<Int, List<MarginLine>>()

        val preCleaned = pages.map { page ->
            val keep = BooleanArray(page.glyphs.size) { true }
            var removedOnPage = 0

            // Strip rotated lateral margin stamps (e.g. arXiv timestamps or venue marks)
            for (i in page.glyphs.indices) {
                val g = page.glyphs[i]
                val inLateralMargin = g.x < page.widthPt * 0.085f || g.x > page.widthPt * 0.915f
                if (inLateralMargin && abs(g.rotationDeg) >= 45f) {
                    keep[i] = false
                    removedOnPage++
                }
            }

            // Strip narrow peer-review margin line numbers
            val marginLines = groupMarginLines(page, keep)
            pageMarginLines[page.pageIndex] = marginLines

            for (ml in marginLines) {
                if (ml.normalizedTemplate.isNotBlank()) {
                    val map = if (ml.isTop) topTemplates else bottomTemplates
                    map.getOrPut(ml.normalizedTemplate) { mutableSetOf() }.add(page.pageIndex)
                }
            }

            Triple(page, keep, removedOnPage)
        }

        val minPagesForRunning = when {
            pages.size >= 6 -> 3
            pages.size >= 2 -> 2
            else -> Int.MAX_VALUE
        }

        val repeatedTop = topTemplates.filterValues { it.size >= minPagesForRunning }.keys
        val repeatedBottom = bottomTemplates.filterValues { it.size >= minPagesForRunning }.keys

        var totalStrippedLines = 0
        val resultPages = preCleaned.map { (page, keep, preRemoved) ->
            if (preRemoved > 0) totalStrippedLines++

            // Strip repeated running headers/footers and standalone page numbers
            val marginLines = pageMarginLines[page.pageIndex].orEmpty()
            for (ml in marginLines) {
                val trimmed = ml.rawText.trim()
                val isRepeated = if (ml.isTop) ml.normalizedTemplate in repeatedTop else ml.normalizedTemplate in repeatedBottom
                val isStandalonePageNumber = PAGE_NUMBER_REGEX.matches(trimmed)
                val isFirstPageCopyright = page.pageIndex == 0 && !ml.isTop && isCopyrightBoilerplate(trimmed, page, ml.glyphIndices, bodyFontSize)

                if (isRepeated || isStandalonePageNumber || isFirstPageCopyright) {
                    for (idx in ml.glyphIndices) {
                        keep[idx] = false
                    }
                    totalStrippedLines++
                }
            }

            // Strip peer-review margin line numbers along left edge
            val leftEdgeLines = groupLeftEdgeNumbers(page, keep)
            if (leftEdgeLines.size >= 8) {
                for (indices in leftEdgeLines) {
                    for (idx in indices) keep[idx] = false
                    totalStrippedLines++
                }
            }

            val filteredGlyphs = page.glyphs.filterIndexed { index, _ -> keep[index] }
            page.copy(glyphs = filteredGlyphs)
        }

        return StrippedPagesResult(resultPages, totalStrippedLines)
    }

    private fun groupMarginLines(page: ProbedPage, keep: BooleanArray): List<MarginLine> {
        val topThreshold = page.heightPt * 0.088f
        val bottomThreshold = page.heightPt * 0.912f
        val firstPageBottomThreshold = page.heightPt * 0.855f

        val candidates = mutableListOf<Pair<Int, GlyphPosition>>()
        for (i in page.glyphs.indices) {
            if (!keep[i]) continue
            val g = page.glyphs[i]
            val yCenter = g.y + g.height * 0.5f
            val inTop = yCenter < topThreshold
            val inBottom = yCenter > bottomThreshold || (page.pageIndex == 0 && yCenter > firstPageBottomThreshold)
            if (inTop || inBottom) {
                candidates.add(i to g)
            }
        }
        if (candidates.isEmpty()) return emptyList()

        val sorted = candidates.sortedWith(compareBy<Pair<Int, GlyphPosition>> { it.second.baselineY }.thenBy { it.second.x })
        val lines = mutableListOf<MutableList<Pair<Int, GlyphPosition>>>()
        for (item in sorted) {
            val g = item.second
            val last = lines.lastOrNull()
            if (last == null) {
                lines.add(mutableListOf(item))
            } else {
                val refY = last.first().second.baselineY
                val tol = maxOf(3.0f, last.first().second.fontSizePt * 0.45f)
                if (abs(g.baselineY - refY) <= tol) {
                    last.add(item)
                } else {
                    lines.add(mutableListOf(item))
                }
            }
        }

        return lines.mapNotNull { lineItems ->
            val ordered = lineItems.sortedBy { it.second.x }
            val text = buildSimpleText(ordered.map { it.second }).trim()
            if (text.isEmpty()) return@mapNotNull null
            val avgY = ordered.map { it.second.y + it.second.height * 0.5f }.average().toFloat()
            val isTop = avgY < topThreshold
            if (!isTop && avgY <= bottomThreshold && page.pageIndex > 0) return@mapNotNull null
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
            if (g.x < leftBound && g.xEnd < page.widthPt * 0.11f) {
                candidates.add(i to g)
            }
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

    private fun isCopyrightBoilerplate(
        trimmed: String,
        page: ProbedPage,
        indices: List<Int>,
        bodyFontSize: Float
    ): Boolean {
        val avgFont = indices.map { page.glyphs[it].fontSizePt }.average().toFloat()
        if (avgFont > bodyFontSize * 0.92f) return false
        val lower = trimmed.lowercase()
        return lower.contains("permission to make digital") ||
            lower.contains("acm isbn") ||
            lower.contains("all rights reserved") ||
            lower.contains("creativecommons.org") ||
            lower.contains("creative commons") ||
            lower.contains("personal or classroom use") ||
            lower.contains("digital object identifier") ||
            lower.startsWith("© 20") ||
            lower.startsWith("© 19") ||
            lower.contains("ieee access") && lower.contains("volume") ||
            lower.contains("https://doi.org/10.")
    }

    private fun normalizeTemplate(text: String): String {
        return text.lowercase()
            .replace(Regex("\\d+"), "#")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    private fun buildSimpleText(glyphs: List<GlyphPosition>): String {
        val sb = StringBuilder()
        var prev: GlyphPosition? = null
        for (g in glyphs) {
            if (prev != null) {
                val gap = g.x - prev.xEnd
                if (gap > maxOf(1.5f, prev.fontSizePt * 0.22f) && !sb.endsWith(" ") && g.unicode != " ") {
                    sb.append(' ')
                }
            }
            sb.append(g.unicode)
            prev = g
        }
        return sb.toString()
    }

    private fun estimateBodyFontSize(pages: List<ProbedPage>): Float {
        val counts = mutableMapOf<Int, Int>()
        for (page in pages.take(6)) {
            for (g in page.glyphs) {
                if (g.unicode.isNotBlank() && g.fontSizePt in 6f..22f) {
                    val bucket = (g.fontSizePt * 2f).toInt()
                    counts[bucket] = (counts[bucket] ?: 0) + 1
                }
            }
        }
        val mode = counts.maxByOrNull { it.value }?.key ?: 20
        return mode / 2f
    }

    companion object {
        private val PAGE_NUMBER_REGEX = Regex("^(?:\\d{1,4}|[ivxlcdmIVXLCDM]{1,6}|[pP]\\.?\\s*\\d{1,4}|-\\s*\\d{1,4}\\s*-)$")
        private val NUMERIC_LINE_NO_REGEX = Regex("^\\d{1,4}$")
    }
}
