package io.github.gap19.demic.core.pipeline

import io.github.gap19.demic.core.model.GlyphSpacing
import io.github.gap19.demic.core.model.GraphicKind
import io.github.gap19.demic.core.model.GraphicRegion
import io.github.gap19.demic.core.model.NormalizedRect
import io.github.gap19.demic.core.model.ProbedPage
import kotlin.math.abs

data class DetectedVisualElement(
    val isTable: Boolean,
    val label: String,
    val caption: String,
    val cropRect: NormalizedRect,
    val anchorLineIndex: Int,
    val consumedLineIndices: Set<Int>,
    val structuredHeaders: List<String> = emptyList(),
    val structuredRows: List<List<String>> = emptyList()
)

class FigureAndTableDetector {

    fun detectOnPage(
        page: ProbedPage,
        layout: PageColumnLayout
    ): List<DetectedVisualElement> {
        val lines = layout.orderedLines
        if (lines.isEmpty() && page.graphics.isEmpty()) return emptyList()

        val clusters = clusterGraphics(page)
        val usedClusters = mutableSetOf<Int>()
        val results = mutableListOf<DetectedVisualElement>()
        val consumedGlobal = mutableSetOf<Int>()

        // 1. Locate figure and table captions and pair with visual/tabular regions
        for (i in lines.indices) {
            if (i in consumedGlobal) continue
            val line = lines[i]
            val figMatch = FIGURE_CAPTION_REGEX.find(line.text.trim())
            val tblMatch = TABLE_CAPTION_REGEX.find(line.text.trim())
            if (figMatch == null && tblMatch == null) continue

            // Guard against body prose mentioning "Figure 1 shows..." unless caption is short or followed by punctuation
            if (!looksLikeTrueCaption(line, lines, i)) continue

            val captionIndices = collectCaptionLines(lines, i, consumedGlobal)
            val captionText = captionIndices.joinToString(" ") { lines[it].text.trim() }
                .replace(Regex("\\s+"), " ")
            val capRect = boundingRectOfLines(lines, captionIndices, page.widthPt, page.heightPt)

            if (figMatch != null) {
                val label = figMatch.groupValues[1].trim()
                val matchedIndices = findMatchingClustersForCaption(clusters, usedClusters, capRect)
                if (matchedIndices.isNotEmpty()) {
                    usedClusters.addAll(matchedIndices)
                    val combinedRect = matchedIndices
                        .map { clusters[it] }
                        .reduce { acc, rect -> acc.union(rect) }
                    val expandedCrop = combinedRect.expand(0.015f, 0.012f)
                    val absorbed = findLinesInsideRect(lines, expandedCrop, page.widthPt, page.heightPt, captionIndices)
                    val consumed = captionIndices.toSet() + absorbed
                    consumedGlobal.addAll(consumed)
                    results.add(
                        DetectedVisualElement(
                            isTable = false,
                            label = label,
                            caption = captionText,
                            cropRect = expandedCrop,
                            anchorLineIndex = i,
                            consumedLineIndices = consumed
                        )
                    )
                }
            } else if (tblMatch != null) {
                val label = tblMatch.groupValues[1].trim()
                val tableExtraction = extractTableRegion(page, lines, captionIndices, capRect, consumedGlobal)
                if (tableExtraction != null) {
                    val consumed = captionIndices.toSet() + tableExtraction.bodyLineIndices
                    consumedGlobal.addAll(consumed)
                    results.add(
                        DetectedVisualElement(
                            isTable = true,
                            label = label,
                            caption = captionText,
                            cropRect = tableExtraction.cropRect.expand(0.012f, 0.010f),
                            anchorLineIndex = i,
                            consumedLineIndices = consumed,
                            structuredHeaders = tableExtraction.headers,
                            structuredRows = tableExtraction.rows
                        )
                    )
                }
            }
        }

        // 2. Include large uncaptioned graphic regions (for example standalone architectural figures)
        for (cIdx in clusters.indices) {
            if (cIdx in usedClusters) continue
            val rect = clusters[cIdx]
            if (rect.width >= 0.36f && rect.height >= 0.15f && rect.height <= 0.72f) {
                val absorbed = findLinesInsideRect(lines, rect.expand(0.01f, 0.01f), page.widthPt, page.heightPt, emptyList())
                val anchorIdx = lines.indexOfFirst { it.y0 / page.heightPt >= rect.y0 }.let { if (it == -1) lines.size else it }
                consumedGlobal.addAll(absorbed)
                results.add(
                    DetectedVisualElement(
                        isTable = false,
                        label = "Fig. p.${page.pageIndex + 1}",
                        caption = "",
                        cropRect = rect.expand(0.012f, 0.010f),
                        anchorLineIndex = anchorIdx,
                        consumedLineIndices = absorbed
                    )
                )
            }
        }

        return results.sortedBy { it.anchorLineIndex }
    }

