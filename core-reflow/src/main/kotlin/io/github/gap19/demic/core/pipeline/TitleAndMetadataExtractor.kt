package io.github.gap19.demic.core.pipeline

import io.github.gap19.demic.core.model.GlyphSpacing
import io.github.gap19.demic.core.model.ProbedPage
import io.github.gap19.demic.core.model.ResolvedDocumentProfile
import kotlin.math.abs

data class ExtractedMetadata(
    val title: String,
    val authors: String,
    val language: String,
    val firstPagePreambleCutoffY: Float? = null
)

class TitleAndMetadataExtractor {

    fun extract(
        pages: List<ProbedPage>,
        rawMetadataTitle: String?,
        rawMetadataAuthor: String?,
        fallbackFileName: String,
        profile: ResolvedDocumentProfile = ResolvedDocumentProfile.ARTICLE
    ): ExtractedMetadata {
        val bodyFont = estimateBodyFont(pages)
        val language = detectLanguage(pages)

        val firstPage = pages.firstOrNull()
        val cutoffFraction = if (profile == ResolvedDocumentProfile.DISSERTATION) 0.80f else 0.58f
        val visualLines = if (firstPage != null) extractTopLines(firstPage, cutoffFraction) else emptyList()

        var visualTitle = extractVisualTitle(visualLines, bodyFont, profile)
        // On multi-page dissertation front matter, page 0 may be a minimal cover while page 1 (Folha de Rosto) carries the clearer title
        if (visualTitle.isNullOrBlank() && profile == ResolvedDocumentProfile.DISSERTATION && pages.size >= 2) {
            val secondLines = extractTopLines(pages[1], 0.72f)
            visualTitle = extractVisualTitle(secondLines, bodyFont, profile)
        }
        val cleanMetaTitle = sanitizeMetadataTitle(rawMetadataTitle)

        val resolvedTitle = when {
            !visualTitle.isNullOrBlank() && visualTitle.length >= 10 -> visualTitle
            !cleanMetaTitle.isNullOrBlank() -> cleanMetaTitle
            else -> cleanFileNameTitle(fallbackFileName)
        }

        val visualAuthors = extractVisualAuthors(visualLines, visualTitle, bodyFont, profile)
        val cleanMetaAuthor = sanitizeMetadataAuthor(rawMetadataAuthor)
        val resolvedAuthors = when {
            !visualAuthors.isNullOrBlank() -> visualAuthors
            !cleanMetaAuthor.isNullOrBlank() -> cleanMetaAuthor
            else -> ""
        }

        val preambleCutoffY = if (firstPage != null && visualTitle != null) {
            computePreambleCutoffY(visualLines, visualTitle, firstPage.heightPt, profile)
        } else {
            null
        }

        return ExtractedMetadata(
            title = resolvedTitle,
            authors = resolvedAuthors,
            language = language,
            firstPagePreambleCutoffY = preambleCutoffY
        )
    }

    private data class TopLine(
        val text: String,
        val y: Float,
        val yEnd: Float,
        val fontSize: Float,
        val isBold: Boolean
    )

    private fun extractTopLines(page: ProbedPage, cutoffFraction: Float = 0.58f): List<TopLine> {
        val cutoffY = page.heightPt * cutoffFraction
        val glyphs = page.glyphs
            .filter { it.y < cutoffY && abs(it.rotationDeg) < 30f && it.unicode.isNotEmpty() }
            .sortedWith(compareBy({ it.baselineY }, { it.x }))

        if (glyphs.isEmpty()) return emptyList()

        val grouped = mutableListOf<MutableList<io.github.gap19.demic.core.model.GlyphPosition>>()
        for (g in glyphs) {
            val last = grouped.lastOrNull()
            if (last == null) {
                grouped.add(mutableListOf(g))
            } else {
                val ref = last.first()
                val tol = maxOf(3f, minOf(28f, ref.fontSizePt) * 0.45f)
                if (abs(g.baselineY - ref.baselineY) <= tol) {
                    last.add(g)
                } else {
                    grouped.add(mutableListOf(g))
                }
            }
        }

        return grouped.mapNotNull { row ->
            val sorted = row.sortedBy { it.x }
            val text = joinGlyphs(sorted).trim()
            if (text.isBlank()) return@mapNotNull null
            val nonBlank = sorted.filter { it.unicode.isNotBlank() }
            if (nonBlank.isEmpty()) return@mapNotNull null
            val avgFont = nonBlank.map { it.fontSizePt }.sorted().let { it[it.size / 2] }
            val boldRatio = nonBlank.count { it.isBold }.toFloat() / nonBlank.size
            TopLine(
                text = text,
                y = sorted.minOf { it.y },
                yEnd = sorted.maxOf { it.yEnd },
                fontSize = avgFont,
                isBold = boldRatio >= 0.5f
            )
        }
    }

