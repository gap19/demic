package io.github.gap19.demic.core.pipeline

import io.github.gap19.demic.core.model.FigureAssetMeta
import io.github.gap19.demic.core.model.InlineSpan
import io.github.gap19.demic.core.model.LinkTextAnchor
import io.github.gap19.demic.core.model.ReferenceEntry
import io.github.gap19.demic.core.model.ReflowBlock
import io.github.gap19.demic.core.model.TableAssetMeta
import java.text.Normalizer

data class CitationLinkingResult(
    val blocks: List<ReflowBlock>,
    val references: Map<String, ReferenceEntry>,
    val linkedCitationCount: Int
)

class CitationAndReferenceLinker {

    private data class LinkHint(val text: String, val refId: String)

    private data class Segment(val start: Int, val end: Int, val span: InlineSpan)

    private data class Candidate(
        val start: Int,
        val end: Int,
        val refIds: List<String>,
        val assetId: String?,
        val superscript: Boolean = false
    ) {
        val isCitation: Boolean get() = assetId == null
    }

    fun linkAll(
        rawBlocks: List<ReflowBlock>,
        linkAnchors: List<LinkTextAnchor>,
        figures: List<FigureAssetMeta>,
        tables: List<TableAssetMeta>
    ): CitationLinkingResult {
        val refEntries = LinkedHashMap<String, ReferenceEntry>()
        val byNumber = mutableMapOf<String, String>()
        val byAuthorYear = mutableMapOf<String, MutableList<String>>()
        val refPositions = mutableMapOf<Int, MutableList<Pair<Float, String>>>()

        // 1. Index bibliography entries by number, author and year, and page position
        for (block in rawBlocks) {
            if (block !is ReflowBlock.ReferenceItem) continue
            val numericKey = extractNumericKey(block.label, block.text)
            val authorYearKeys = extractAuthorYearKeys(block.text)
            val entry = ReferenceEntry(
                id = block.refId,
                numericKey = numericKey,
                authorYearKeys = authorYearKeys,
                rawText = block.text,
                sourcePage = block.sourcePage,
                anchorId = block.anchorId
            )
            refEntries[entry.id] = entry
            if (numericKey != null) byNumber.putIfAbsent(numericKey, entry.id)
            for (ay in authorYearKeys) byAuthorYear.getOrPut(ay) { mutableListOf() }.add(entry.id)
            refPositions.getOrPut(block.sourcePage) { mutableListOf() }.add(block.yNorm to entry.id)
        }
        refPositions.values.forEach { list -> list.sortBy { it.first } }

        // 2. Resolve native PDF link destinations (hyperref) to bibliography entries
        val hintsByPage = mutableMapOf<Int, MutableList<LinkHint>>()
        for (anchor in linkAnchors) {
            val candidates = refPositions[anchor.targetPageIndex] ?: continue
            val targetY = anchor.targetYNorm
            val refId = if (targetY == null) {
                if (candidates.size == 1) candidates.first().second else null
            } else {
                candidates.lastOrNull { it.first >= 0f && it.first <= targetY + 0.03f }?.second
                    ?: candidates.first().second
            } ?: continue
            val text = anchor.text.trim()
            if (text.isEmpty()) continue
            hintsByPage.getOrPut(anchor.sourcePage) { mutableListOf() }.add(LinkHint(text, refId))
        }

        // 3. Figure and table lookup
        val assetLookup = mutableMapOf<String, String>()
        for (fig in figures) {
            val num = Regex("\\d+").find(fig.label)?.value ?: continue
            assetLookup.putIfAbsent("fig:$num", fig.id)
        }
        for (tbl in tables) {
            val num = Regex("\\d+").find(tbl.label)?.value ?: continue
            assetLookup.putIfAbsent("tbl:$num", tbl.id)
        }

        // 4. Link paragraphs, blockquotes, and footnotes over their concatenated text, across style boundaries
        var linkedCount = 0
        val linkedBlocks = rawBlocks.map { block ->
            when (block) {
                is ReflowBlock.Paragraph -> {
                    val hints = hintsByPage[block.sourcePage].orEmpty() + hintsByPage[block.sourcePage + 1].orEmpty()
                    val (spans, count) = linkParagraph(block.spans, byNumber, byAuthorYear, assetLookup, hints)
                    linkedCount += count
                    block.copy(spans = spans)
                }
                is ReflowBlock.BlockQuote -> {
                    val hints = hintsByPage[block.sourcePage].orEmpty() + hintsByPage[block.sourcePage + 1].orEmpty()
                    val (spans, count) = linkParagraph(block.spans, byNumber, byAuthorYear, assetLookup, hints)
                    linkedCount += count
                    block.copy(spans = spans)
                }
                is ReflowBlock.Footnote -> {
                    val hints = hintsByPage[block.sourcePage].orEmpty()
                    val (spans, count) = linkParagraph(block.spans, byNumber, byAuthorYear, assetLookup, hints)
                    linkedCount += count
                    block.copy(spans = spans)
                }
                else -> block
            }
        }

        return CitationLinkingResult(linkedBlocks, refEntries, linkedCount)
    }