    private fun clusterGraphics(page: ProbedPage): List<NormalizedRect> {
        val rawRects = page.graphics.mapNotNull { g ->
            if (g.kind == GraphicKind.HORIZONTAL_RULE || g.kind == GraphicKind.VERTICAL_RULE) return@mapNotNull null
            val nr = NormalizedRect(
                x0 = (g.x0 / page.widthPt).coerceIn(0f, 1f),
                y0 = (g.y0 / page.heightPt).coerceIn(0f, 1f),
                x1 = (g.x1 / page.widthPt).coerceIn(0f, 1f),
                y1 = (g.y1 / page.heightPt).coerceIn(0f, 1f)
            )
            // Ignore full-page background frames or tiny decorative specks
            if (nr.width > 0.90f && nr.height > 0.86f) return@mapNotNull null
            if (nr.width < 0.012f && nr.height < 0.012f) return@mapNotNull null
            if (nr.y1 < 0.055f || nr.y0 > 0.945f) return@mapNotNull null
            nr
        }.toMutableList()

        if (rawRects.isEmpty()) return emptyList()

        // Agglomerative spatial clustering
        var merged = true
        while (merged) {
            merged = false
            outer@ for (i in rawRects.indices) {
                for (j in (i + 1) until rawRects.size) {
                    if (rawRects[i].intersects(rawRects[j], pad = 0.025f)) {
                        rawRects[i] = rawRects[i].union(rawRects[j])
                        rawRects.removeAt(j)
                        merged = true
                        break@outer
                    }
                }
            }
        }

        return rawRects.filter { it.width >= 0.14f && it.height >= 0.045f && !(it.width > 0.90f && it.height > 0.85f) }
    }

    private fun findMatchingClustersForCaption(
        clusters: List<NormalizedRect>,
        used: Set<Int>,
        capRect: NormalizedRect
    ): List<Int> {
        var primaryIdx: Int? = null
        var bestDist = Float.MAX_VALUE
        for (i in clusters.indices) {
            if (i in used) continue
            val c = clusters[i]
            val horizOverlap = minOf(c.x1, capRect.x1) - maxOf(c.x0, capRect.x0)
            if (horizOverlap <= -0.06f) continue
            val distAbove = (capRect.y0 - c.y1).coerceAtLeast(0f)
            val distBelow = (c.y0 - capRect.y1).coerceAtLeast(0f)
            val overlapsVert = c.y0 <= capRect.y1 && c.y1 >= capRect.y0
            val vDist = if (overlapsVert) 0f else minOf(distAbove, distBelow)
            if (vDist <= 0.16f && vDist < bestDist) {
                bestDist = vDist
                primaryIdx = i
            }
        }
        val anchor = primaryIdx ?: return emptyList()
        val primaryRect = clusters[anchor]
        val isAboveCaption = primaryRect.centerY <= capRect.centerY
        val matches = mutableListOf(anchor)

        for (i in clusters.indices) {
            if (i == anchor || i in used) continue
            val c = clusters[i]
            val sameSide = if (isAboveCaption) c.y0 < capRect.y0 + 0.02f else c.y1 > capRect.y1 - 0.02f
            if (!sameSide) continue
            val vDistToCaption = if (isAboveCaption) {
                (capRect.y0 - c.y1).coerceAtLeast(0f)
            } else {
                (c.y0 - capRect.y1).coerceAtLeast(0f)
            }
            val overlapsPrimaryVert = c.y0 <= primaryRect.y1 + 0.04f && c.y1 >= primaryRect.y0 - 0.04f
            val horizontalBandWidth = maxOf(capRect.width, primaryRect.width)
            val inColumnSpan = if (horizontalBandWidth > 0.52f || capRect.centerX in 0.38f..0.62f) {
                true
            } else {
                val leftCol = capRect.centerX < 0.5f
                if (leftCol) c.x1 <= 0.54f else c.x0 >= 0.46f
            }
            if (inColumnSpan && (vDistToCaption <= 0.18f || overlapsPrimaryVert)) {
                matches.add(i)
            }
        }
        return matches
    }

    private data class TableRegionResult(
        val cropRect: NormalizedRect,
        val bodyLineIndices: Set<Int>,
        val headers: List<String>,
        val rows: List<List<String>>
    )