    private fun extractVisualTitle(
        lines: List<TopLine>,
        bodyFont: Float,
        profile: ResolvedDocumentProfile = ResolvedDocumentProfile.ARTICLE
    ): String? {
        if (lines.isEmpty()) return null

        val stopIdx = lines.indexOfFirst { line ->
            val low = line.text.lowercase().trim()
            low == "abstract" ||
                low.startsWith("abstract ") ||
                low.startsWith("abstract.") ||
                low == "resumo" ||
                low.startsWith("resumo.") ||
                low.startsWith("resumo:") ||
                low.startsWith("1. introduction") ||
                low.startsWith("1 introduction") ||
                low.startsWith("1. introdução") ||
                low.startsWith("1 introdução") ||
                low.startsWith("i. introduction")
        }.let { if (it == -1) lines.size else it }

        val headerLines = lines.take(stopIdx).filter { line ->
            val low = line.text.lowercase()
            !low.startsWith("received ") &&
                !low.startsWith("accepted ") &&
                !low.startsWith("digital object identifier") &&
                !low.startsWith("ieee access") &&
                !low.startsWith("issn") &&
                !low.startsWith("doi:") &&
                !low.startsWith("http") &&
                line.text.length >= 3
        }
        if (headerLines.isEmpty()) return null

        val maxFont = headerLines.maxOf { it.fontSize }
        if (maxFont < bodyFont * 1.12f) return null

        // Group consecutive lines with similar large font size and score clusters so short journal mastheads
        // (e.g. "Organization Science") do not beat the actual multi-word article title right below them.
        val candidateGroups = mutableListOf<List<TopLine>>()
        var scan = 0
        while (scan < headerLines.size) {
            val l = headerLines[scan]
            if (l.fontSize >= bodyFont * 1.18f && l.text.any { it.isLetter() }) {
                val grp = mutableListOf(l)
                var k = scan + 1
                while (k < headerLines.size && grp.size < 5) {
                    val prev = grp.last()
                    val cur = headerLines[k]
                    val gap = cur.y - prev.yEnd
                    if (cur.fontSize >= l.fontSize * 0.86f && cur.fontSize <= l.fontSize * 1.15f && gap <= l.fontSize * 2.2f) {
                        grp.add(cur)
                        k++
                    } else {
                        break
                    }
                }
                candidateGroups.add(grp)
                scan = k
            } else {
                scan++
            }
        }
        if (candidateGroups.isEmpty()) return null

        val bestGroup = candidateGroups.maxByOrNull { grp ->
            val joined = grp.joinToString(" ") { it.text.trim() }
            val words = joined.split(Regex("\\s+")).count { it.any { c -> c.isLetter() } }
            val avgFont = grp.map { it.fontSize }.average().toFloat()
            val mastheadPenalty = if (words <= 3 && grp.first().y < 140f) 0.58f else 1.0f
            val institutionPenalty = if (profile == ResolvedDocumentProfile.DISSERTATION && isInstitutionalMasthead(joined)) 0.18f else 1.0f
            val lengthBonus = if (words >= 4) 1.25f else 0.85f
            val blacklistPenalty = if (isBlacklistedTitle(joined)) 0.01f else 1.0f
            avgFont * mastheadPenalty * institutionPenalty * lengthBonus * blacklistPenalty
        } ?: return null

        val joined = bestGroup.joinToString(" ") { it.text.trim() }
            .replace(Regex("-\\s+"), "-")
            .replace(Regex("\\s+"), " ")
            .trim()
        return if (joined.length in 8..320 && !isBlacklistedTitle(joined)) joined else null
    }

