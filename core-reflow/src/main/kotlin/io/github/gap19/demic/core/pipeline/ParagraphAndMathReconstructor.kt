package io.github.gap19.demic.core.pipeline

import io.github.gap19.demic.core.model.GlyphPosition
import io.github.gap19.demic.core.model.GlyphSpacing
import io.github.gap19.demic.core.model.GraphicKind
import io.github.gap19.demic.core.model.GraphicRegion
import io.github.gap19.demic.core.model.InlineSpan
import io.github.gap19.demic.core.model.NormalizedRect
import io.github.gap19.demic.core.model.ResolvedDocumentProfile
import kotlin.math.abs

sealed class DraftBlock {
    abstract val sourcePage: Int

    data class Heading(
        override val sourcePage: Int,
        val level: Int,
        val text: String,
        val isReferencesSection: Boolean = false
    ) : DraftBlock()

    data class Paragraph(
        override val sourcePage: Int,
        val spans: List<InlineSpan>,
        val isAbstract: Boolean = false,
        val isReferenceItem: Boolean = false,
        val lineRects: List<NormalizedRect> = emptyList(),
        val x0: Float = 0f,
        val y0: Float = 0f,
        val colLeft: Float = 0f
    ) : DraftBlock()

    data class BlockQuote(
        override val sourcePage: Int,
        val spans: List<InlineSpan>
    ) : DraftBlock()

    data class Footnote(
        override val sourcePage: Int,
        val marker: String?,
        val spans: List<InlineSpan>
    ) : DraftBlock()

    data class DisplayEquation(
        override val sourcePage: Int,
        val cropRect: NormalizedRect,
        val equationNumber: String?
    ) : DraftBlock()

    data class Visual(
        override val sourcePage: Int,
        val element: DetectedVisualElement
    ) : DraftBlock()
}

class ParagraphAndMathReconstructor {

    fun reconstructPage(
        layout: PageColumnLayout,
        visuals: List<DetectedVisualElement>,
        bodyFontSize: Float,
        language: String,
        inReferencesInitially: Boolean,
        profile: ResolvedDocumentProfile = ResolvedDocumentProfile.ARTICLE,
        pageGraphics: List<GraphicRegion> = emptyList(),
        docTypicalLeadingPt: Float = 0f
    ): Pair<List<DraftBlock>, Boolean> {
        val lines = layout.orderedLines
        val consumedByVisual = visuals.flatMap { it.consumedLineIndices }.toSet()
        val visualsByAnchor = visuals.groupBy { it.anchorLineIndex }
        val emittedVisuals = mutableSetOf<Int>()

        val activeProseFonts = lines.indices
            .asSequence()
            .filter { it !in consumedByVisual && lines[it].text.trim().length >= 20 }
            .map { lines[it].medianFontSize }
            .filter { it in 6f..22f }
            .sorted()
            .toList()
        val effectiveBodyFont = if (activeProseFonts.size >= 3) {
            activeProseFonts[activeProseFonts.size / 2]
        } else {
            bodyFontSize
        }

        val isDissertationMode = profile == ResolvedDocumentProfile.DISSERTATION
        val measuredLeading = estimatePageLineLeading(lines, effectiveBodyFont, consumedByVisual)
        val effectiveLeading = if (isDissertationMode) {
            measuredLeading
                ?: docTypicalLeadingPt.takeIf { it > 0f }
                ?: (effectiveBodyFont * 1.35f)
        } else {
            measuredLeading ?: (effectiveBodyFont * 1.24f)
        }
        val isRaggedRightPage = isDissertationMode && detectRaggedRightAlignment(lines, consumedByVisual)
        val isTocOrListPage = detectTocOrListPage(lines, consumedByVisual, strictTitleOrLeadersOnly = !isDissertationMode)
        val footnoteLineIndices = if (isDissertationMode && !isTocOrListPage && !inReferencesInitially) {
            detectFootnoteZone(lines, layout, pageGraphics, bodyFontSize, consumedByVisual)
        } else {
            emptySet()
        }

        val blocks = mutableListOf<DraftBlock>()
        val paraBuffer = mutableListOf<TextLineSegment>()
        var inReferences = inReferencesInitially
        var nextParaIsAbstract = false

        fun flushParagraph() {
            if (paraBuffer.isEmpty()) return
            val mergedSpans = buildMergedSpans(
                lines = paraBuffer,
                language = language,
                compactLeaderDots = isTocOrListPage
            )
            val plain = spansToPlainText(mergedSpans).trim()
            if (plain.isNotEmpty()) {
                val first = paraBuffer.first()
                blocks.add(
                    DraftBlock.Paragraph(
                        sourcePage = layout.pageIndex,
                        spans = mergedSpans,
                        isAbstract = nextParaIsAbstract,
                        isReferenceItem = inReferences && !nextParaIsAbstract && !isTocOrListPage,
                        lineRects = paraBuffer.map { it.normalizedRect(layout.widthPt, layout.heightPt) },
                        x0 = first.x0,
                        y0 = first.y0,
                        colLeft = first.columnLeftX
                    )
                )
                nextParaIsAbstract = false
            }
            paraBuffer.clear()
        }

        var i = 0
        while (i < lines.size) {
            visualsByAnchor[i]?.forEachIndexed { vOffset, visual ->
                val key = i * 100 + vOffset
                if (key !in emittedVisuals) {
                    flushParagraph()
                    blocks.add(DraftBlock.Visual(layout.pageIndex, visual))
                    emittedVisuals.add(key)
                }
            }

            if (i in consumedByVisual) {
                flushParagraph()
                i++
                continue
            }

            if (i in footnoteLineIndices) {
                i++
                continue
            }

            val line = lines[i]
            val trimmed = line.text.trim()
            if (trimmed.isEmpty()) {
                i++
                continue
            }
            // Typed separators ("__________") drawn with underscores instead of a vector rule carry no content
            if (TEXT_SEPARATOR_LINE_REGEX.matches(trimmed)) {
                flushParagraph()
                i++
                continue
            }

            // 1. Check Display Equation block (only outside references and ToC pages)
            if (!inReferences && !isTocOrListPage && isDisplayEquationLine(line, lines, i, effectiveBodyFont, consumedByVisual)) {
                flushParagraph()
                val eqLines = mutableListOf(line)
                var j = i + 1
                while (j < lines.size && j !in consumedByVisual && j !in footnoteLineIndices && eqLines.size < 4) {
                    val next = lines[j]
                    val sameCol = next.columnIndex == line.columnIndex
                    val closeY = (next.y0 - eqLines.last().y1) <= maxOf(effectiveBodyFont * 1.15f, effectiveLeading * 0.95f)
                    if (sameCol && closeY && isDisplayEquationContinuation(next, effectiveBodyFont)) {
                        eqLines.add(next)
                        j++
                    } else {
                        break
                    }
                }
                val eqRect = NormalizedRect(
                    x0 = (eqLines.minOf { it.x0 } / layout.widthPt).coerceIn(0f, 1f),
                    y0 = (eqLines.minOf { it.y0 } / layout.heightPt).coerceIn(0f, 1f),
                    x1 = (eqLines.maxOf { it.x1 } / layout.widthPt).coerceIn(0f, 1f),
                    y1 = (eqLines.maxOf { it.y1 } / layout.heightPt).coerceIn(0f, 1f)
                ).expand(0.012f, 0.008f)
                val eqNum = eqLines.mapNotNull { EQ_NUMBER_TAIL_REGEX.find(it.text.trim())?.groupValues?.get(1) }.firstOrNull()
                blocks.add(DraftBlock.DisplayEquation(layout.pageIndex, eqRect, eqNum))
                i = j
                continue
            }

            // 2. Check Section Heading
            val headingLevel = detectHeadingLevel(
                line = line,
                lines = lines,
                index = i,
                bodyFont = effectiveBodyFont,
                inReferences = inReferences,
                isDissertationMode = isDissertationMode,
                isTocOrListPage = isTocOrListPage
            )
            if (headingLevel != null) {
                flushParagraph()
                val excluded = if (footnoteLineIndices.isEmpty()) consumedByVisual else (consumedByVisual + footnoteLineIndices)
                val headingText = collectHeadingText(lines, i, effectiveBodyFont, excluded, isTocOrListPage)
                val isRefHeading = !isTocOrListPage && isReferencesHeading(headingText.first)
                if (isRefHeading) {
                    inReferences = true
                } else if (inReferences && !isTocOrListPage) {
                    // Exiting references into an appendix, annex, glossary, or subsequent dissertation chapter
                    inReferences = false
                }
                nextParaIsAbstract = !isTocOrListPage && isAbstractHeading(headingText.first)
                blocks.add(
                    DraftBlock.Heading(
                        sourcePage = layout.pageIndex,
                        level = headingLevel,
                        text = headingText.first,
                        isReferencesSection = isRefHeading
                    )
                )
                i = headingText.second
                continue
            }

            // 3. Check Academic Blockquote (ABNT 4 cm direct quotation or multi-line indented quote in dissertations/preprints)
            val continuesBufferedParagraph = paraBuffer.isNotEmpty() && (
                trimmed.first().isLowerCase() ||
                    isBulletHangingContinuation(paraBuffer.last(), line, effectiveBodyFont)
                )
            if (isDissertationMode && !inReferences && !isTocOrListPage && !continuesBufferedParagraph) {
                val quoteEnd = collectBlockQuoteEndIndex(lines, i, bodyFontSize, effectiveLeading, consumedByVisual, footnoteLineIndices)
                if (quoteEnd > i) {
                    flushParagraph()
                    val quoteLines = (i until quoteEnd).map { lines[it] }
                    val quoteSpans = buildMergedSpans(quoteLines, language)
                    if (spansToPlainText(quoteSpans).isNotBlank()) {
                        blocks.add(DraftBlock.BlockQuote(layout.pageIndex, quoteSpans))
                    }
                    i = quoteEnd
                    continue
                }
            }

            // 4. Regular text line: decide whether it continues current paragraph or starts a new one
            if (paraBuffer.isNotEmpty() &&
                shouldStartNewParagraph(
                    prev = paraBuffer.last(),
                    cur = line,
                    bodyFont = effectiveBodyFont,
                    effectiveLeading = effectiveLeading,
                    inReferences = inReferences,
                    isDissertationMode = isDissertationMode,
                    isRaggedRightPage = isRaggedRightPage,
                    isTocOrListPage = isTocOrListPage
                )
            ) {
                flushParagraph()
            }
            paraBuffer.add(line)
            i++
        }

        flushParagraph()

        // Emit any visuals anchored at end of page
        for ((anchorIdx, list) in visualsByAnchor) {
            if (anchorIdx >= lines.size) {
                for (visual in list) {
                    blocks.add(DraftBlock.Visual(layout.pageIndex, visual))
                }
            }
        }

        // Emit footnotes collected at the bottom of the page
        if (footnoteLineIndices.isNotEmpty()) {
            blocks.addAll(reconstructFootnotes(layout.pageIndex, lines, footnoteLineIndices, bodyFontSize, language))
        }

        return blocks to inReferences
    }