    private fun extractTableRegion(
        page: ProbedPage,
        lines: List<TextLineSegment>,
        captionIndices: List<Int>,
        capRect: NormalizedRect,
        consumedGlobal: Set<Int>
    ): TableRegionResult? {
        val hRules = page.graphics
            .filter { it.kind == GraphicKind.HORIZONTAL_RULE && it.width >= page.widthPt * 0.22f }
            .map {
                NormalizedRect(
                    x0 = (it.x0 / page.widthPt).coerceIn(0f, 1f),
                    y0 = (it.y0 / page.heightPt).coerceIn(0f, 1f),
                    x1 = (it.x1 / page.widthPt).coerceIn(0f, 1f),
                    y1 = (it.y1 / page.heightPt).coerceIn(0f, 1f)
                )
            }
            .sortedBy { it.y0 }

        // Look for horizontal booktabs/grid rules directly below the table caption
        val belowRules = hRules.filter { r ->
            r.y0 >= capRect.y1 - 0.015f &&
                r.y0 <= capRect.y1 + 0.55f &&
                minOf(r.x1, capRect.x1 + 0.25f) >= maxOf(r.x0, capRect.x0 - 0.25f)
        }

        val regionRect: NormalizedRect? = if (belowRules.size >= 2) {
            val topRule = belowRules.first()
            var bottomRule = belowRules.first()
            for (r in belowRules.drop(1)) {
                if (r.y0 - bottomRule.y1 <= 0.32f) {
                    bottomRule = r
                } else {
                    break
                }
            }
            if (bottomRule.y1 - topRule.y0 >= 0.03f) {
                NormalizedRect(
                    x0 = minOf(topRule.x0, bottomRule.x0),
                    y0 = topRule.y0,
                    x1 = maxOf(topRule.x1, bottomRule.x1),
                    y1 = bottomRule.y1
                )
            } else null
        } else {
            // Check rules above caption (when table caption sits underneath table)
            val aboveRules = hRules.filter { r ->
                r.y1 <= capRect.y0 + 0.015f &&
                    r.y1 >= capRect.y0 - 0.55f &&
                    minOf(r.x1, capRect.x1 + 0.25f) >= maxOf(r.x0, capRect.x0 - 0.25f)
            }
            if (aboveRules.size >= 2) {
                val topR = aboveRules.first()
                val botR = aboveRules.last()
                if (botR.y1 - topR.y0 >= 0.03f) {
                    NormalizedRect(
                        x0 = minOf(topR.x0, botR.x0),
                        y0 = topR.y0,
                        x1 = maxOf(topR.x1, botR.x1),
                        y1 = botR.y1
                    )
                } else null
            } else null
        }

        if (regionRect == null) return null

        val bodyLineIndices = findLinesInsideRect(
            lines = lines,
            rect = regionRect.expand(0.01f, 0.008f),
            pageW = page.widthPt,
            pageH = page.heightPt,
            exclude = captionIndices
        ).filter { it !in consumedGlobal }.toSet()

        if (bodyLineIndices.isEmpty()) return null

        val parsed = tryBuildStructuredTable(lines, bodyLineIndices)
        return TableRegionResult(
            cropRect = regionRect,
            bodyLineIndices = bodyLineIndices,
            headers = parsed?.first.orEmpty(),
            rows = parsed?.second.orEmpty()
        )
    }

    private fun tryBuildStructuredTable(
        lines: List<TextLineSegment>,
        bodyIndices: Set<Int>
    ): Pair<List<String>, List<List<String>>>? {
        val bodyLines = bodyIndices.map { lines[it] }.sortedBy { it.baselineY }
        if (bodyLines.size < 2) return null

        // Group lines on the same visual row and split cells by wide horizontal glyph gaps
        val visualRows = mutableListOf<List<Pair<Float, String>>>()
        var currentRow = mutableListOf<TextLineSegment>()

        fun flushRow() {
            if (currentRow.isEmpty()) return
            val allGlyphs = currentRow.flatMap { it.glyphs }.sortedBy { it.x }
            val cells = mutableListOf<Pair<Float, String>>()
            val cellGlyphs = mutableListOf<io.github.gap19.demic.core.model.GlyphPosition>()
            for (g in allGlyphs) {
                if (cellGlyphs.isNotEmpty()) {
                    val prev = cellGlyphs.last()
                    val gap = g.x - prev.xEnd
                    if (gap > maxOf(9.5f, prev.fontSizePt * 1.15f)) {
                        val txt = joinCellGlyphs(cellGlyphs)
                        if (txt.isNotEmpty()) cells.add(cellGlyphs.first().x to txt)
                        cellGlyphs.clear()
                    }
                }
                cellGlyphs.add(g)
            }
            if (cellGlyphs.isNotEmpty()) {
                val txt = joinCellGlyphs(cellGlyphs)
                if (txt.isNotEmpty()) cells.add(cellGlyphs.first().x to txt)
            }
            if (cells.isNotEmpty()) visualRows.add(cells)
            currentRow.clear()
        }

        for (line in bodyLines) {
            if (currentRow.isNotEmpty() && abs(line.baselineY - currentRow.first().baselineY) > maxOf(4f, line.medianFontSize * 0.5f)) {
                flushRow()
            }
            currentRow.add(line)
        }
        flushRow()

        val multiCellRows = visualRows.filter { it.size >= 2 }
        if (multiCellRows.size < 2) return null

        val colCount = multiCellRows.groupingBy { it.size }.eachCount().maxByOrNull { it.value }?.key ?: return null
        if (colCount !in 2..7) return null

        // Compute anchor X positions from rows matching colCount
        val exactRows = visualRows.filter { it.size == colCount }
        if (exactRows.size < 2) return null

        val colCenters = (0 until colCount).map { c ->
            exactRows.map { it[c].first }.sorted().let { it[it.size / 2] }
        }

        val normalizedMatrix = visualRows.map { row ->
            val arr = Array(colCount) { "" }
            for ((x, text) in row) {
                val nearest = colCenters.indices.minByOrNull { abs(colCenters[it] - x) } ?: 0
                arr[nearest] = if (arr[nearest].isEmpty()) text else "${arr[nearest]} $text"
            }
            arr.toList()
        }

        val header = normalizedMatrix.first()
        val dataRows = normalizedMatrix.drop(1).filter { row -> row.any { it.isNotBlank() } }
        if (dataRows.isEmpty()) return null
        return header to dataRows
    }