    private fun computePreambleCutoffY(
        lines: List<TopLine>,
        visualTitle: String,
        pageHeightPt: Float,
        profile: ResolvedDocumentProfile = ResolvedDocumentProfile.ARTICLE
    ): Float? {
        val stopIdx = lines.indexOfFirst { line ->
            val low = line.text.lowercase().trim()
            low == "abstract" ||
                low.startsWith("abstract ") ||
                low.startsWith("abstract.") ||
                low == "resumo" ||
                low.startsWith("resumo.") ||
                low.startsWith("resumo:") ||
                low == "resumen" ||
                low.startsWith("resumen.") ||
                low.startsWith("resumen:") ||
                low.startsWith("1. introduction") ||
                low.startsWith("1 introduction") ||
                low.startsWith("1. introdução") ||
                low.startsWith("1 introdução") ||
                low.startsWith("1. introducción") ||
                low.startsWith("i. introduction")
        }
        if (stopIdx != -1) {
            val stopLine = lines[stopIdx]
            if (stopLine.y < pageHeightPt * 0.65f) {
                return (stopLine.y - 2.0f).coerceAtLeast(0f)
            }
        }
        val titleEndIdx = lines.indexOfLast {
            it.text.trim().length >= 6 && visualTitle.contains(it.text.trim(), ignoreCase = true)
        }
        if (titleEndIdx != -1) {
            // On a dissertation cover where author/title occupy the middle of page 0 without prose below,
            // cut right below the title only if the title sits in the upper half of the page.
            if (profile == ResolvedDocumentProfile.DISSERTATION && lines[titleEndIdx].yEnd > pageHeightPt * 0.56f) {
                return null
            }
            return (lines[titleEndIdx].yEnd + 1.5f).coerceAtLeast(0f)
        }
        return null
    }

    private fun extractVisualAuthors(
        lines: List<TopLine>,
        visualTitle: String?,
        bodyFont: Float,
        profile: ResolvedDocumentProfile = ResolvedDocumentProfile.ARTICLE
    ): String? {
        if (lines.isEmpty() || visualTitle == null) return null
        val titleStartIdx = lines.indexOfFirst { visualTitle.contains(it.text.trim(), ignoreCase = true) }
        val titleEndIdx = lines.indexOfLast { visualTitle.contains(it.text.trim(), ignoreCase = true) }
        if (titleEndIdx == -1) return null

        val candidates = mutableListOf<String>()
        val scanIndices = buildList {
            for (i in (titleEndIdx + 1) until minOf(lines.size, titleEndIdx + 8)) add(i)
            // ABNT dissertation covers frequently place the author name ABOVE the dissertation title
            if (profile == ResolvedDocumentProfile.DISSERTATION && titleStartIdx > 0) {
                for (i in (titleStartIdx - 1) downTo maxOf(0, titleStartIdx - 4)) add(i)
            }
        }

        for (i in scanIndices) {
            val line = lines[i]
            val text = line.text.trim()
            val low = text.lowercase()
            if (low.startsWith("abstract") || low.startsWith("resumo") || low.startsWith("resumen") ||
                low.startsWith("1.") || FIRST_SECTION_HEADING_REGEX.containsMatchIn(text) ||
                low.startsWith("table of contents") || low.startsWith("sumário") ||
                low.startsWith("keywords") || low.startsWith("palavras") ||
                looksLikeProseLine(text)
            ) {
                break
            }
            if (text.contains("@") ||
                isInstitutionalMasthead(text) ||
                low.contains("orientador") ||
                low.contains("coorientador") ||
                low.contains("advisor") ||
                low.contains("supervisor") ||
                low.contains("dissertação") ||
                low.contains("dissertacao") ||
                low.contains("tese ") ||
                low.contains("monografia") ||
                low.contains("programa de ") ||
                low.contains("university") ||
                low.contains("universidade") ||
                low.contains("universidad") ||
                low.contains("department") ||
                low.contains("departamento") ||
                low.contains("instituto") ||
                low.contains("institute") ||
                low.contains("faculdade") ||
                low.contains("rio de janeiro") ||
                low.contains("são paulo") ||
                low.contains("brazil") ||
                low.contains("brasil") ||
                low.contains("ccs concepts") ||
                low.contains("corresponding author") ||
                low.startsWith("http") ||
                text.length > 160
            ) {
                continue
            }
            val cleaned = text
                .replace(Regex("[*†‡§¶0-9]+"), "")
                .replace(Regex("\\s+"), " ")
                .trim(' ', ',', ';')
            if (cleaned.length >= 4 && cleaned.count { it.isLetter() } >= 4 && line.fontSize >= bodyFont * 0.85f) {
                candidates.add(cleaned)
            }
            if (candidates.size >= 3) break
        }
        val joined = candidates.joinToString(", ").replace(Regex(",\\s*,"), ",").trim(' ', ',')
        return if (joined.length in 4..240) joined else null
    }