    private fun shouldStartNewParagraph(
        prev: TextLineSegment,
        cur: TextLineSegment,
        bodyFont: Float,
        effectiveLeading: Float,
        inReferences: Boolean,
        isDissertationMode: Boolean,
        isRaggedRightPage: Boolean,
        isTocOrListPage: Boolean
    ): Boolean {
        if (isTocOrListPage) {
            val prevTrim = prev.text.trim()
            // Each ToC line ending with a page number finishes its entry; wrapped titles without page numbers continue
            val prevEndsWithPage = TOC_TRAILING_PAGE_REGEX.containsMatchIn(prevTrim)
            return prevEndsWithPage || (cur.baselineY - prev.baselineY) > effectiveLeading * 1.25f
        }

        if (cur.columnIndex != prev.columnIndex) {
            val prevText = prev.text.trim()
            if (inReferences) {
                return REFERENCE_START_REGEX.containsMatchIn(cur.text.trim())
            }
            val prevEndedHyphen = prevText.endsWith("-")
            val curStartsLower = cur.text.trim().firstOrNull()?.isLowerCase() == true
            if (prevEndedHyphen || curStartsLower) return false
            val curIndented = (cur.x0 - cur.columnLeftX) > bodyFont * 0.75f
            return curIndented || (endsWithTrueSentencePunctuation(prevText) && cur.text.trim().firstOrNull()?.isUpperCase() == true && (cur.x0 - cur.columnLeftX) > bodyFont * 0.4f)
        }

        val prevText = prev.text.trim()
        val curText = cur.text.trim()

        val baselineGap = cur.baselineY - prev.baselineY
        val prevEndedHyphen = prevText.endsWith("-") && !prevText.endsWith("--")
        val paragraphGapThreshold = if (isDissertationMode) {
            if (prevEndedHyphen) {
                maxOf(effectiveLeading * 1.62f, bodyFont * 2.10f)
            } else {
                maxOf(effectiveLeading * 1.30f, bodyFont * 1.48f)
            }
        } else {
            if (prevEndedHyphen) {
                maxOf(effectiveLeading * 1.65f, bodyFont * 2.1f)
            } else {
                maxOf(effectiveLeading * 1.32f, bodyFont * 1.65f)
            }
        }
        if (baselineGap > paragraphGapThreshold) return true

        if (prevEndedHyphen && curText.firstOrNull()?.isLowerCase() == true) {
            return false
        }

        if (inReferences) {
            if (REFERENCE_START_REGEX.containsMatchIn(curText)) return true
            val hangingOutdent = prev.x0 - cur.x0
            if (hangingOutdent > bodyFont * 0.55f) return true
            val refGapThreshold = if (isDissertationMode) {
                maxOf(effectiveLeading * 1.24f, bodyFont * 1.48f)
            } else {
                bodyFont * 1.48f
            }
            if (baselineGap > refGapThreshold) return true
            return false
        }

        // Bullet or numbered list item
        if (BULLET_START_REGEX.containsMatchIn(curText)) return true

        // Hanging-indent continuation of a bullet item ("• Population – ... in" / "   relationships ...")
        if (isBulletHangingContinuation(prev, cur, bodyFont)) return false

        // First-line indentation in prose
        val indentDelta = cur.x0 - cur.columnLeftX
        val prevIndent = prev.x0 - prev.columnLeftX
        if (indentDelta > bodyFont * 0.78f && indentDelta - prevIndent > bodyFont * 0.45f) {
            return true
        }

        // Previous line stopped well short of right column edge and ended with terminal punctuation
        val colWidth = (prev.columnRightX - prev.columnLeftX).coerceAtLeast(1f)
        val prevFillRatio = (prev.x1 - prev.columnLeftX) / colWidth
        val fillCutoff = if (isRaggedRightPage) 0.64f else 0.76f
        if (endsWithTrueSentencePunctuation(prevText) && prevFillRatio < fillCutoff && curText.firstOrNull()?.isUpperCase() == true) {
            return true
        }

        return false
    }