    private fun linkParagraph(
        spans: List<InlineSpan>,
        byNumber: Map<String, String>,
        byAuthorYear: Map<String, List<String>>,
        assetLookup: Map<String, String>,
        hints: List<LinkHint>
    ): Pair<List<InlineSpan>, Int> {
        if (spans.isEmpty()) return spans to 0

        val segments = ArrayList<Segment>(spans.size)
        val sb = StringBuilder()
        for (span in spans) {
            val t = spanText(span)
            segments.add(Segment(sb.length, sb.length + t.length, span))
            sb.append(t)
        }
        val text = sb.toString()
        if (text.isBlank()) return spans to 0

        val candidates = mutableListOf<Candidate>()

        fun resolveWithHints(candText: String, fallback: List<String>): List<String> {
            if (fallback.isNotEmpty() || hints.isEmpty()) return fallback
            return hints
                .filter { h -> candText.contains(h.text) && (h.text.length >= 2 || h.text.all { it.isDigit() }) }
                .map { it.refId }
                .distinct()
        }

        // A. Numeric bracket citations: [1], [12, 15], [3-6]
        for (m in NUMERIC_BRACKET_REGEX.findAll(text)) {
            val ids = resolveWithHints(m.value, expandNumericCitation(m.groupValues[1], byNumber))
            if (ids.isNotEmpty()) candidates.add(Candidate(m.range.first, m.range.last + 1, ids, null))
        }

        // B. SBC bracket author-year citations and C. APA / ABNT parenthetical citations
        for (regex in listOf(SBC_BRACKET_AUTHOR_YEAR_REGEX, PAREN_AUTHOR_YEAR_REGEX)) {
            for (m in regex.findAll(text)) {
                val ids = resolveWithHints(m.value, resolveAuthorYearCluster(m.groupValues[1], byAuthorYear))
                if (ids.isNotEmpty()) candidates.add(Candidate(m.range.first, m.range.last + 1, ids, null))
            }
        }

        // D. Narrative citations: "Diirr et al. (2022)"
        for (m in NARRATIVE_AUTHOR_YEAR_REGEX.findAll(text)) {
            val surname = normalizeSurname(m.groupValues[1])
            val ids = resolveWithHints(m.value, byAuthorYear["$surname|${m.groupValues[2]}"].orEmpty())
            if (ids.isNotEmpty()) candidates.add(Candidate(m.range.first, m.range.last + 1, ids, null))
        }

        // E. Inline figure and table references
        if (assetLookup.isNotEmpty()) {
            for (m in INLINE_ASSET_REF_REGEX.findAll(text)) {
                val kindWord = m.groupValues[1].lowercase()
                val key = if (kindWord.startsWith("tab")) "tbl:${m.groupValues[2]}" else "fig:${m.groupValues[2]}"
                val assetId = assetLookup[key] ?: continue
                candidates.add(Candidate(m.range.first, m.range.last + 1, emptyList(), assetId))
            }
        }

        // F. Superscript numeric citations backed by native PDF links (Nature, Elsevier styles)
        if (hints.isNotEmpty()) {
            for (seg in segments) {
                if (seg.span !is InlineSpan.Superscript) continue
                val supText = seg.span.text.trim()
                if (!SUPERSCRIPT_CITE_REGEX.matches(supText)) continue
                val numbers = supText.split(Regex("[^0-9]+")).filter { it.isNotEmpty() }.toSet()
                val ids = hints.filter { h -> h.text.trim() == supText || h.text.trim() in numbers }.map { it.refId }.distinct()
                if (ids.isNotEmpty()) candidates.add(Candidate(seg.start, seg.end, ids, null, superscript = true))
            }
        }

        if (candidates.isEmpty()) return spans to 0

        // Accept only candidates that cover prose styles (or exactly one superscript segment)
        val accepted = candidates
            .filter { cand ->
                val covered = segments.filter { it.end > cand.start && it.start < cand.end }
                if (cand.superscript) {
                    covered.size == 1
                } else {
                    covered.all { it.span is InlineSpan.Plain || it.span is InlineSpan.Italic || it.span is InlineSpan.Bold }
                }
            }
            .sortedWith(compareBy<Candidate> { it.start }.thenByDescending { it.end - it.start })

        val out = mutableListOf<InlineSpan>()
        var cursor = 0
        var citationCount = 0

        fun emitRange(from: Int, to: Int) {
            if (to <= from) return
            for (seg in segments) {
                if (seg.end <= from || seg.start >= to) continue
                val s = maxOf(seg.start, from) - seg.start
                val e = minOf(seg.end, to) - seg.start
                val full = spanText(seg.span)
                if (s == 0 && e == full.length) out.add(seg.span) else out.add(replaceSpanText(seg.span, full.substring(s, e)))
            }
        }

        for (cand in accepted) {
            if (cand.start < cursor) continue
            emitRange(cursor, cand.start)
            val candText = text.substring(cand.start, cand.end)
            if (cand.assetId != null) {
                out.add(InlineSpan.FigureRef(candText, cand.assetId))
            } else {
                out.add(InlineSpan.CitationLink(candText, cand.refIds, cand.superscript))
                citationCount++
            }
            cursor = cand.end
        }
        emitRange(cursor, text.length)
        return out to citationCount
    }