    private fun isInstitutionalMasthead(text: String): Boolean {
        val low = text.lowercase().trim()
        return INSTITUTIONAL_HEADER_PREFIXES.any { low.startsWith(it) || low.contains(" $it") }
    }

    private fun sanitizeMetadataTitle(raw: String?): String? {
        val trimmed = raw?.replace(Regex("\\s+"), " ")?.trim() ?: return null
        if (trimmed.length < 6 || isBlacklistedTitle(trimmed)) return null
        return trimmed
    }

    private fun sanitizeMetadataAuthor(raw: String?): String? {
        val trimmed = raw?.replace(Regex("\\s+"), " ")?.trim() ?: return null
        if (trimmed.length < 3) return null
        val low = trimmed.lowercase()
        if (AUTHOR_BLACKLIST.any { low.contains(it) }) return null
        return trimmed
    }

    private fun isBlacklistedTitle(title: String): Boolean {
        val low = title.lowercase()
        if (TITLE_BLACKLIST.any { low.contains(it) }) return true
        if (low.endsWith(".doc") || low.endsWith(".docx") || low.endsWith(".tex") || low.endsWith(".pdf") || low.endsWith(".dvi")) {
            return true
        }
        return false
    }

    private fun cleanFileNameTitle(fileName: String): String {
        return fileName
            .substringAfterLast('/')
            .substringBeforeLast('.')
            .replace('_', ' ')
            .replace(Regex("\\s+"), " ")
            .trim()
            .ifBlank { "Untitled Document" }
    }

    private fun detectLanguage(pages: List<ProbedPage>): String {
        val sampleText = buildString {
            for (page in pages.take(6)) {
                for (g in page.glyphs) {
                    append(g.unicode)
                    if (length > 22000) break
                }
                append(' ')
                if (length > 22000) break
            }
        }.lowercase()

        val tokens = Regex("[a-z\u00e0-\u00ff]{2,}").findAll(sampleText).map { it.value }.toList()
        if (tokens.isEmpty()) return "en"

        var ptScore = 0
        var esScore = 0
        var enScore = 0
        for (tok in tokens) {
            if (tok in PT_STOPWORDS) ptScore += 1
            if (tok in PT_DISTINCTIVE_STOPWORDS) ptScore += 2
            if (tok in ES_STOPWORDS) esScore += 1
            if (tok in ES_DISTINCTIVE_STOPWORDS) esScore += 2
            if (tok in EN_STOPWORDS) enScore += 2
        }
        return when {
            ptScore >= esScore && ptScore > enScore * 1.10 -> "pt-BR"
            esScore > ptScore * 1.08 && esScore > enScore * 1.10 -> "es"
            else -> "en"
        }
    }

    private fun estimateBodyFont(pages: List<ProbedPage>): Float {
        val buckets = mutableMapOf<Int, Int>()
        for (page in pages.take(5)) {
            for (g in page.glyphs) {
                if (g.unicode.isNotBlank() && g.fontSizePt in 6f..20f) {
                    val b = (g.fontSizePt * 2f).toInt()
                    buckets[b] = (buckets[b] ?: 0) + 1
                }
            }
        }
        return (buckets.maxByOrNull { it.value }?.key ?: 20) / 2f
    }