    private fun isBulletHangingContinuation(prev: TextLineSegment, cur: TextLineSegment, bodyFont: Float): Boolean {
        if (cur.columnIndex != prev.columnIndex) return false
        if (!BULLET_START_REGEX.containsMatchIn(prev.text.trim())) return false
        if (BULLET_START_REGEX.containsMatchIn(cur.text.trim())) return false
        val hangX = bulletTextStartX(prev) ?: return false
        return abs(cur.x0 - hangX) <= maxOf(3.5f, bodyFont * 0.6f)
    }

    private fun bulletTextStartX(line: TextLineSegment): Float? {
        val glyphs = line.glyphs.filter { it.unicode.isNotBlank() }
        if (glyphs.size < 2) return null
        val first = glyphs[0]
        val markerEnd = when {
            first.unicode.trim() in BULLET_MARKER_GLYPHS -> 0
            // "(a)" / "a)" style markers spanning up to three glyphs
            else -> (0 until minOf(3, glyphs.size - 1)).firstOrNull { glyphs[it].unicode.trim().endsWith(")") } ?: return null
        }
        val next = glyphs.getOrNull(markerEnd + 1) ?: return null
        return next.x
    }

    private fun estimatePageLineLeading(
        lines: List<TextLineSegment>,
        bodyFont: Float,
        consumed: Set<Int>
    ): Float? {
        if (lines.size < 5) return null
        val steps = ArrayList<Float>(lines.size)
        for (i in 1 until lines.size) {
            if (i in consumed || (i - 1) in consumed) continue
            val prev = lines[i - 1]
            val cur = lines[i]
            if (prev.columnIndex != cur.columnIndex) continue
            if (prev.medianFontSize !in (bodyFont * 0.84f)..(bodyFont * 1.20f)) continue
            if (cur.medianFontSize !in (bodyFont * 0.84f)..(bodyFont * 1.20f)) continue
            val dy = cur.baselineY - prev.baselineY
            if (dy in (bodyFont * 0.94f)..(bodyFont * 2.75f)) {
                steps.add(dy)
            }
        }
        if (steps.size < 4) return null
        steps.sort()
        return steps[((steps.size - 1) * 0.38f).toInt()]
    }

    private fun detectRaggedRightAlignment(lines: List<TextLineSegment>, consumed: Set<Int>): Boolean {
        val bodyLines = lines.filterIndexed { idx, l ->
            idx !in consumed && l.text.length >= 32 && (l.columnRightX - l.columnLeftX) > 120f
        }
        if (bodyLines.size < 8) return false
        val nearRightEdge = bodyLines.count { l ->
            val colW = (l.columnRightX - l.columnLeftX).coerceAtLeast(1f)
            (l.x1 - l.columnLeftX) / colW >= 0.93f
        }
        return nearRightEdge.toFloat() / bodyLines.size < 0.35f
    }

    private fun detectTocOrListPage(
        lines: List<TextLineSegment>,
        consumed: Set<Int>,
        strictTitleOrLeadersOnly: Boolean = false
    ): Boolean {
        var leaderCount = 0
        var dotlessEntryCount = 0
        var activeLineCount = 0
        for (i in lines.indices) {
            if (i in consumed) continue
            val line = lines[i]
            val t = line.text.trim()
            if (t.isEmpty()) continue
            activeLineCount++
            if (i < 6 && TOC_PAGE_TITLE_REGEX.matches(t.lowercase().trimEnd('.', ':'))) {
                return true
            }
            if (DocumentLayoutClassifier.TOC_LEADER_REGEX.containsMatchIn(t)) {
                leaderCount++
                if (leaderCount >= 3) return true
            } else if (strictTitleOrLeadersOnly) {
                continue
            } else if (DOTLESS_TOC_ENTRY_REGEX.containsMatchIn(t) ||
                (line.x1 >= line.columnRightX - 18f &&
                    DOTLESS_TOC_RIGHT_ALIGNED_REGEX.containsMatchIn(t) &&
                    line.glyphs.any { it.unicode == " " || it.x > 0f } &&
                    hasWideTrailingGapBeforePageNumber(line))
            ) {
                dotlessEntryCount++
            }
        }
        return activeLineCount >= 5 && dotlessEntryCount >= 5 && dotlessEntryCount * 100 >= activeLineCount * 45
    }