    private fun joinCellGlyphs(glyphs: List<io.github.gap19.demic.core.model.GlyphPosition>): String {
        val sb = StringBuilder()
        var prev: io.github.gap19.demic.core.model.GlyphPosition? = null
        for (g in glyphs) {
            if (prev != null && GlyphSpacing.shouldInsertSpace(prev, g)) {
                sb.append(' ')
            }
            sb.append(g.unicode)
            prev = g
        }
        return sb.toString().trim()
    }

    private fun looksLikeTrueCaption(line: TextLineSegment, lines: List<TextLineSegment>, index: Int): Boolean {
        val t = line.text.trim()
        if (t.matches(Regex("^(?:Figure|Fig\\.|Figura|Gr[aá]fico|Quadro|Table|Tabela)\\s+\\d+[a-zA-Z]?\\s*[:.\\u2013\\u2014].*"))) {
            return true
        }
        if (line.boldRatio >= 0.25f) return true
        if (index == 0) return true
        val prev = lines[index - 1]
        val gap = line.y0 - prev.y1
        return gap > line.medianFontSize * 0.9f || prev.columnIndex != line.columnIndex
    }

    private fun collectCaptionLines(
        lines: List<TextLineSegment>,
        startIndex: Int,
        consumedGlobal: Set<Int>
    ): List<Int> {
        val out = mutableListOf(startIndex)
        val start = lines[startIndex]
        var idx = startIndex + 1
        while (idx < lines.size && out.size < 6) {
            if (idx in consumedGlobal) break
            val prev = lines[idx - 1]
            val cur = lines[idx]
            if (cur.columnIndex != start.columnIndex) break
            val gap = cur.y0 - prev.y1
            val fontSimilar = abs(cur.medianFontSize - start.medianFontSize) <= 1.5f
            if (gap <= start.medianFontSize * 1.15f && fontSimilar && !FIGURE_CAPTION_REGEX.containsMatchIn(cur.text) && !TABLE_CAPTION_REGEX.containsMatchIn(cur.text)) {
                out.add(idx)
                idx++
            } else {
                break
            }
        }
        return out
    }

    private fun boundingRectOfLines(
        lines: List<TextLineSegment>,
        indices: List<Int>,
        pageW: Float,
        pageH: Float
    ): NormalizedRect {
        val x0 = indices.minOf { lines[it].x0 } / pageW
        val y0 = indices.minOf { lines[it].y0 } / pageH
        val x1 = indices.maxOf { lines[it].x1 } / pageW
        val y1 = indices.maxOf { lines[it].y1 } / pageH
        return NormalizedRect(x0, y0, x1, y1).clamped()
    }

    private fun findLinesInsideRect(
        lines: List<TextLineSegment>,
        rect: NormalizedRect,
        pageW: Float,
        pageH: Float,
        exclude: List<Int>
    ): Set<Int> {
        val excluded = exclude.toSet()
        val inside = mutableSetOf<Int>()
        for (i in lines.indices) {
            if (i in excluded) continue
            val l = lines[i]
            val cx = l.centerX / pageW
            val cy = l.centerY / pageH
            if (cx in rect.x0..rect.x1 && cy in rect.y0..rect.y1) {
                inside.add(i)
            }
        }
        return inside
    }

    companion object {
        private val FIGURE_CAPTION_REGEX = Regex("^((?:Figures?|Figs?\\.|Figuras?|Gr[aá]ficos?|Quadros?|Algorithms?|Algoritmos?)\\s*\\d+[a-zA-Z]?)\\b")
        private val TABLE_CAPTION_REGEX = Regex("^((?:Table|Tabela)\\s*\\d+[a-zA-Z]?)\\b")
    }
}