    private fun expandNumericCitation(inner: String, byNumber: Map<String, String>): List<String> {
        if (byNumber.isEmpty()) return emptyList()
        val ids = LinkedHashSet<String>()
        for (rawPart in inner.split(Regex("[,;]"))) {
            val part = rawPart.trim()
            val rangeMatch = Regex("^(\\d{1,3})\\s*[\\-\\u2013\\u2014]\\s*(\\d{1,3})$").find(part)
            if (rangeMatch != null) {
                val a = rangeMatch.groupValues[1].toIntOrNull() ?: continue
                val b = rangeMatch.groupValues[2].toIntOrNull() ?: continue
                if (b >= a && b - a <= 12) {
                    for (n in a..b) byNumber[n.toString()]?.let { ids.add(it) }
                }
            } else {
                byNumber[part]?.let { ids.add(it) }
            }
        }
        return ids.toList()
    }

    private fun resolveAuthorYearCluster(inner: String, byAuthorYear: Map<String, List<String>>): List<String> {
        if (byAuthorYear.isEmpty()) return emptyList()
        val ids = LinkedHashSet<String>()
        for (sub in inner.split(';')) {
            val cleaned = sub.trim()
            val years = YEAR_REGEX.findAll(cleaned).map { it.value }.toList()
            if (years.isEmpty()) continue
            val authorPart = cleaned.substringBefore(years.first()).trim(' ', ',', '.', ';')
            val firstSurname = extractFirstAuthorSurnameFromCitation(authorPart) ?: continue
            for (y in years) byAuthorYear["$firstSurname|$y"]?.let { ids.addAll(it) }
        }
        return ids.toList()
    }

    private fun extractFirstAuthorSurnameFromCitation(authorPart: String): String? {
        val stripped = authorPart
            .replace(Regex("^(?:e\\.g\\.,?|cf\\.,?|see|apud|ver)\\s+", RegexOption.IGNORE_CASE), "")
            .trim()
        val firstToken = Regex("([A-Za-z\u00c0-\u00ff'-]{2,})").find(stripped)?.groupValues?.get(1) ?: return null
        return normalizeSurname(firstToken)
    }

    private fun extractNumericKey(label: String?, rawText: String): String? {
        val fromLabel = label?.let { Regex("\\d{1,3}").find(it)?.value }
        if (fromLabel != null) return fromLabel
        val leading = Regex("^(?:\\[(\\d{1,3})\\]|(\\d{1,3})\\.\\s+)").find(rawText.trim())
        return leading?.let { it.groupValues[1].ifEmpty { it.groupValues[2] } }
    }