    private fun hasWideTrailingGapBeforePageNumber(line: TextLineSegment): Boolean {
        val glyphs = line.glyphs
        if (glyphs.size < 4) return false
        var idx = glyphs.lastIndex
        while (idx >= 0 && glyphs[idx].unicode.isBlank()) idx--
        val pageNumEnd = idx
        while (idx >= 0 && glyphs[idx].unicode.all { it.isDigit() || it in "ivxlcdmIVXLCDM" }) idx--
        if (idx < 0 || idx == pageNumEnd) return false
        while (idx >= 0 && glyphs[idx].unicode.isBlank()) idx--
        if (idx < 0) return false
        val gap = glyphs[idx + 1].x - glyphs[idx].xEnd
        return gap >= maxOf(14f, line.medianFontSize * 1.4f)
    }

    private fun detectFootnoteZone(
        lines: List<TextLineSegment>,
        layout: PageColumnLayout,
        graphics: List<GraphicRegion>,
        bodyFont: Float,
        consumed: Set<Int>
    ): Set<Int> {
        if (lines.isEmpty()) return emptySet()

        // 1. Short horizontal footnote separator rule in the lower half of the page
        val separatorRule = graphics.filter { g ->
            g.kind == GraphicKind.HORIZONTAL_RULE &&
                g.y0 >= layout.heightPt * 0.45f &&
                g.y0 <= layout.heightPt * 0.92f &&
                g.width >= layout.widthPt * 0.08f &&
                g.width <= layout.widthPt * 0.58f &&
                g.x0 <= layout.widthPt * 0.30f
        }.minByOrNull { it.y0 }

        if (separatorRule != null) {
            val candidateIndices = lines.indices.filter { idx ->
                idx !in consumed &&
                    lines[idx].y0 >= separatorRule.y0 - 2.5f &&
                    lines[idx].medianFontSize <= bodyFont * 0.94f
            }
            if (candidateIndices.isNotEmpty() && lines.indices.any { it !in consumed && lines[it].y1 < separatorRule.y0 }) {
                return candidateIndices.toSet()
            }
        }

        // 1b. Footnote separator typed as a run of underscores (common in Word documents)
        val textSeparatorIdx = lines.indices.firstOrNull { idx ->
            idx !in consumed &&
                lines[idx].y0 >= layout.heightPt * 0.45f &&
                lines[idx].x1 - lines[idx].x0 <= layout.widthPt * 0.62f &&
                TEXT_SEPARATOR_LINE_REGEX.matches(lines[idx].text.trim())
        }
        if (textSeparatorIdx != null) {
            val sepY = lines[textSeparatorIdx].y1
            val candidateIndices = lines.indices.filter { idx ->
                idx != textSeparatorIdx &&
                    idx !in consumed &&
                    lines[idx].y0 >= sepY - 1f &&
                    lines[idx].medianFontSize <= bodyFont * 0.94f
            }
            if (candidateIndices.isNotEmpty() && lines.indices.any { it !in consumed && lines[it].y1 < lines[textSeparatorIdx].y0 }) {
                return candidateIndices.toSet()
            }
        }

        // 2. Rule-less bottom footnote block: smaller font in lower 28% starting with a footnote number
        val activeIndices = lines.indices.filter { it !in consumed }
        if (activeIndices.size < 4) return emptySet()
        var topFnPos = -1
        for (pos in activeIndices.lastIndex downTo 1) {
            val idx = activeIndices[pos]
            val l = lines[idx]
            if (l.y0 < layout.heightPt * 0.72f || l.medianFontSize > bodyFont * 0.86f) {
                break
            }
            topFnPos = pos
        }
        if (topFnPos in 1..activeIndices.lastIndex) {
            var startPos = topFnPos
            while (startPos <= activeIndices.lastIndex && !startsFootnoteItem(lines[activeIndices[startPos]])) {
                startPos++
            }
            if (startPos <= activeIndices.lastIndex) {
                val firstFnLine = lines[activeIndices[startPos]]
                val prevBodyLine = lines[activeIndices[startPos - 1]]
                if (firstFnLine.y0 - prevBodyLine.y1 >= bodyFont * 0.65f) {
                    return (startPos..activeIndices.lastIndex).map { activeIndices[it] }.toSet()
                }
            }
        }

        return emptySet()
    }

    private fun startsFootnoteItem(line: TextLineSegment): Boolean {
        val t = line.text.trim()
        if (FOOTNOTE_ITEM_START_REGEX.containsMatchIn(t)) return true
        val firstGlyph = line.glyphs.firstOrNull { it.unicode.isNotBlank() } ?: return false
        return firstGlyph.unicode.all { it.isDigit() } &&
            firstGlyph.fontSizePt < line.medianFontSize * 0.86f &&
            firstGlyph.baselineY < line.baselineY - line.medianFontSize * 0.10f
    }

    private fun reconstructFootnotes(
        pageIndex: Int,
        lines: List<TextLineSegment>,
        footnoteIndices: Set<Int>,
        bodyFont: Float,
        language: String
    ): List<DraftBlock.Footnote> {
        val ordered = footnoteIndices.sorted().map { lines[it] }
        if (ordered.isEmpty()) return emptyList()

        val groups = mutableListOf<MutableList<TextLineSegment>>()
        for (line in ordered) {
            if (groups.isEmpty() || startsFootnoteItem(line) || (line.baselineY - groups.last().last().baselineY) > bodyFont * 1.65f) {
                groups.add(mutableListOf(line))
            } else {
                groups.last().add(line)
            }
        }

        return groups.mapNotNull { grp ->
            val spans = buildMergedSpans(grp, language)
            val plain = spansToPlainText(spans).trim()
            if (plain.isEmpty()) return@mapNotNull null
            val marker = FOOTNOTE_MARKER_EXTRACT_REGEX.find(plain)?.groupValues?.get(1)
            DraftBlock.Footnote(sourcePage = pageIndex, marker = marker, spans = spans)
        }
    }

