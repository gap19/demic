package io.github.gap19.demic.core.pipeline

import io.github.gap19.demic.core.model.FigureAssetMeta
import io.github.gap19.demic.core.model.InlineSpan
import io.github.gap19.demic.core.model.PdfInternalLink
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

    fun linkAll(
        rawBlocks: List<ReflowBlock>,
        pageLinks: Map<Int, List<PdfInternalLink>>,
        figures: List<FigureAssetMeta>,
        tables: List<TableAssetMeta>
    ): CitationLinkingResult {
        val refEntries = LinkedHashMap<String, ReferenceEntry>()
        val byNumber = mutableMapOf<String, String>()
        val byAuthorYear = mutableMapOf<String, MutableList<String>>()
        val refPageOrder = mutableMapOf<Int, MutableList<ReferenceEntry>>()

        // 1. Collect all ReferenceItem blocks and index them by number and author+year
        for (block in rawBlocks) {
            if (block is ReflowBlock.ReferenceItem) {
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
                if (numericKey != null) {
                    byNumber.putIfAbsent(numericKey, entry.id)
                }
                for (ay in authorYearKeys) {
                    byAuthorYear.getOrPut(ay) { mutableListOf() }.add(entry.id)
                }
                refPageOrder.getOrPut(entry.sourcePage) { mutableListOf() }.add(entry)
            }
        }

        // Index pages that host bibliography entries from native PDF internal links (e.g. hyperref)
        val refPageTargets = mutableSetOf<Int>()
        for (links in pageLinks.values) {
            for (link in links) {
                val targetPage = link.targetPageIndex ?: continue
                if (targetPage in refPageOrder) {
                    refPageTargets.add(targetPage)
                }
            }
        }
        val allowLooseAuthorYearMatch = refPageTargets.isNotEmpty() || byAuthorYear.isNotEmpty()

        // Build asset lookup map ("figure 1" -> fig_1, "table 2" -> tbl_2, etc.)
        val assetLookup = mutableMapOf<String, String>()
        for (fig in figures) {
            val num = Regex("\\d+").find(fig.label)?.value ?: continue
            assetLookup["fig:$num"] = fig.id
        }
        for (tbl in tables) {
            val num = Regex("\\d+").find(tbl.label)?.value ?: continue
            assetLookup["tbl:$num"] = tbl.id
        }

        // 2. Link inline spans across body paragraphs
        var linkedCount = 0
        val linkedBlocks = rawBlocks.map { block ->
            if (block !is ReflowBlock.Paragraph) return@map block
            val newSpans = mutableListOf<InlineSpan>()
            for (span in block.spans) {
                if (span !is InlineSpan.Plain) {
                    newSpans.add(span)
                    continue
                }
                val (rewritten, count) = linkPlainText(span.text, byNumber, byAuthorYear, assetLookup, allowLooseAuthorYearMatch)
                linkedCount += count
                newSpans.addAll(rewritten)
            }
            block.copy(spans = newSpans)
        }

        return CitationLinkingResult(
            blocks = linkedBlocks,
            references = refEntries,
            linkedCitationCount = linkedCount
        )
    }

    private fun linkPlainText(
        text: String,
        byNumber: Map<String, String>,
        byAuthorYear: Map<String, List<String>>,
        assetLookup: Map<String, String>,
        allowLooseAuthorYearMatch: Boolean
    ): Pair<List<InlineSpan>, Int> {
        if (text.isEmpty()) return listOf(InlineSpan.Plain(text)) to 0

        data class MatchSpan(val start: Int, val end: Int, val span: InlineSpan, val isCitation: Boolean)

        val candidates = mutableListOf<MatchSpan>()

        // A. Numeric bracket citations: [1], [12, 15], [3-6]
        if (byNumber.isNotEmpty()) {
            for (m in NUMERIC_BRACKET_REGEX.findAll(text)) {
                val ids = expandNumericCitation(m.groupValues[1], byNumber)
                if (ids.isNotEmpty()) {
                    candidates.add(MatchSpan(m.range.first, m.range.last + 1, InlineSpan.CitationLink(m.value, ids), true))
                }
            }
        }

        // B. SBC square-bracket author-year citations: [Diirr et al. 2022], [Diirr e Cappelli 2019]
        if (allowLooseAuthorYearMatch && byAuthorYear.isNotEmpty()) {
            for (m in SBC_BRACKET_AUTHOR_YEAR_REGEX.findAll(text)) {
                val ids = resolveAuthorYearCluster(m.groupValues[1], byAuthorYear)
                if (ids.isNotEmpty()) {
                    candidates.add(MatchSpan(m.range.first, m.range.last + 1, InlineSpan.CitationLink(m.value, ids), true))
                }
            }

            // C. APA / ABNT parenthetical citations: (Lumineau et al., 2021), (SILVA; SOUZA, 2022)
            for (m in PAREN_AUTHOR_YEAR_REGEX.findAll(text)) {
                val ids = resolveAuthorYearCluster(m.groupValues[1], byAuthorYear)
                if (ids.isNotEmpty()) {
                    candidates.add(MatchSpan(m.range.first, m.range.last + 1, InlineSpan.CitationLink(m.value, ids), true))
                }
            }

            // D. Narrative citations: "Diirr et al. (2022)" or "Androulaki et al. (2018)"
            for (m in NARRATIVE_AUTHOR_YEAR_REGEX.findAll(text)) {
                val surname = normalizeSurname(m.groupValues[1])
                val year = m.groupValues[2]
                val ids = byAuthorYear["$surname|$year"].orEmpty()
                if (ids.isNotEmpty()) {
                    candidates.add(MatchSpan(m.range.first, m.range.last + 1, InlineSpan.CitationLink(m.value, ids), true))
                }
            }
        }

        // E. Inline Figure / Table references
        if (assetLookup.isNotEmpty()) {
            for (m in INLINE_ASSET_REF_REGEX.findAll(text)) {
                val kindWord = m.groupValues[1].lowercase()
                val num = m.groupValues[2]
                val key = if (kindWord.startsWith("tab")) "tbl:$num" else "fig:$num"
                val assetId = assetLookup[key]
                if (assetId != null) {
                    candidates.add(MatchSpan(m.range.first, m.range.last + 1, InlineSpan.FigureRef(m.value, assetId), false))
                }
            }
        }

        if (candidates.isEmpty()) return listOf(InlineSpan.Plain(text)) to 0

        val sorted = candidates.sortedWith(compareBy<MatchSpan> { it.start }.thenByDescending { it.end - it.start })
        val result = mutableListOf<InlineSpan>()
        var cursor = 0
        var citationCount = 0

        for (cand in sorted) {
            if (cand.start < cursor) continue
            if (cand.start > cursor) {
                result.add(InlineSpan.Plain(text.substring(cursor, cand.start)))
            }
            result.add(cand.span)
            if (cand.isCitation) citationCount++
            cursor = cand.end
        }
        if (cursor < text.length) {
            result.add(InlineSpan.Plain(text.substring(cursor)))
        }
        return result to citationCount
    }

    private fun expandNumericCitation(inner: String, byNumber: Map<String, String>): List<String> {
        val ids = LinkedHashSet<String>()
        val parts = inner.split(Regex("[,;]"))
        for (rawPart in parts) {
            val part = rawPart.trim()
            val rangeMatch = Regex("^(\\d{1,3})\\s*[\\-\\u2013\\u2014]\\s*(\\d{1,3})$").find(part)
            if (rangeMatch != null) {
                val a = rangeMatch.groupValues[1].toIntOrNull() ?: continue
                val b = rangeMatch.groupValues[2].toIntOrNull() ?: continue
                if (b >= a && b - a <= 12) {
                    for (n in a..b) {
                        byNumber[n.toString()]?.let { ids.add(it) }
                    }
                }
            } else {
                byNumber[part]?.let { ids.add(it) }
            }
        }
        return ids.toList()
    }

    private fun resolveAuthorYearCluster(inner: String, byAuthorYear: Map<String, List<String>>): List<String> {
        val ids = LinkedHashSet<String>()
        val subCitations = inner.split(';')
        for (sub in subCitations) {
            val cleaned = sub.trim()
            val years = YEAR_REGEX.findAll(cleaned).map { it.value }.toList()
            if (years.isEmpty()) continue
            val authorPart = cleaned.substringBefore(years.first()).trim(' ', ',', '.', ';')
            val firstSurname = extractFirstAuthorSurnameFromCitation(authorPart) ?: continue
            for (y in years) {
                byAuthorYear["$firstSurname|$y"]?.let { ids.addAll(it) }
            }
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
        val cleaned = rawText
            .replace(Regex("^(?:\\[\\d{1,3}\\]|\\d{1,3}\\.)\\s*"), "")
            .trim()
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

        // Pattern 3: Institutional acronyms (e.g. SBC, ISO, IEEE, UNIRIO)
        Regex("^([A-Z]{2,10})\\b").find(head)?.let {
            surnames.add(it.groupValues[1].lowercase())
        }

        val keys = mutableListOf<String>()
        for (s in surnames) {
            if (s.length >= 2) {
                for (y in years) keys.add("$s|$y")
            }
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
        return decomposed.replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "")
            .replace(Regex("[^a-z]"), "")
    }

    companion object {
        private val YEAR_REGEX = Regex("\\b(?:19|20)\\d{2}\\b")
        private val NUMERIC_BRACKET_REGEX = Regex("\\[(\\d{1,3}(?:\\s*(?:,|;|\\-|\\u2013|\\u2014)\\s*\\d{1,3})*)\\]")
        private val SBC_BRACKET_AUTHOR_YEAR_REGEX = Regex("\\[([A-Z\u00c0-\u00dd][^\\]\\n]{2,110}?\\b(?:19|20)\\d{2}[a-z]?(?:\\s*;\\s*[^\\]\\n]{2,110}?\\b(?:19|20)\\d{2}[a-z]?)*)\\]")
        private val PAREN_AUTHOR_YEAR_REGEX = Regex("\\(([A-Z\u00c0-\u00dd][^\\)\\n]{2,130}?\\b(?:19|20)\\d{2}[a-z]?(?:\\s*;\\s*[^\\)\\n]{2,130}?\\b(?:19|20)\\d{2}[a-z]?)*)\\)")
        private val NARRATIVE_AUTHOR_YEAR_REGEX = Regex("\\b([A-Z\u00c0-\u00dd][a-z\u00e0-\u00ff'-]{2,25})(?:\\s+et\\s+al\\.|\\s+(?:and|e|&)\\s+[A-Z\u00c0-\u00dd][a-z\u00e0-\u00ff'-]{2,25})?\\s*\\(((?:19|20)\\d{2})[a-z]?\\)")
        private val INLINE_ASSET_REF_REGEX = Regex("\\b(Figures?|Figs?\\.|Figuras?|Tables?|Tabelas?)\\s+(\\d{1,2})\\b")
    }
}
