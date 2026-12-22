package io.github.gap19.demic.core.pipeline

import io.github.gap19.demic.core.model.GlyphPosition
import io.github.gap19.demic.core.model.GlyphSpacing
import io.github.gap19.demic.core.model.InlineSpan
import io.github.gap19.demic.core.model.NormalizedRect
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
        inReferencesInitially: Boolean
    ): Pair<List<DraftBlock>, Boolean> {
        val lines = layout.orderedLines
        val consumedByVisual = visuals.flatMap { it.consumedLineIndices }.toSet()
        val visualsByAnchor = visuals.groupBy { it.anchorLineIndex }
        val emittedVisuals = mutableSetOf<Int>()

        val blocks = mutableListOf<DraftBlock>()
        val paraBuffer = mutableListOf<TextLineSegment>()
        var inReferences = inReferencesInitially
        var nextParaIsAbstract = false

        fun flushParagraph() {
            if (paraBuffer.isEmpty()) return
            val mergedSpans = buildMergedSpans(paraBuffer, language)
            val plain = spansToPlainText(mergedSpans).trim()
            if (plain.isNotEmpty()) {
                val first = paraBuffer.first()
                blocks.add(
                    DraftBlock.Paragraph(
                        sourcePage = layout.pageIndex,
                        spans = mergedSpans,
                        isAbstract = nextParaIsAbstract,
                        isReferenceItem = inReferences && !nextParaIsAbstract,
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

            val line = lines[i]
            val trimmed = line.text.trim()
            if (trimmed.isEmpty()) {
                i++
                continue
            }

            // 1. Check Display Equation block (only outside references section)
            if (!inReferences && isDisplayEquationLine(line, lines, i, bodyFontSize, consumedByVisual)) {
                flushParagraph()
                val eqLines = mutableListOf(line)
                var j = i + 1
                while (j < lines.size && j !in consumedByVisual && eqLines.size < 4) {
                    val next = lines[j]
                    val sameCol = next.columnIndex == line.columnIndex
                    val closeY = (next.y0 - eqLines.last().y1) <= bodyFontSize * 1.15f
                    if (sameCol && closeY && isDisplayEquationContinuation(next, bodyFontSize)) {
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
            val headingLevel = detectHeadingLevel(line, lines, i, bodyFontSize, inReferences)
            if (headingLevel != null) {
                flushParagraph()
                val headingText = collectHeadingText(lines, i, bodyFontSize, consumedByVisual)
                val isRefHeading = isReferencesHeading(headingText.first)
                if (isRefHeading) {
                    inReferences = true
                }
                nextParaIsAbstract = isAbstractHeading(headingText.first)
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

            // 3. Regular text line: decide whether it continues current paragraph or starts a new one
            if (paraBuffer.isNotEmpty() && shouldStartNewParagraph(paraBuffer.last(), line, bodyFontSize, inReferences)) {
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

        return blocks to inReferences
    }

    private fun shouldStartNewParagraph(
        prev: TextLineSegment,
        cur: TextLineSegment,
        bodyFont: Float,
        inReferences: Boolean
    ): Boolean {
        if (cur.columnIndex != prev.columnIndex) {
            // Across column break inside same page: only split if previous ended cleanly with sentence punctuation
            val prevText = prev.text.trim()
            if (inReferences) {
                return REFERENCE_START_REGEX.containsMatchIn(cur.text.trim())
            }
            val prevEndedHyphen = prevText.endsWith("-")
            val curStartsLower = cur.text.trim().firstOrNull()?.isLowerCase() == true
            if (prevEndedHyphen || curStartsLower) return false
            val curIndented = (cur.x0 - cur.columnLeftX) > bodyFont * 0.75f
            return curIndented || (prevText.endsWith(".") && cur.text.trim().firstOrNull()?.isUpperCase() == true && (cur.x0 - cur.columnLeftX) > bodyFont * 0.4f)
        }

        val prevText = prev.text.trim()
        val curText = cur.text.trim()

        val baselineGap = cur.baselineY - prev.baselineY
        val prevEndedHyphen = prevText.endsWith("-") && !prevText.endsWith("--")
        val paragraphGapThreshold = if (prevEndedHyphen) bodyFont * 2.1f else bodyFont * 1.65f
        if (baselineGap > paragraphGapThreshold) return true

        if (prevEndedHyphen && curText.firstOrNull()?.isLowerCase() == true) {
            return false
        }

        if (inReferences) {
            if (REFERENCE_START_REGEX.containsMatchIn(curText)) return true
            // Hanging indent detection in alphabetical ABNT/SBC/APA bibliographies
            val hangingOutdent = prev.x0 - cur.x0
            if (hangingOutdent > bodyFont * 0.55f) return true
            if (baselineGap > bodyFont * 1.48f) return true
            return false
        }

        // Bullet or numbered list item
        if (BULLET_START_REGEX.containsMatchIn(curText)) return true

        // First-line indentation in prose
        val indentDelta = cur.x0 - cur.columnLeftX
        val prevIndent = prev.x0 - prev.columnLeftX
        if (indentDelta > bodyFont * 0.78f && indentDelta - prevIndent > bodyFont * 0.45f) {
            return true
        }

        // Previous line stopped well short of right column edge and ended with terminal punctuation
        val colWidth = (prev.columnRightX - prev.columnLeftX).coerceAtLeast(1f)
        val prevFillRatio = (prev.x1 - prev.columnLeftX) / colWidth
        val endsTerminal = prevText.endsWith(".") || prevText.endsWith("?") || prevText.endsWith("!") || prevText.endsWith(":")
        if (endsTerminal && prevFillRatio < 0.76f && curText.firstOrNull()?.isUpperCase() == true) {
            return true
        }

        return false
    }

    private fun detectHeadingLevel(
        line: TextLineSegment,
        lines: List<TextLineSegment>,
        index: Int,
        bodyFont: Float,
        inReferences: Boolean
    ): Int? {
        val text = line.text.trim()
        if (text.length < 3 || text.length > 135) return null
        if (text.endsWith(",") || text.endsWith(";")) return null
        if (inReferences && !isAppendixOrPostRefHeading(text)) return null

        val low = text.lowercase().trimEnd('.', ':')

        if (isReferencesHeading(text)) {
            if (line.boldRatio >= 0.2f || line.medianFontSize >= bodyFont * 0.88f || text == text.uppercase()) {
                return 1
            }
        }

        if (isAbstractHeading(text) || low in KNOWN_TOP_HEADINGS) {
            if (line.boldRatio >= 0.35f || line.medianFontSize >= bodyFont * 1.00f || text == text.uppercase()) {
                return 1
            }
        }

        // Numbered academic headings: "1. Introduction", "2.1 Related Work", "2.1.3 Metrics", "III. EVALUATION"
        val numberedMatch = NUMBERED_HEADING_REGEX.find(text)
        if (numberedMatch != null) {
            val numberPart = numberedMatch.groupValues[1].trimEnd('.')
            val titlePart = numberedMatch.groupValues[2].trim()
            if (titlePart.length in 2..110 && !titlePart.startsWith("http") && (line.boldRatio >= 0.35f || line.medianFontSize >= bodyFont * 1.04f || titlePart == titlePart.uppercase())) {
                val depth = numberPart.split('.').size.coerceIn(1, 3)
                return depth
            }
        }

        // Unnumbered clearly larger/bold standalone heading separated vertically
        if (line.medianFontSize >= bodyFont * 1.24f && line.boldRatio >= 0.5f && text.length <= 95 && !text.endsWith(".")) {
            val prevGapOk = index == 0 || lines[index - 1].columnIndex != line.columnIndex || (line.y0 - lines[index - 1].y1) >= bodyFont * 0.45f
            if (prevGapOk) return 1
        }

        return null
    }

    private fun collectHeadingText(
        lines: List<TextLineSegment>,
        startIndex: Int,
        bodyFont: Float,
        consumed: Set<Int>
    ): Pair<String, Int> {
        val start = lines[startIndex]
        val parts = mutableListOf(start.text.trim())
        var idx = startIndex + 1
        while (idx < lines.size && idx !in consumed && parts.size < 3) {
            val cur = lines[idx]
            val prev = lines[idx - 1]
            if (cur.columnIndex != start.columnIndex) break
            val gap = cur.y0 - prev.y1
            val sameStyle = abs(cur.medianFontSize - start.medianFontSize) <= 1.0f && abs(cur.boldRatio - start.boldRatio) <= 0.35f
            if (gap <= bodyFont * 0.7f && sameStyle && cur.text.trim().length <= 80 && !NUMBERED_HEADING_REGEX.containsMatchIn(cur.text.trim())) {
                parts.add(cur.text.trim())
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

    private fun buildMergedSpans(lines: List<TextLineSegment>, language: String): List<InlineSpan> {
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
                            prevText.dropLast(1)
                        )
                    }
                    LineJoinMode.KEEP_HYPHEN_NO_SPACE -> {
                        // Keep trailing hyphen and attach directly with no space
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

        return coalesceSpans(rawSpans)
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
                g.isMathFont -> InlineSpan.MathVar(ch)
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
        val low = text.lowercase().replace(Regex("^[0-9ivx.]+\\s*"), "").trimEnd('.', ':').trim()
        return low == "references" ||
            low == "referências" ||
            low == "referencias" ||
            low == "referências bibliográficas" ||
            low == "referencias bibliograficas" ||
            low == "bibliografia" ||
            low == "bibliography"
    }

    private fun isAbstractHeading(text: String): Boolean {
        val low = text.lowercase().trimEnd('.', ':').trim()
        return low == "abstract" || low == "resumo"
    }

    private fun isAppendixOrPostRefHeading(text: String): Boolean {
        val low = text.lowercase()
        return low.startsWith("appendix") || low.startsWith("apêndice") || low.startsWith("apendice") || low.startsWith("anexo")
    }

    companion object {
        private val NUMBERED_HEADING_REGEX = Regex("^((?:\\d+(?:\\.\\d+){0,2}|[IVX]{1,4})\\.?)\\s+([A-Z\u00c0-\u00dd].+)$")
        private val EQ_NUMBER_TAIL_REGEX = Regex("\\((\\d+(?:\\.\\d+)?)\\)\\s*$")
        private val REFERENCE_START_REGEX = Regex("^(?:\\[\\d{1,3}\\]|\\d{1,3}\\.\\s+[A-Z\u00c0-\u00dd])")
        private val BULLET_START_REGEX = Regex("^(?:[\u2022\u25aa\u25cf\u25e6]|\\([a-z0-9]\\)|[a-z]\\)\\s+)")

        private val MATH_OPERATORS_SET = setOf(
            '=', '+', '<', '>', '\u2211', '\u222b', '\u2208', '\u2209', '\u2264', '\u2265',
            '\u2260', '\u2248', '\u00d7', '\u2200', '\u2203', '\u2192', '\u21d2', '\u221e',
            '\u03b1', '\u03b2', '\u03b3', '\u03b4', '\u03b5', '\u03bb', '\u03bc', '\u03c3', '\u03b8', '\u03c0'
        )

        private val KNOWN_TOP_HEADINGS = setOf(
            "abstract", "resumo", "introduction", "introdução", "introducao",
            "background", "related work", "trabalhos relacionados", "methodology",
            "metodologia", "results", "resultados", "discussion", "discussão",
            "conclusions", "conclusion", "conclusão", "conclusões", "considerações finais",
            "acknowledgments", "acknowledgements", "agradecimentos",
            "references", "referências", "referencias", "appendix", "apêndice"
        )

        private val PT_ENCLITIC_PRONOUNS = setOf(
            "se", "lo", "la", "los", "las", "lhe", "lhes", "nos", "vos", "me", "te", "o", "a", "os", "as"
        )

        private val PRESERVED_HYPHEN_PREFIXES = setOf(
            "e", "ex", "pré", "pre", "pós", "pos", "pró", "sub", "auto", "anti",
            "cross", "real", "open", "peer", "multi", "fine", "on", "off", "co", "non", "self", "meta", "inter"
        )

        private val PRESERVED_COMPOUNDS = setOf(
            "estado-da-arte", "decision-making", "real-time", "open-source",
            "fine-tuning", "on-device", "peer-reviewed", "cross-organizational",
            "inter-organizational", "socio-technical", "long-term", "short-term"
        )

        fun shouldKeepHyphenAcrossBreak(prevTail: String, nextHead: String, language: String): Boolean {
            val trimmedPrev = prevTail.trimEnd()
            val trimmedNext = nextHead.trimStart()
            val firstChar = trimmedNext.firstOrNull() ?: return false
            if (!firstChar.isLowerCase()) return true
            val prevWord = Regex("([a-zA-Z\u00c0-\u00ff]+)-$").find(trimmedPrev)?.groupValues?.get(1)?.lowercase()
                ?: return false
            val nextWord = Regex("^([a-zA-Z\u00c0-\u00ff]+)").find(trimmedNext)?.groupValues?.get(1)?.lowercase()
                ?: return false
            if (language == "pt-BR" && nextWord in PT_ENCLITIC_PRONOUNS) return true
            return prevWord in PRESERVED_HYPHEN_PREFIXES || "$prevWord-$nextWord" in PRESERVED_COMPOUNDS
        }
    }
}