    private fun collectBlockQuoteEndIndex(
        lines: List<TextLineSegment>,
        startIndex: Int,
        bodyFont: Float,
        effectiveLeading: Float,
        consumed: Set<Int>,
        footnotes: Set<Int>
    ): Int {
        val first = lines[startIndex]
        val colWidth = (first.columnRightX - first.columnLeftX).coerceAtLeast(1f)
        val firstIndent = first.x0 - first.columnLeftX
        if (firstIndent < bodyFont * 1.65f || firstIndent > colWidth * 0.58f) return startIndex
        if (BULLET_START_REGEX.containsMatchIn(first.text.trim())) return startIndex

        // Deep ABNT direct quote (4 cm ~= 113pt, smaller single-spaced font) vs moderate LaTeX/Word quote margin
        val isDeepAbntQuote = firstIndent >= maxOf(bodyFont * 3.6f, 44f) &&
            (first.medianFontSize <= bodyFont * 0.94f || (first.x1 - first.columnLeftX) >= colWidth * 0.72f)

        var end = startIndex + 1
        while (end < lines.size && end !in consumed && end !in footnotes) {
            val prev = lines[end - 1]
            val cur = lines[end]
            if (cur.columnIndex != first.columnIndex) break
            val curIndent = cur.x0 - cur.columnLeftX
            val gap = cur.baselineY - prev.baselineY
            if (gap > maxOf(effectiveLeading * 1.38f, bodyFont * 1.85f)) break
            if (curIndent < bodyFont * 1.45f) break
            if (!isDeepAbntQuote && abs(cur.x0 - first.x0) > bodyFont * 1.2f) break
            if (detectHeadingLevel(cur, lines, end, bodyFont, inReferences = false, isDissertationMode = true, isTocOrListPage = false) != null) break
            end++
        }

        val lineCount = end - startIndex
        if (lineCount < 2) return startIndex
        val maxX0Drift = (startIndex until end).maxOf { abs(lines[it].x0 - first.x0) }
        val reachesRightMargin = (startIndex until end).any { (lines[it].columnRightX - lines[it].x1) <= colWidth * 0.16f }
        // Reject ragged centered headings/epigraphs while keeping flush-right ABNT quotes and strictly left-aligned quotes
        if (!reachesRightMargin && maxX0Drift > 4.5f) return startIndex
        return when {
            abs(lines[startIndex + 1].x0 - first.x0) <= bodyFont * 1.25f -> end
            isDeepAbntQuote -> end
            else -> startIndex
        }
    }

    private fun detectHeadingLevel(
        line: TextLineSegment,
        lines: List<TextLineSegment>,
        index: Int,
        bodyFont: Float,
        inReferences: Boolean,
        isDissertationMode: Boolean = false,
        isTocOrListPage: Boolean = false
    ): Int? {
        val text = line.text.trim()
        if (text.length < 3 || text.length > 145) return null
        if (text.endsWith(",") || text.endsWith(";")) return null

        // Dotted leader lines inside a Table of Contents are entries, not section headings
        if (DocumentLayoutClassifier.TOC_LEADER_REGEX.containsMatchIn(text)) return null
        if (isTocOrListPage && index > 0 && TOC_TRAILING_PAGE_REGEX.containsMatchIn(text)) return null

        if (inReferences && !isPostReferenceSectionHeading(text, line, bodyFont, isDissertationMode)) return null

        val low = text.lowercase().trimEnd('.', ':')

        if (!isTocOrListPage && isReferencesHeading(text)) {
            if (line.boldRatio >= 0.2f || line.medianFontSize >= bodyFont * 0.88f || text == text.uppercase()) {
                return 1
            }
        }

        if (isAbstractHeading(text) || low in KNOWN_TOP_HEADINGS || (isDissertationMode && low in DISSERTATION_TOP_HEADINGS)) {
            if (line.boldRatio >= 0.35f || line.medianFontSize >= bodyFont * 1.00f || text == text.uppercase()) {
                return 1
            }
        }

        // Explicit Chapter / Part / Appendix / Annex headings ("CAPÍTULO 1 - INTRODUÇÃO", "Chapter 2: Background", "APÊNDICE A")
        if (isDissertationMode && EXPLICIT_CHAPTER_HEADING_REGEX.containsMatchIn(text)) {
            if (line.boldRatio >= 0.30f || line.medianFontSize >= bodyFont * 1.02f || text == text.uppercase()) {
                return 1
            }
        }

        // Numbered academic headings: "1. Introduction", "2.1 Related Work", "2.1.3 Metrics", "III. EVALUATION"
        val numberedMatch = NUMBERED_HEADING_REGEX.find(text)
        if (numberedMatch != null && !isTocOrListPage) {
            val numberPart = numberedMatch.groupValues[1].trimEnd('.')
            val titlePart = numberedMatch.groupValues[2].trim()
            if (titlePart.length in 2..120 &&
                !titlePart.startsWith("http") &&
                !TOC_TRAILING_PAGE_ONLY_REGEX.matches(titlePart) &&
                (line.boldRatio >= 0.35f || line.medianFontSize >= bodyFont * 1.04f || titlePart == titlePart.uppercase())
            ) {
                val depth = numberPart.split('.').size.coerceIn(1, 3)
                return depth
            }
        }

        // Unnumbered clearly larger/bold standalone heading separated vertically
        if (line.medianFontSize >= bodyFont * 1.24f && line.boldRatio >= 0.5f && text.length <= 105 && !text.endsWith(".")) {
            val prevGapOk = index == 0 || lines[index - 1].columnIndex != line.columnIndex || (line.y0 - lines[index - 1].y1) >= bodyFont * 0.45f
            if (prevGapOk) return 1
        }

        return null
    }

    private fun collectHeadingText(
        lines: List<TextLineSegment>,
        startIndex: Int,
        bodyFont: Float,
        consumed: Set<Int>,
        isTocOrListPage: Boolean = false
    ): Pair<String, Int> {
        val start = lines[startIndex]
        val parts = mutableListOf(start.text.trim())
        if (isTocOrListPage) {
            return parts.first().replace(Regex("\\s+"), " ") to (startIndex + 1)
        }
        var idx = startIndex + 1
        while (idx < lines.size && idx !in consumed && parts.size < 3) {
            val cur = lines[idx]
            val prev = lines[idx - 1]
            if (cur.columnIndex != start.columnIndex) break
            val gap = cur.y0 - prev.y1
            val sameStyle = abs(cur.medianFontSize - start.medianFontSize) <= 1.0f && abs(cur.boldRatio - start.boldRatio) <= 0.35f
            val curTrim = cur.text.trim()
            if (gap <= bodyFont * 0.85f &&
                sameStyle &&
                curTrim.length <= 85 &&
                !NUMBERED_HEADING_REGEX.containsMatchIn(curTrim) &&
                !DocumentLayoutClassifier.TOC_LEADER_REGEX.containsMatchIn(curTrim)
            ) {
                parts.add(curTrim)
                idx++
            } else {
                break
            }
        }
        return parts.joinToString(" ").replace(Regex("\\s+"), " ") to idx
    }