    private fun joinGlyphs(glyphs: List<io.github.gap19.demic.core.model.GlyphPosition>): String {
        val sb = StringBuilder()
        var prev: io.github.gap19.demic.core.model.GlyphPosition? = null
        for (g in glyphs) {
            if (prev != null && GlyphSpacing.shouldInsertSpace(prev, g)) {
                sb.append(' ')
            }
            sb.append(g.unicode)
            prev = g
        }
        return sb.toString()
    }

    companion object {
        /** "1 Introduction", "I. INTRODUCTION", "1 Introdução": the body has started, so author scanning stops. */
        private val FIRST_SECTION_HEADING_REGEX = Regex(
            "^(?:1|I)\\.?\\s+(?:introdu|background|motiva|overview|contexto|apresenta|preliminar)",
            RegexOption.IGNORE_CASE
        )

        /** Lowercase particles that legitimately appear inside personal names. */
        private val NAME_PARTICLES = setOf("de", "da", "do", "das", "dos", "e", "y", "van", "von", "der", "den", "del", "la", "le", "di", "du", "and")

        /**
         * Running prose (the first sentence of the introduction placed right below the authors)
         * is mostly lowercase words, whereas author lists are mostly capitalised names.
         */
        private fun looksLikeProseLine(text: String): Boolean {
            val words = text.split(Regex("\\s+")).map { it.trim(',', ';', '.', '(', ')') }.filter { it.any(Char::isLetter) }
            if (words.size < 6) return false
            val lowerWords = words.count { w -> w.first().isLowerCase() && w.lowercase() !in NAME_PARTICLES }
            return lowerWords * 100 >= words.size * 40
        }

        private val TITLE_BLACKLIST = listOf(
            "instruções aos autores",
            "instrucoes aos autores",
            "sibgrapi",
            "sociedade brasileira de computação",
            "sociedade brasileira de computacao",
            "microsoft word",
            "untitled",
            "document1",
            "latex template",
            "sbc template"
        )

        private val AUTHOR_BLACKLIST = listOf(
            "sociedade brasileira de computação",
            "sociedade brasileira de computacao",
            "microsoft",
            "user",
            "admin",
            "administrator",
            "unknown"
        )

        private val INSTITUTIONAL_HEADER_PREFIXES = listOf(
            "universidade ",
            "pontifícia universidade",
            "pontificia universidade",
            "universidad ",
            "university of ",
            "instituto ",
            "faculdade ",
            "escola politécnica",
            "escola politecnica",
            "ministério da educação",
            "ministerio da educacao",
            "programa de pós-graduação",
            "programa de pos-graduacao",
            "centro de ciências",
            "centro de tecnologia",
            "departamento de "
        )

        private val PT_STOPWORDS = setOf(
            "de", "da", "do", "das", "dos", "para", "com", "uma", "como", "pela", "pelo",
            "que", "em", "na", "no", "nas", "nos", "por", "mais", "entre", "sobre", "são",
            "também", "este", "esta", "estes", "resultados", "resumo", "introdução", "referências"
        )

        private val PT_DISTINCTIVE_STOPWORDS = setOf(
            "não", "uma", "da", "do", "das", "dos", "na", "no", "nas", "nos", "pela", "pelo",
            "são", "também", "mais", "após", "através", "dissertação", "pesquisa", "introdução", "referências"
        )

        private val ES_STOPWORDS = setOf(
            "de", "la", "el", "en", "los", "del", "las", "por", "un", "para", "con", "una",
            "su", "al", "es", "como", "más", "pero", "sus", "este", "esta", "entre", "cuando",
            "también", "sobre", "resultados", "resumen", "introducción", "referencias"
        )

        private val ES_DISTINCTIVE_STOPWORDS = setOf(
            "el", "la", "los", "las", "del", "una", "al", "más", "pero", "según", "hacia",
            "mediante", "desde", "cuando", "también", "investigación", "desarrollo", "resumen", "introducción"
        )

        private val EN_STOPWORDS = setOf(
            "the", "of", "and", "to", "in", "is", "for", "that", "with", "as", "are",
            "on", "from", "this", "by", "be", "we", "an", "or", "which", "can", "their",
            "abstract", "introduction", "results", "references"
        )
    }
}
