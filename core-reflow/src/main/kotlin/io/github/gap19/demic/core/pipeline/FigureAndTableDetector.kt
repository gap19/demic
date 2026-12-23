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
        val hRules = coalesceHorizontalRules(page, lines)
        val vRules = coalesceVerticalRules(page)
        val usedClusters = mutableSetOf<Int>()
        val usedHRules = mutableSetOf<Int>()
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
                val availableRules = hRules.filterIndexed { idx, _ -> idx !in usedHRules }
                val tableExtraction = extractTableRegion(page, lines, captionIndices, capRect, consumedGlobal, availableRules, vRules)
                if (tableExtraction != null) {
                    val expandedCrop = tableExtraction.cropRect.expand(0.012f, 0.010f)
                    for (cIdx in clusters.indices) {
                        if (clusters[cIdx].intersects(expandedCrop, pad = 0.008f)) usedClusters.add(cIdx)
                    }
                    for (rIdx in hRules.indices) {
                        if (hRules[rIdx].intersects(expandedCrop, pad = 0.006f)) usedHRules.add(rIdx)
                    }
                    val consumed = captionIndices.toSet() + tableExtraction.bodyLineIndices
                    consumedGlobal.addAll(consumed)
                    results.add(
                        DetectedVisualElement(
                            isTable = true,
                            label = label,
                            caption = captionText,
                            cropRect = expandedCrop,
                            anchorLineIndex = i,
                            consumedLineIndices = consumed,
                            structuredHeaders = tableExtraction.headers,
                            structuredRows = tableExtraction.rows
                        )
                    )
                }
            }
        }

        // 1.5. Detect uncaptioned ruled grid tables (multi-page continuation tables & appendix tables)
        val uncaptionedTables = detectUncaptionedRuledTables(page, lines, hRules, vRules, usedHRules, consumedGlobal)
        for (tbl in uncaptionedTables) {
            val expandedCrop = tbl.cropRect.expand(0.012f, 0.010f)
            for (cIdx in clusters.indices) {
                if (clusters[cIdx].intersects(expandedCrop, pad = 0.008f)) usedClusters.add(cIdx)
            }
            consumedGlobal.addAll(tbl.bodyLineIndices)
            val anchorIdx = tbl.bodyLineIndices.minOrNull()
                ?: lines.indexOfFirst { it.y0 / page.heightPt >= tbl.cropRect.y0 }.let { if (it == -1) lines.size else it }
            results.add(
                DetectedVisualElement(
                    isTable = true,
                    label = "Table p.${page.pageIndex + 1}",
                    caption = "",
                    cropRect = expandedCrop,
                    anchorLineIndex = anchorIdx,
                    consumedLineIndices = tbl.bodyLineIndices,
                    structuredHeaders = tbl.headers,
                    structuredRows = tbl.rows
                )
            )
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

    private fun coalesceHorizontalRules(page: ProbedPage, lines: List<TextLineSegment>): List<NormalizedRect> {
        val raw = page.graphics
            .filter { isHorizontalStroke(it) }
            .sortedWith(compareBy<GraphicRegion> { (it.y0 + it.y1) * 0.5f }.thenBy { it.x0 })
        if (raw.isEmpty()) return emptyList()

        val rows = mutableListOf<MutableList<GraphicRegion>>()
        for (g in raw) {
            val cy = (g.y0 + g.y1) * 0.5f
            val last = rows.lastOrNull()
            if (last != null && abs(cy - ((last.first().y0 + last.first().y1) * 0.5f)) <= 2.2f) {
                last.add(g)
            } else {
                rows.add(mutableListOf(g))
            }
        }

        val minLineY0 = if (lines.isNotEmpty()) lines.minOf { it.y0 / page.heightPt } else 0f
        val maxLineY1 = if (lines.isNotEmpty()) lines.maxOf { it.y1 / page.heightPt } else 1f
        val minWidthPt = page.widthPt * 0.22f
        val coalesced = mutableListOf<NormalizedRect>()

        for (row in rows) {
            val ordered = row.sortedBy { it.x0 }
            var curX0 = ordered[0].x0
            var curX1 = ordered[0].x1
            var curY0 = ordered[0].y0
            var curY1 = ordered[0].y1
            fun emitIfWide() {
                if (curX1 - curX0 >= minWidthPt) {
                    val nr = NormalizedRect(
                        x0 = (curX0 / page.widthPt).coerceIn(0f, 1f),
                        y0 = (curY0 / page.heightPt).coerceIn(0f, 1f),
                        x1 = (curX1 / page.widthPt).coerceIn(0f, 1f),
                        y1 = (curY1 / page.heightPt).coerceIn(0f, 1f)
                    )
                    val isHeaderRule = lines.isNotEmpty() && nr.y1 < minLineY0 - 0.014f && nr.y1 < 0.11f
                    val isFooterRule = lines.isNotEmpty() && nr.y0 > maxLineY1 + 0.014f && nr.y0 > 0.89f
                    if (!isHeaderRule && !isFooterRule) {
                        coalesced.add(nr)
                    }
                }
            }
            for (k in 1 until ordered.size) {
                val g = ordered[k]
                if (g.x0 <= curX1 + 4.5f) {
                    curX1 = maxOf(curX1, g.x1)
                    curY0 = minOf(curY0, g.y0)
                    curY1 = maxOf(curY1, g.y1)
                } else {
                    emitIfWide()
                    curX0 = g.x0
                    curX1 = g.x1
                    curY0 = g.y0
                    curY1 = g.y1
                }
            }
            emitIfWide()
        }
        return coalesced.sortedBy { it.y0 }
    }

    private fun coalesceVerticalRules(page: ProbedPage): List<NormalizedRect> {
        val raw = page.graphics
            .filter { isVerticalStroke(it) }
            .sortedWith(compareBy<GraphicRegion> { (it.x0 + it.x1) * 0.5f }.thenBy { it.y0 })
        if (raw.isEmpty()) return emptyList()

        val cols = mutableListOf<MutableList<GraphicRegion>>()
        for (g in raw) {
            val cx = (g.x0 + g.x1) * 0.5f
            val last = cols.lastOrNull()
            if (last != null && abs(cx - ((last.first().x0 + last.first().x1) * 0.5f)) <= 2.2f) {
                last.add(g)
            } else {
                cols.add(mutableListOf(g))
            }
        }

        val minHeightPt = page.heightPt * 0.032f
        val coalesced = mutableListOf<NormalizedRect>()
        for (col in cols) {
            val ordered = col.sortedBy { it.y0 }
            var curX0 = ordered[0].x0
            var curX1 = ordered[0].x1
            var curY0 = ordered[0].y0
            var curY1 = ordered[0].y1
            fun emitIfTall() {
                if (curY1 - curY0 >= minHeightPt) {
                    coalesced.add(
                        NormalizedRect(
                            x0 = (curX0 / page.widthPt).coerceIn(0f, 1f),
                            y0 = (curY0 / page.heightPt).coerceIn(0f, 1f),
                            x1 = (curX1 / page.widthPt).coerceIn(0f, 1f),
                            y1 = (curY1 / page.heightPt).coerceIn(0f, 1f)
                        )
                    )
                }
            }
            for (k in 1 until ordered.size) {
                val g = ordered[k]
                if (g.y0 <= curY1 + 4.5f) {
                    curY1 = maxOf(curY1, g.y1)
                    curX0 = minOf(curX0, g.x0)
                    curX1 = maxOf(curX1, g.x1)
                } else {
                    emitIfTall()
                    curX0 = g.x0
                    curX1 = g.x1
                    curY0 = g.y0
                    curY1 = g.y1
                }
            }
            emitIfTall()
        }
        return coalesced.sortedBy { it.x0 }
    }

    /**
     * Word/LibreOffice grids draw borders cell by cell, so a single-line row yields vertical
     * segments shorter than the probe's 18pt rule threshold. Thin axis-aligned vector strokes are
     * therefore also accepted as rule candidates; coalescing then rebuilds the full divider.
     */
    private fun isHorizontalStroke(g: GraphicRegion): Boolean =
        g.kind == GraphicKind.HORIZONTAL_RULE ||
            (g.kind == GraphicKind.VECTOR_CLUSTER && g.height <= 2.5f && g.width >= 4f && g.width >= g.height * 4f)

    private fun isVerticalStroke(g: GraphicRegion): Boolean =
        g.kind == GraphicKind.VERTICAL_RULE ||
            (g.kind == GraphicKind.VECTOR_CLUSTER && g.width <= 2.5f && g.height >= 4f && g.height >= g.width * 4f)

    private fun extractTableRegion(
        page: ProbedPage,
        lines: List<TextLineSegment>,
        captionIndices: List<Int>,
        capRect: NormalizedRect,
        consumedGlobal: Set<Int>,
        hRules: List<NormalizedRect>,
        vRules: List<NormalizedRect>
    ): TableRegionResult? {
        // Look for horizontal booktabs/grid rules directly below the table caption (including full-page tables)
        val belowRules = hRules.filter { r ->
            r.y0 >= capRect.y1 - 0.015f &&
                r.y0 <= 0.955f &&
                minOf(r.x1, capRect.x1 + 0.32f) >= maxOf(r.x0, capRect.x0 - 0.32f)
        }

        var matchedRules = emptyList<NormalizedRect>()
        val regionRect: NormalizedRect? = if (belowRules.size >= 2 && belowRules.first().y0 <= capRect.y1 + 0.14f) {
            val chain = mutableListOf(belowRules.first())
            val firstRule = belowRules.first()
            for (r in belowRules.drop(1)) {
                val prev = chain.last()
                val horizOverlap = minOf(r.x1, firstRule.x1) - maxOf(r.x0, firstRule.x0)
                if (r.y0 - prev.y1 <= 0.34f && horizOverlap >= minOf(r.width, firstRule.width) * 0.65f) {
                    chain.add(r)
                } else if (r.y0 - prev.y1 > 0.34f) {
                    break
                }
            }
            val topRule = chain.first()
            val bottomRule = chain.last()
            if (chain.size >= 2 && bottomRule.y1 - topRule.y0 >= 0.03f) {
                matchedRules = chain
                NormalizedRect(
                    x0 = chain.minOf { it.x0 },
                    y0 = topRule.y0,
                    x1 = chain.maxOf { it.x1 },
                    y1 = bottomRule.y1
                )
            } else null
        } else {
            // Check rules above caption (when table caption sits underneath table)
            val aboveRules = hRules.filter { r ->
                r.y1 <= capRect.y0 + 0.015f &&
                    r.y1 >= 0.045f &&
                    minOf(r.x1, capRect.x1 + 0.32f) >= maxOf(r.x0, capRect.x0 - 0.32f)
            }
            if (aboveRules.size >= 2 && capRect.y0 - aboveRules.last().y1 <= 0.14f) {
                val chain = mutableListOf(aboveRules.last())
                val lastRule = aboveRules.last()
                for (idx in aboveRules.lastIndex - 1 downTo 0) {
                    val r = aboveRules[idx]
                    val next = chain.last()
                    val horizOverlap = minOf(r.x1, lastRule.x1) - maxOf(r.x0, lastRule.x0)
                    if (next.y0 - r.y1 <= 0.34f && horizOverlap >= minOf(r.width, lastRule.width) * 0.65f) {
                        chain.add(r)
                    } else if (next.y0 - r.y1 > 0.34f) {
                        break
                    }
                }
                chain.reverse()
                val topR = chain.first()
                val botR = chain.last()
                if (chain.size >= 2 && botR.y1 - topR.y0 >= 0.03f) {
                    matchedRules = chain
                    NormalizedRect(
                        x0 = chain.minOf { it.x0 },
                        y0 = topR.y0,
                        x1 = chain.maxOf { it.x1 },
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

        val parsed = tryBuildStructuredTable(page, lines, bodyLineIndices, regionRect, matchedRules, vRules)
        return TableRegionResult(
            cropRect = regionRect,
            bodyLineIndices = bodyLineIndices,
            headers = parsed?.first.orEmpty(),
            rows = parsed?.second.orEmpty()
        )
    }

    private fun detectUncaptionedRuledTables(
        page: ProbedPage,
        lines: List<TextLineSegment>,
        hRules: List<NormalizedRect>,
        vRules: List<NormalizedRect>,
        usedHRules: MutableSet<Int>,
        consumedGlobal: Set<Int>
    ): List<TableRegionResult> {
        if (hRules.size < 3 || lines.size < 2) return emptyList()
        val available = hRules.indices.filter { it !in usedHRules && hRules[it].width >= 0.36f }
        if (available.size < 3) return emptyList()

        val found = mutableListOf<TableRegionResult>()
        val locallyUsed = mutableSetOf<Int>()
        val locallyConsumedLines = consumedGlobal.toMutableSet()

        var pos = 0
        while (pos < available.size) {
            val startIdx = available[pos]
            if (startIdx in locallyUsed) {
                pos++
                continue
            }
            val first = hRules[startIdx]
            val chainIndices = mutableListOf(startIdx)
            for (nextPos in (pos + 1) until available.size) {
                val candIdx = available[nextPos]
                if (candIdx in locallyUsed) continue
                val cand = hRules[candIdx]
                val prev = hRules[chainIndices.last()]
                val alignedEdges = abs(cand.x0 - first.x0) <= 0.045f && abs(cand.x1 - first.x1) <= 0.045f
                val horizOverlap = minOf(cand.x1, first.x1) - maxOf(cand.x0, first.x0)
                val sameBand = alignedEdges || horizOverlap >= maxOf(cand.width, first.width) * 0.82f
                if (!sameBand) continue
                if (cand.y0 - prev.y1 <= 0.32f) {
                    chainIndices.add(candIdx)
                } else {
                    break
                }
            }

            if (chainIndices.size >= 3) {
                val chain = chainIndices.map { hRules[it] }
                val regionRect = NormalizedRect(
                    x0 = chain.minOf { it.x0 },
                    y0 = chain.first().y0,
                    x1 = chain.maxOf { it.x1 },
                    y1 = chain.last().y1
                )
                if (regionRect.height >= 0.045f) {
                    val spanningVRules = vRules.count { vr ->
                        vr.centerX in (regionRect.x0 - 0.02f)..(regionRect.x1 + 0.02f) &&
                            (minOf(vr.y1, regionRect.y1) - maxOf(vr.y0, regionRect.y0)) >= regionRect.height * 0.45f
                    }
                    val bodyLineIndices = findLinesInsideRect(
                        lines = lines,
                        rect = regionRect.expand(0.01f, 0.008f),
                        pageW = page.widthPt,
                        pageH = page.heightPt,
                        exclude = emptyList()
                    ).filter { it !in locallyConsumedLines }.toSet()

                    if (bodyLineIndices.size >= 2 && (spanningVRules >= 2 || chain.size >= 4)) {
                        val parsed = tryBuildStructuredTable(page, lines, bodyLineIndices, regionRect, chain, vRules)
                        if (parsed != null && parsed.first.count { it.isNotBlank() } >= 2 && parsed.second.isNotEmpty()) {
                            locallyUsed.addAll(chainIndices)
                            usedHRules.addAll(chainIndices)
                            locallyConsumedLines.addAll(bodyLineIndices)
                            found.add(
                                TableRegionResult(
                                    cropRect = regionRect,
                                    bodyLineIndices = bodyLineIndices,
                                    headers = parsed.first,
                                    rows = parsed.second
                                )
                            )
                            pos++
                            continue
                        }
                    }
                }
            }
            pos++
        }
        return found
    }

    private fun tryBuildStructuredTable(
        page: ProbedPage,
        lines: List<TextLineSegment>,
        bodyIndices: Set<Int>,
        regionRect: NormalizedRect,
        tableHRules: List<NormalizedRect>,
        allVRules: List<NormalizedRect>
    ): Pair<List<String>, List<List<String>>>? {
        val bodyLines = bodyIndices.map { lines[it] }.sortedBy { it.baselineY }
        if (bodyLines.size < 2) return null

        // Group segments belonging to the same visual text row
        val groupedLines = mutableListOf<List<TextLineSegment>>()
        var currentRow = mutableListOf<TextLineSegment>()
        for (line in bodyLines) {
            if (currentRow.isNotEmpty() &&
                abs(line.baselineY - currentRow.first().baselineY) > maxOf(3.8f, minOf(18f, line.medianFontSize) * 0.48f)
            ) {
                groupedLines.add(currentRow.toList())
                currentRow.clear()
            }
            currentRow.add(line)
        }
        if (currentRow.isNotEmpty()) groupedLines.add(currentRow.toList())
        if (groupedLines.size < 2) return null

        // 1. Check whether vertical grid dividers explicitly define column intervals
        val matchingVRules = allVRules.filter { vr ->
            vr.centerX in (regionRect.x0 - 0.02f)..(regionRect.x1 + 0.02f) &&
                (minOf(vr.y1, regionRect.y1) - maxOf(vr.y0, regionRect.y0)) >= regionRect.height * 0.38f
        }
        val ruledColBoundsPt: List<Pair<Float, Float>>? = if (matchingVRules.isNotEmpty()) {
            val rawXs = mutableListOf<Float>()
            for (vr in matchingVRules) {
                val xPt = vr.centerX * page.widthPt
                if (rawXs.isEmpty() || abs(xPt - rawXs.last()) > 6f) rawXs.add(xPt)
            }
            val leftPt = regionRect.x0 * page.widthPt
            val rightPt = regionRect.x1 * page.widthPt
            if (rawXs.first() > leftPt + 14f) rawXs.add(0, leftPt)
            if (rawXs.last() < rightPt - 14f) rawXs.add(rightPt)
            val intervals = (0 until rawXs.size - 1)
                .map { rawXs[it] to rawXs[it + 1] }
                .filter { it.second - it.first >= 14f }
            intervals.takeIf { it.size in 2..7 }
        } else {
            null
        }

        val colCount: Int
        val visualRowsWithY: List<Pair<Float, List<String>>>

        // Fallback for booktabs / unruled columns: split cells by wide horizontal glyph gaps
        fun buildGapBasedRows(): Pair<Int, List<Pair<Float, List<String>>>>? {
            val rawVisualRows = mutableListOf<Pair<Float, List<Pair<Float, String>>>>()
            for (rowSegs in groupedLines) {
                val allGlyphs = rowSegs.flatMap { it.glyphs }.sortedBy { it.x }
                val cells = mutableListOf<Pair<Float, String>>()
                val cellGlyphs = mutableListOf<io.github.gap19.demic.core.model.GlyphPosition>()
                for (g in allGlyphs) {
                    if (cellGlyphs.isNotEmpty()) {
                        val prev = cellGlyphs.last()
                        val gap = g.x - prev.xEnd
                        if (gap > maxOf(9.5f, minOf(18f, prev.fontSizePt) * 1.15f)) {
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
                if (cells.isNotEmpty()) {
                    val avgYNorm = (rowSegs.map { it.centerY }.average().toFloat() / page.heightPt).coerceIn(0f, 1f)
                    rawVisualRows.add(avgYNorm to cells)
                }
            }

            val multiCellRows = rawVisualRows.filter { it.second.size >= 2 }
            if (multiCellRows.size < 2) return null

            val detectedCols = multiCellRows.groupingBy { it.second.size }.eachCount().maxByOrNull { it.value }?.key ?: return null
            if (detectedCols !in 2..7) return null

            val exactRows = rawVisualRows.filter { it.second.size == detectedCols }
            if (exactRows.size < 2) return null

            val colCenters = (0 until detectedCols).map { c ->
                exactRows.map { it.second[c].first }.sorted().let { it[it.size / 2] }
            }

            return detectedCols to rawVisualRows.map { (yNorm, row) ->
                val arr = Array(detectedCols) { "" }
                for ((x, text) in row) {
                    val nearest = colCenters.indices.minByOrNull { abs(colCenters[it] - x) } ?: 0
                    arr[nearest] = if (arr[nearest].isEmpty()) text else "${arr[nearest]} $text"
                }
                yNorm to arr.toList()
            }
        }

        // Partially drawn grids (borders emitted only on some cells) can expose fewer dividers than real columns
        val gapBased = if (ruledColBoundsPt == null || ruledColBoundsPt.size <= 3) buildGapBasedRows() else null
        val useRuled = ruledColBoundsPt != null && (gapBased == null || gapBased.first <= ruledColBoundsPt.size)

        if (useRuled && ruledColBoundsPt != null) {
            colCount = ruledColBoundsPt.size
            visualRowsWithY = groupedLines.mapNotNull { rowSegs ->
                val allGlyphs = rowSegs.flatMap { it.glyphs }.sortedBy { it.x }
                if (allGlyphs.isEmpty()) return@mapNotNull null
                val buckets = Array(colCount) { mutableListOf<io.github.gap19.demic.core.model.GlyphPosition>() }
                for (g in allGlyphs) {
                    val gx = g.x + g.width * 0.5f
                    val colIdx = ruledColBoundsPt.indexOfFirst { gx >= it.first - 2.5f && gx <= it.second + 2.5f }
                        .let { found ->
                            if (found >= 0) found
                            else ruledColBoundsPt.indices.minByOrNull { idx ->
                                val (a, b) = ruledColBoundsPt[idx]
                                when {
                                    gx < a -> a - gx
                                    gx > b -> gx - b
                                    else -> 0f
                                }
                            } ?: 0
                        }
                    buckets[colIdx].add(g)
                }
                val cells = buckets.map { joinCellGlyphs(it) }
                if (cells.all { it.isBlank() }) null
                else {
                    val avgYNorm = (rowSegs.map { it.centerY }.average().toFloat() / page.heightPt).coerceIn(0f, 1f)
                    avgYNorm to cells
                }
            }
        } else {
            val gap = gapBased ?: return null
            colCount = gap.first
            visualRowsWithY = gap.second
        }

        if (visualRowsWithY.size < 2) return null

        // 2. When horizontal row grid rules divide the table into >= 3 row bands, merge wrapped multi-line cells per band
        val dedupedRowYs = mutableListOf<Float>()
        for (hr in tableHRules.sortedBy { it.centerY }) {
            if (hr.centerY in (regionRect.y0 - 0.012f)..(regionRect.y1 + 0.012f)) {
                if (dedupedRowYs.isEmpty() || hr.centerY - dedupedRowYs.last() >= 0.008f) {
                    dedupedRowYs.add(hr.centerY)
                }
            }
        }

        val normalizedMatrix: List<List<String>> = if (dedupedRowYs.size >= 4 || (useRuled && dedupedRowYs.size >= 3)) {
            val bandCount = dedupedRowYs.size - 1
            val bands = Array(bandCount) { mutableListOf<List<String>>() }
            for ((yNorm, cells) in visualRowsWithY) {
                var bIdx = -1
                for (b in 0 until bandCount) {
                    if (yNorm >= dedupedRowYs[b] - 0.004f && yNorm <= dedupedRowYs[b + 1] + 0.004f) {
                        bIdx = b
                        break
                    }
                }
                if (bIdx < 0) {
                    bIdx = if (yNorm < dedupedRowYs.first()) 0 else bandCount - 1
                }
                bands[bIdx].add(cells)
            }

            val mergedRows = mutableListOf<List<String>>()
            for (rowsInBand in bands) {
                if (rowsInBand.isEmpty()) continue
                if (rowsInBand.size == 1) {
                    mergedRows.add(rowsInBand[0])
                } else {
                    val fullLinesCount = rowsInBand.count { r -> r.all { it.isNotBlank() } }
                    // Bands are trustworthy row separators only on real grids (vertical dividers + interior rules)
                    val avgLinesPerBand = visualRowsWithY.size.toFloat() / bandCount
                    val gridRowBands = useRuled && dedupedRowYs.size >= 4 && avgLinesPerBand <= 4.5f
                    val shouldMergeBand = fullLinesCount <= 1 || gridRowBands
                    if (shouldMergeBand) {
                        val combinedRow = (0 until colCount).map { c ->
                            joinWrappedCellLines(rowsInBand.mapNotNull { it[c].takeIf(String::isNotBlank) })
                        }
                        if (combinedRow.any { it.isNotBlank() }) mergedRows.add(combinedRow)
                    } else {
                        mergedRows.addAll(rowsInBand)
                    }
                }
            }
            mergedRows
        } else {
            visualRowsWithY.map { it.second }
        }

        if (normalizedMatrix.size < 2) return null
        val header = normalizedMatrix.first()
        val dataRows = normalizedMatrix.drop(1).filter { row -> row.any { it.isNotBlank() } }
        if (dataRows.isEmpty()) return null
        return header to dataRows
    }

    private fun joinWrappedCellLines(parts: List<String>): String {
        if (parts.isEmpty()) return ""
        if (parts.size == 1) return parts[0].trim()
        val sb = StringBuilder(parts[0].trim())
        for (i in 1 until parts.size) {
            val next = parts[i].trim()
            if (next.isEmpty()) continue
            val cur = sb.toString()
            if (cur.endsWith("-") && !cur.endsWith("--") && next.first().isLowerCase()) {
                if (ParagraphAndMathReconstructor.shouldKeepHyphenAcrossBreak(cur, next, "en")) {
                    sb.append(next)
                } else {
                    sb.setLength(sb.length - 1)
                    sb.append(next)
                }
            } else {
                sb.append(' ').append(next)
            }
        }
        return sb.toString().trim()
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
        // In-text references wrapped to a new line ("Table 7).", "Figure 2 and ...") are not captions
        val remainder = CAPTION_LABEL_PREFIX_REGEX.find(t)?.let { t.substring(it.range.last + 1).trimStart() }.orEmpty()
        if (remainder.isNotEmpty() && (remainder[0] in "),;]" || remainder[0].isLowerCase())) return false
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
        private val CAPTION_LABEL_PREFIX_REGEX = Regex(
            "^(?:Figures?|Figs?\\.|Figuras?|Gr[aá]ficos?|Quadros?|Algorithms?|Algoritmos?|Table|Tabela)\\s*\\d+[a-zA-Z]?"
        )
    }
}