    private fun isDisplayEquationLine(
        line: TextLineSegment,
        lines: List<TextLineSegment>,
        index: Int,
        bodyFont: Float,
        consumed: Set<Int>
    ): Boolean {
        val text = line.text.trim()
        if (text.length < 3 || text.length > 120) return false
        val hasEqNumber = EQ_NUMBER_TAIL_REGEX.containsMatchIn(text)
        val mathSymCount = text.count { it in MATH_OPERATORS_SET }
        val wordCount = Regex("[a-zA-Z\u00c0-\u00ff]{4,}").findAll(text).count()

        if (hasEqNumber && (mathSymCount >= 1 || line.mathRatio >= 0.25f) && wordCount <= 5) {
            return true
        }

        val prevGap = if (index > 0 && (index - 1) !in consumed && lines[index - 1].columnIndex == line.columnIndex) {
            line.y0 - lines[index - 1].y1
        } else bodyFont
        val nextGap = if (index + 1 < lines.size && (index + 1) !in consumed && lines[index + 1].columnIndex == line.columnIndex) {
            lines[index + 1].y0 - line.y1
        } else bodyFont

        val isolatedVertically = prevGap >= bodyFont * 0.45f || nextGap >= bodyFont * 0.45f
        val indented = (line.x0 - line.columnLeftX) >= bodyFont * 1.1f
        val highMathDensity = (line.mathRatio >= 0.42f && mathSymCount >= 1) || (mathSymCount >= 3 && wordCount <= 3)

        return isolatedVertically && indented && highMathDensity
    }

    private fun isDisplayEquationContinuation(line: TextLineSegment, bodyFont: Float): Boolean {
        val text = line.text.trim()
        val mathSymCount = text.count { it in MATH_OPERATORS_SET }
        val wordCount = Regex("[a-zA-Z\u00c0-\u00ff]{4,}").findAll(text).count()
        return (line.mathRatio >= 0.35f || mathSymCount >= 2 || EQ_NUMBER_TAIL_REGEX.containsMatchIn(text)) &&
            wordCount <= 4 &&
            line.medianFontSize <= bodyFont * 1.35f
    }

    private fun buildMergedSpans(
        lines: List<TextLineSegment>,
        language: String,
        compactLeaderDots: Boolean = false
    ): List<InlineSpan> {
        val rawSpans = mutableListOf<InlineSpan>()

        for (lineIdx in lines.indices) {
            val line = lines[lineIdx]
            val lineSpans = glyphsToSpans(line)
            if (lineSpans.isEmpty()) continue

            if (rawSpans.isNotEmpty()) {
                val prevText = spanText(rawSpans.last())
                val curFirstText = spanText(lineSpans.first())
                val joinMode = decideLineJoin(prevText, curFirstText, language)
                when (joinMode) {
                    LineJoinMode.DEHYPHENATE -> {
                        rawSpans[rawSpans.lastIndex] = replaceSpanText(
                            rawSpans.last(),
                            prevText.trimEnd().dropLast(1)
                        )
                    }
                    LineJoinMode.KEEP_HYPHEN_NO_SPACE -> {
                        rawSpans[rawSpans.lastIndex] = replaceSpanText(
                            rawSpans.last(),
                            prevText.trimEnd()
                        )
                    }
                    LineJoinMode.SPACE -> {
                        if (!prevText.endsWith(" ") && !curFirstText.startsWith(" ")) {
                            rawSpans.add(InlineSpan.Plain(" "))
                        }
                    }
                }
            }
            rawSpans.addAll(lineSpans)
        }

        return normalizeMergedSpansWhitespace(coalesceSpans(rawSpans), compactLeaderDots)
    }

    private fun normalizeMergedSpansWhitespace(
        spans: List<InlineSpan>,
        compactLeaderDots: Boolean
    ): List<InlineSpan> {
        if (spans.isEmpty()) return spans
        val out = ArrayList<InlineSpan>(spans.size)
        var prevEndedSpace = false
        for (span in spans) {
            var txt = MULTI_SPACE_REGEX.replace(spanText(span), " ")
            if (compactLeaderDots) {
                txt = LEADER_DOTS_RUN_REGEX.replace(txt, " · ")
            }
            if (prevEndedSpace && txt.startsWith(" ")) {
                txt = txt.removePrefix(" ")
            }
            if (txt.isEmpty()) continue
            prevEndedSpace = txt.endsWith(" ")
            out.add(if (txt == spanText(span)) span else replaceSpanText(span, txt))
        }
        return coalesceSpans(out)
    }

    private enum class LineJoinMode {
        DEHYPHENATE,
        KEEP_HYPHEN_NO_SPACE,
        SPACE
    }

    private fun decideLineJoin(prevLineTail: String, nextLineHead: String, language: String): LineJoinMode {
        val trimmedPrev = prevLineTail.trimEnd()
        val trimmedNext = nextLineHead.trimStart()
        if (!trimmedPrev.endsWith("-") || trimmedPrev.endsWith("--")) return LineJoinMode.SPACE

        val firstChar = trimmedNext.firstOrNull() ?: return LineJoinMode.SPACE
        if (!firstChar.isLowerCase()) return LineJoinMode.KEEP_HYPHEN_NO_SPACE
        if (!Regex("([a-zA-Z\u00c0-\u00ff]+)-$").containsMatchIn(trimmedPrev) ||
            !Regex("^([a-zA-Z\u00c0-\u00ff]+)").containsMatchIn(trimmedNext)
        ) {
            return LineJoinMode.SPACE
        }
        return if (shouldKeepHyphenAcrossBreak(trimmedPrev, trimmedNext, language)) {
            LineJoinMode.KEEP_HYPHEN_NO_SPACE
        } else {
            LineJoinMode.DEHYPHENATE
        }
    }

    private fun glyphsToSpans(line: TextLineSegment): List<InlineSpan> {
        val glyphs = line.glyphs
        if (glyphs.isEmpty()) return emptyList()
        val medFont = line.medianFontSize
        val medBase = line.baselineY

        val out = mutableListOf<InlineSpan>()
        var prevGlyph: GlyphPosition? = null

        for (g in glyphs) {
            if (prevGlyph != null && GlyphSpacing.shouldInsertSpace(prevGlyph, g)) {
                out.add(InlineSpan.Plain(" "))
            }

            val ch = g.unicode
            if (ch == " ") {
                out.add(InlineSpan.Plain(" "))
                prevGlyph = g
                continue
            }

            val isSmall = g.fontSizePt < medFont * 0.83f
            val baseDiff = g.baselineY - medBase
            val span = when {
                isSmall && baseDiff < -medFont * 0.13f -> InlineSpan.Superscript(ch)
                isSmall && baseDiff > medFont * 0.10f -> InlineSpan.Subscript(ch)
                // Symbol-font bullets and dashes ("•", "–") are list markers, not math variables
                g.isMathFont && ch.any { it.isLetterOrDigit() } -> InlineSpan.MathVar(ch)
                g.isBold -> InlineSpan.Bold(ch)
                g.isItalic -> InlineSpan.Italic(ch)
                else -> InlineSpan.Plain(ch)
            }
            out.add(span)
            prevGlyph = g
        }
        return coalesceSpans(out)
    }