    private fun extractAuthorYearKeys(rawText: String): List<String> {
        val cleaned = rawText.replace(Regex("^(?:\\[\\d{1,3}\\]|\\d{1,3}\\.)\\s*"), "").trim()
        val years = YEAR_REGEX.findAll(cleaned).map { it.value }.distinct().take(2).toList()
        if (years.isEmpty()) return emptyList()

        val head = cleaned.take(90)
        val surnames = LinkedHashSet<String>()

        // Pattern 1: "Surname, A." or "SURNAME, A." (ABNT / SBC / APA), including hyphenated surnames
        Regex("^([A-Z\u00c0-\u00dd][A-Za-z\u00c0-\u00ff'-]{1,32})(?:\\s+[A-Z\u00c0-\u00dd][A-Za-z\u00c0-\u00ff'-]{1,24})?\\s*,").find(head)?.let {
            val words = it.groupValues[1].split(' ')
            addSurnameVariants(surnames, words.first())
            if (words.size > 1) addSurnameVariants(surnames, words.last())
        }

        // Pattern 2: "First Surname and ..." (IEEE / ACM)
        val beforeFirstCommaOrAnd = head.substringBefore(',').substringBefore(" and ").substringBefore(" e ").trim()
        val tokens = beforeFirstCommaOrAnd.split(Regex("\\s+")).filter { it.length >= 2 && it.any { c -> c.isLetter() } }
        if (tokens.isNotEmpty()) {
            addSurnameVariants(surnames, tokens.last().trimEnd('.'))
            addSurnameVariants(surnames, tokens.first().trimEnd('.'))
        }

        // Pattern 3: institutional acronyms (SBC, ISO, IEEE, UNIRIO)
        Regex("^([A-Z]{2,10})\\b").find(head)?.let { surnames.add(it.groupValues[1].lowercase()) }

        val keys = mutableListOf<String>()
        for (s in surnames) {
            if (s.length >= 2) for (y in years) keys.add("$s|$y")
        }
        return keys.distinct()
    }

    private fun addSurnameVariants(target: MutableSet<String>, raw: String) {
        val cleaned = raw.trim().trimEnd('.')
        val fullNorm = normalizeSurname(cleaned)
        if (fullNorm.length >= 2) target.add(fullNorm)
        if (cleaned.contains('-')) {
            val firstPart = normalizeSurname(cleaned.substringBefore('-'))
            if (firstPart.length >= 2) target.add(firstPart)
        }
    }

    private fun normalizeSurname(raw: String): String {
        val decomposed = Normalizer.normalize(raw.lowercase().trim(), Normalizer.Form.NFD)
        return decomposed.replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "").replace(Regex("[^a-z]"), "")
    }

    companion object {
        private val YEAR_REGEX = Regex("\\b(?:19|20)\\d{2}\\b")
        private val NUMERIC_BRACKET_REGEX = Regex("\\[(\\d{1,3}(?:\\s*(?:,|;|\\-|\\u2013|\\u2014)\\s*\\d{1,3})*)\\]")
        private val SBC_BRACKET_AUTHOR_YEAR_REGEX = Regex("\\[([A-Z\u00c0-\u00dd][^\\]\\n]{2,110}?\\b(?:19|20)\\d{2}[a-z]?(?:\\s*;\\s*[^\\]\\n]{2,110}?\\b(?:19|20)\\d{2}[a-z]?)*)\\]")
        private val PAREN_AUTHOR_YEAR_REGEX = Regex("\\(([A-Z\u00c0-\u00dd][^\\)\\n]{2,130}?\\b(?:19|20)\\d{2}[a-z]?(?:\\s*;\\s*[^\\)\\n]{2,130}?\\b(?:19|20)\\d{2}[a-z]?)*)\\)")
        private val NARRATIVE_AUTHOR_YEAR_REGEX = Regex("\\b([A-Z\u00c0-\u00dd][a-z\u00e0-\u00ff'-]{2,25})(?:\\s+et\\s+al\\.|\\s+(?:and|e|&)\\s+[A-Z\u00c0-\u00dd][a-z\u00e0-\u00ff'-]{2,25})?\\s*\\(((?:19|20)\\d{2})[a-z]?\\)")
        private val INLINE_ASSET_REF_REGEX = Regex("\\b(Figures?|Figs?\\.|Figuras?|Tables?|Tabelas?)\\s+(\\d{1,2})\\b")
        private val SUPERSCRIPT_CITE_REGEX = Regex("^\\d{1,3}(?:\\s*[,\\-\\u2013]\\s*\\d{1,3})*$")

        fun spanText(span: InlineSpan): String = when (span) {
            is InlineSpan.Plain -> span.text
            is InlineSpan.Bold -> span.text
            is InlineSpan.Italic -> span.text
            is InlineSpan.Superscript -> span.text
            is InlineSpan.Subscript -> span.text
            is InlineSpan.MathVar -> span.text
            is InlineSpan.CitationLink -> span.text
            is InlineSpan.FigureRef -> span.text
        }

        fun replaceSpanText(span: InlineSpan, newText: String): InlineSpan = when (span) {
            is InlineSpan.Plain -> span.copy(text = newText)
            is InlineSpan.Bold -> span.copy(text = newText)
            is InlineSpan.Italic -> span.copy(text = newText)
            is InlineSpan.Superscript -> span.copy(text = newText)
            is InlineSpan.Subscript -> span.copy(text = newText)
            is InlineSpan.MathVar -> span.copy(text = newText)
            is InlineSpan.CitationLink -> span.copy(text = newText)
            is InlineSpan.FigureRef -> span.copy(text = newText)
        }
    }
}