    private fun coalesceSpans(spans: List<InlineSpan>): List<InlineSpan> {
        if (spans.isEmpty()) return emptyList()
        val merged = mutableListOf<InlineSpan>()
        for (s in spans) {
            val txt = spanText(s)
            if (txt.isEmpty()) continue
            val last = merged.lastOrNull()
            if (last != null && last::class == s::class && last !is InlineSpan.CitationLink && last !is InlineSpan.FigureRef) {
                merged[merged.lastIndex] = replaceSpanText(last, spanText(last) + txt)
            } else {
                merged.add(s)
            }
        }
        return merged
    }

    private fun spanText(span: InlineSpan): String = when (span) {
        is InlineSpan.Plain -> span.text
        is InlineSpan.Bold -> span.text
        is InlineSpan.Italic -> span.text
        is InlineSpan.Superscript -> span.text
        is InlineSpan.Subscript -> span.text
        is InlineSpan.MathVar -> span.text
        is InlineSpan.CitationLink -> span.text
        is InlineSpan.FigureRef -> span.text
    }

    private fun replaceSpanText(span: InlineSpan, newText: String): InlineSpan = when (span) {
        is InlineSpan.Plain -> span.copy(text = newText)
        is InlineSpan.Bold -> span.copy(text = newText)
        is InlineSpan.Italic -> span.copy(text = newText)
        is InlineSpan.Superscript -> span.copy(text = newText)
        is InlineSpan.Subscript -> span.copy(text = newText)
        is InlineSpan.MathVar -> span.copy(text = newText)
        is InlineSpan.CitationLink -> span.copy(text = newText)
        is InlineSpan.FigureRef -> span.copy(text = newText)
    }

    private fun spansToPlainText(spans: List<InlineSpan>): String = spans.joinToString("") { spanText(it) }

    private fun isReferencesHeading(text: String): Boolean {
        if (DocumentLayoutClassifier.TOC_LEADER_REGEX.containsMatchIn(text)) return false
        val low = text.lowercase().replace(Regex("^[0-9ivx.]+\\s*"), "").trimEnd('.', ':').trim()
        return low == "references" ||
            low == "referências" ||
            low == "referencias" ||
            low == "referências bibliográficas" ||
            low == "referencias bibliograficas" ||
            low == "bibliografia" ||
            low == "bibliografía" ||
            low == "bibliography"
    }

    private fun isAbstractHeading(text: String): Boolean {
        val low = text.lowercase().trimEnd('.', ':').trim()
        return low == "abstract" || low == "resumo" || low == "resumen"
    }

    private fun isPostReferenceSectionHeading(
        text: String,
        line: TextLineSegment,
        bodyFont: Float,
        isDissertationMode: Boolean
    ): Boolean {
        val low = text.lowercase().trim()
        if (low.startsWith("appendix") ||
            low.startsWith("appendices") ||
            low.startsWith("apêndice") ||
            low.startsWith("apendice") ||
            low.startsWith("anexo") ||
            low.startsWith("glossário") ||
            low.startsWith("glossario") ||
            low.startsWith("glosario") ||
            low.startsWith("índice remissivo")
        ) {
            return true
        }
        // Multi-article dissertations ("teses em formato de artigos") have local references per chapter
        if (isDissertationMode && (line.boldRatio >= 0.45f || line.medianFontSize >= bodyFont * 1.15f)) {
            if (EXPLICIT_CHAPTER_HEADING_REGEX.containsMatchIn(text)) return true
            val topChapter = MAJOR_CHAPTER_HEADING_REGEX.find(text)
            if (topChapter != null) return true
        }
        return false
    }

    companion object {
        private val NUMBERED_HEADING_REGEX = Regex("^((?:\\d+(?:\\.\\d+){0,3}|[IVX]{1,4})\\.?)\\s+([A-Z\u00c0-\u00dd].+)$")
        private val MAJOR_CHAPTER_HEADING_REGEX = Regex("^(\\d{1,2}\\.?)\\s+([A-Z\u00c0-\u00dd][A-Za-z\u00c0-\u00ff ]{3,90})$")
        private val EXPLICIT_CHAPTER_HEADING_REGEX = Regex(
            "^(?:cap[íi]tulo|chapter|parte|part|ap[êe]ndice|appendix|anexo)\\s+(?:\\d{1,2}|[IVXLCDM]{1,5}|[A-Z]|primeiro|segundo|terceiro|quarto|quinto)\\b",
            RegexOption.IGNORE_CASE
        )
        private val EQ_NUMBER_TAIL_REGEX = Regex("\\((\\d+(?:\\.\\d+)?)\\)\\s*$")
        private val REFERENCE_START_REGEX = Regex("^(?:\\[\\d{1,3}\\]|\\d{1,3}\\.\\s+[A-Z\u00c0-\u00dd])")
        private val BULLET_START_REGEX = Regex("^(?:[\u2022\u25aa\u25cf\u25e6\\u2013]|\\([a-z0-9]\\)|[a-z]\\)\\s+)")
        private val BULLET_MARKER_GLYPHS = setOf("\u2022", "\u25aa", "\u25cf", "\u25e6", "\u2013", "-", "\u2014", "\u00b7")
        private val FOOTNOTE_ITEM_START_REGEX = Regex("^(\\d{1,3}|[*†‡§])\\s+[A-Z\u00c0-\u00dda-z\u00e0-\u00ff“\"'(]")
        private val FOOTNOTE_MARKER_EXTRACT_REGEX = Regex("^(\\d{1,3}|[*†‡§])(?:\\b|\\s)")
        private val MULTI_SPACE_REGEX = Regex(" {2,}")
        private val TEXT_SEPARATOR_LINE_REGEX = Regex("^[_\u2014\u2015]{6,}$")
        private val LEADER_DOTS_RUN_REGEX = Regex("\\s*(?:\\.{3,}|(?:\\.\\s){3,})\\s*")
        private val TOC_TRAILING_PAGE_REGEX = Regex("(?:\\s+|\\.|·)(?:\\d{1,4}|[ivxlcdmIVXLCDM]{1,7})\\s*$")
        private val TOC_TRAILING_PAGE_ONLY_REGEX = Regex("^(?:\\d{1,4}|[ivxlcdmIVXLCDM]{1,7})$")
        private val DOTLESS_TOC_ENTRY_REGEX = Regex(
            "^(?:(?:\\d+(?:\\.\\d+){0,3}|[IVX]{1,4}|cap[íi]tulo\\s+\\d+)\\.?\\s+)?[A-Z\u00c0-\u00dd][^\\n]{3,95}\\s{2,}(?:\\d{1,4}|[ivxlcdm]{1,6})$",
            RegexOption.IGNORE_CASE
        )
        private val DOTLESS_TOC_RIGHT_ALIGNED_REGEX = Regex(
            "^(?:(?:\\d+(?:\\.\\d+){0,3}|[IVX]{1,4}|cap[íi]tulo\\s+\\d+)\\.?\\s+)?[A-Z\u00c0-\u00dd][^\\n]{2,95}\\s+(?:\\d{1,4}|[ivxlcdm]{1,6})$",
            RegexOption.IGNORE_CASE
        )
        private val SINGLE_INITIAL_TAIL_REGEX = Regex("(?:^|\\s)[A-Z\u00c0-\u00dd]\\.$")

        private val TOC_PAGE_TITLE_REGEX = Regex(
            "^(?:sum[áa]rio|table of contents|contents|[íi]ndice|lista de (?:figuras|tabelas|quadros|ilustra[çc][õo]es|abreviaturas(?: e siglas)?|siglas|s[íi]mbolos))$"
        )

        private val NON_TERMINAL_ABBREV_SUFFIXES = listOf(
            "et al.", "prof.", "profa.", "dr.", "dra.", "sr.", "sra.", "me.", "ma.",
            "fig.", "figs.", "tab.", "eq.", "cap.", "art.", "arts.", "inc.", "par.",
            "p.", "pp.", "v.", "vol.", "vols.", "n.", "no.", "ed.", "org.", "orgs.",
            "coord.", "cf.", "ex.", "e.g.", "i.e.", "vs.", "ca.", "aprox.", "ibid.", "op. cit."
        )

        private val MATH_OPERATORS_SET = setOf(
            '=', '+', '<', '>', '\u2211', '\u222b', '\u2208', '\u2209', '\u2264', '\u2265',
            '\u2260', '\u2248', '\u00d7', '\u2200', '\u2203', '\u2192', '\u21d2', '\u221e',
            '\u03b1', '\u03b2', '\u03b3', '\u03b4', '\u03b5', '\u03bb', '\u03bc', '\u03c3', '\u03b8', '\u03c0'
        )

        private val KNOWN_TOP_HEADINGS = setOf(
            "abstract", "resumo", "resumen", "introduction", "introdução", "introducao", "introducción",
            "background", "related work", "trabalhos relacionados", "methodology",
            "metodologia", "metodología", "results", "resultados", "discussion", "discussão", "discusión",
            "conclusions", "conclusion", "conclusão", "conclusões", "conclusiones", "considerações finais",
            "acknowledgments", "acknowledgements", "agradecimentos", "agradecimientos",
            "references", "referências", "referencias", "appendix", "apêndice", "apéndice"
        )

        private val DISSERTATION_TOP_HEADINGS = setOf(
            "sumário", "sumario", "lista de figuras", "lista de tabelas", "lista de quadros",
            "lista de abreviaturas e siglas", "lista de siglas", "prefácio", "apresentação",
            "fundamentação teórica", "fundamentacao teorica", "referencial teórico", "referencial teorico",
            "revisão de literatura", "revisao de literatura", "revisão bibliográfica", "estado da arte",
            "marco teórico", "marco conceptual", "estado del arte", "desenvolvimento", "desarrollo",
            "materiais e métodos", "procedimentos metodológicos", "análise dos dados", "análise e discussão",
            "considerações finais", "trabalhos futuros", "referências bibliográficas", "bibliografia",
            "glossário", "anexos", "apêndices"
        )

        private val PT_ENCLITIC_PRONOUNS = setOf(
            "se", "lo", "la", "los", "las", "lhe", "lhes", "nos", "vos", "me", "te", "o", "a", "os", "as"
        )

        private val PRESERVED_HYPHEN_PREFIXES = setOf(
            "e", "ex", "pré", "pre", "pós", "pos", "pró", "sub", "auto", "anti",
            "cross", "real", "open", "peer", "multi", "fine", "on", "off", "co", "non", "self", "meta", "inter",
            "recém", "além", "aquém", "sem", "vice", "pós", "infra", "ultra", "contra"
        )

        private val PRESERVED_COMPOUNDS = setOf(
            "estado-da-arte", "decision-making", "real-time", "open-source",
            "fine-tuning", "on-device", "peer-reviewed", "cross-organizational",
            "inter-organizational", "socio-technical", "long-term", "short-term",
            "pós-graduação", "pos-graduacao", "matéria-prima", "palavra-chave", "palavras-chave"
        )

        internal fun endsWithTrueSentencePunctuation(text: String): Boolean {
            if (text.isEmpty()) return false
            val trimmed = text.trimEnd('”', '"', '’', '\'', ')', ']')
            if (trimmed.isEmpty()) return false
            val last = trimmed.last()
            if (last == '?' || last == '!' || last == ':') return true
            if (last != '.') return false

            val tailLower = trimmed.lowercase()
            if (NON_TERMINAL_ABBREV_SUFFIXES.any { tailLower.endsWith(it) }) return false
            // Single uppercase initial at end of line (e.g., "João A.")
            if (SINGLE_INITIAL_TAIL_REGEX.containsMatchIn(trimmed)) return false
            return true
        }

        fun shouldKeepHyphenAcrossBreak(prevTail: String, nextHead: String, language: String): Boolean {
            val trimmedPrev = prevTail.trimEnd()
            val trimmedNext = nextHead.trimStart()
            val firstChar = trimmedNext.firstOrNull() ?: return false
            if (!firstChar.isLowerCase()) return true
            val prevWord = Regex("([a-zA-Z\u00c0-\u00ff]+)-$").find(trimmedPrev)?.groupValues?.get(1)?.lowercase()
                ?: return false
            val nextWord = Regex("^([a-zA-Z\u00c0-\u00ff]+)").find(trimmedNext)?.groupValues?.get(1)?.lowercase()
                ?: return false
            if (language.startsWith("pt") && nextWord in PT_ENCLITIC_PRONOUNS) return true
            return prevWord in PRESERVED_HYPHEN_PREFIXES || "$prevWord-$nextWord" in PRESERVED_COMPOUNDS
        }
    }
}
