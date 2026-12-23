package io.github.gap19.demic.core.pipeline

import io.github.gap19.demic.core.model.GlyphPosition
import io.github.gap19.demic.core.model.GlyphSpacing
import io.github.gap19.demic.core.model.ProbedPage
import io.github.gap19.demic.core.model.ReflowProfile
import io.github.gap19.demic.core.model.ResolvedDocumentProfile
import kotlin.math.abs

/**
 * Lightweight per-page structural snapshot collected during Pass 1 so Demic can
 * distinguish compact 1–2 column journal papers from single-column dissertations,
 * theses, monographs, and 1.5/double-spaced or free-form preprints without retaining
 * every page in memory.
 */
data class PageStructureSample(
    val pageIndex: Int,
    val looksTwoColumn: Boolean,
    val medianLineLeadingPt: Float?,
    val hasTocLeaderLines: Int
)

class DocumentLayoutClassifier(
    private val columnSegmenter: ColumnLayoutSegmenter = ColumnLayoutSegmenter()
) {

    fun samplePage(page: ProbedPage, approxBodyFont: Float = 0f): PageStructureSample {
        if (page.glyphs.isEmpty()) {
            return PageStructureSample(page.pageIndex, false, null, 0)
        }
        val bodyFont = if (approxBodyFont > 0f) approxBodyFont else estimatePageBodyFont(page)
        val layout = columnSegmenter.segmentPage(page, ResolvedDocumentProfile.ARTICLE)
        val lines = layout.orderedLines
        var leaderCount = 0
        val leadings = ArrayList<Float>(lines.size)

        for (i in lines.indices) {
            val line = lines[i]
            val t = line.text.trim()
            if (TOC_LEADER_REGEX.containsMatchIn(t)) {
                leaderCount++
            }
            if (i > 0) {
                val prev = lines[i - 1]
                if (prev.columnIndex == line.columnIndex &&
                    prev.medianFontSize in (bodyFont * 0.78f)..(bodyFont * 1.30f) &&
                    line.medianFontSize in (bodyFont * 0.78f)..(bodyFont * 1.30f)
                ) {
                    val dy = line.baselineY - prev.baselineY
                    if (dy in (bodyFont * 0.92f)..(bodyFont * 2.75f)) {
                        leadings.add(dy)
                    }
                }
            }
        }

        val medianLeading = if (leadings.size >= 4) {
            leadings.sort()
            // 38th percentile robustly estimates intra-paragraph leading even with parskip
            leadings[((leadings.size - 1) * 0.38f).toInt()]
        } else {
            null
        }

        return PageStructureSample(
            pageIndex = page.pageIndex,
            looksTwoColumn = layout.isTwoColumnPage,
            medianLineLeadingPt = medianLeading,
            hasTocLeaderLines = leaderCount
        )
    }

    private fun estimatePageBodyFont(page: ProbedPage): Float {
        val buckets = HashMap<Int, Int>()
        for (g in page.glyphs) {
            if (g.unicode.isNotBlank() && g.fontSizePt in 6f..22f) {
                val b = (g.fontSizePt * 2f).toInt()
                buckets[b] = (buckets[b] ?: 0) + 1
            }
        }
        val bestBucket = buckets.maxByOrNull { it.value }?.key ?: return 11f
        return bestBucket / 2f
    }

    fun resolve(
        requested: ReflowProfile,
        totalPages: Int,
        frontPages: List<ProbedPage>,
        samples: List<PageStructureSample>,
        bodyFontSize: Float,
        rawMetadataTitle: String? = null
    ): ResolvedDocumentProfile {
        return when (requested) {
            ReflowProfile.ARTICLE -> ResolvedDocumentProfile.ARTICLE
            ReflowProfile.DISSERTATION -> ResolvedDocumentProfile.DISSERTATION
            ReflowProfile.AUTO -> classifyAutomatically(
                totalPages = totalPages,
                frontPages = frontPages,
                samples = samples,
                bodyFontSize = bodyFontSize,
                rawMetadataTitle = rawMetadataTitle
            )
        }
    }

    private fun classifyAutomatically(
        totalPages: Int,
        frontPages: List<ProbedPage>,
        samples: List<PageStructureSample>,
        bodyFontSize: Float,
        rawMetadataTitle: String?
    ): ResolvedDocumentProfile {
        val nonEmptySamples = samples.filter { it.medianLineLeadingPt != null || it.looksTwoColumn || it.hasTocLeaderLines > 0 }
        val twoColPages = samples.count { it.looksTwoColumn }
        val denom = nonEmptySamples.size.coerceAtLeast(1)
        val twoColRatio = twoColPages.toFloat() / denom

        // 1. Multi-column documents are almost universally journal/conference articles (even long surveys)
        if (twoColPages >= 2 && twoColRatio >= 0.35f) {
            return ResolvedDocumentProfile.ARTICLE
        }

        // 2. Inspect front matter text for unmistakable dissertation, thesis, monograph, or preprint markers
        val frontText = buildFrontMatterSampleText(frontPages, rawMetadataTitle)
        if (DISSERTATION_MARKERS.any { frontText.contains(it) }) {
            return ResolvedDocumentProfile.DISSERTATION
        }

        // 3. Dedicated Table of Contents page with dotted/spaced page-number leaders
        if (samples.any { it.hasTocLeaderLines >= 4 }) {
            return ResolvedDocumentProfile.DISSERTATION
        }

        // 4. Long single-column documents (dissertations, theses, monographs, book chapters, long preprints)
        if (totalPages >= 28 && twoColRatio < 0.25f) {
            return ResolvedDocumentProfile.DISSERTATION
        }

        // 5. Single-column 1.5-spaced or double-spaced manuscripts / preprints of any length
        val validLeadings = samples.mapNotNull { it.medianLineLeadingPt }.sorted()
        val typicalLeading = if (validLeadings.isNotEmpty()) {
            validLeadings[validLeadings.size / 2]
        } else {
            bodyFontSize * 1.25f
        }
        val leadingRatio = typicalLeading / bodyFontSize.coerceAtLeast(6f)
        if (twoColRatio < 0.20f && leadingRatio >= 1.48f) {
            return ResolvedDocumentProfile.DISSERTATION
        }

        // 6. Single-column preprints / working papers with explicit preprint markers
        if (twoColRatio < 0.20f && PREPRINT_MARKERS.any { frontText.contains(it) }) {
            return ResolvedDocumentProfile.DISSERTATION
        }

        return ResolvedDocumentProfile.ARTICLE
    }

    private fun buildFrontMatterSampleText(frontPages: List<ProbedPage>, rawMetadataTitle: String?): String {
        val sb = StringBuilder(8192)
        if (!rawMetadataTitle.isNullOrBlank()) {
            sb.append(rawMetadataTitle).append(' ')
        }
        for (page in frontPages.take(6)) {
            val ordered = page.glyphs
                .filter { it.unicode.isNotEmpty() && abs(it.rotationDeg) < 35f }
                .sortedWith(compareBy<GlyphPosition> { (it.baselineY / 4f).toInt() }.thenBy { it.x })
            var prev: GlyphPosition? = null
            for (g in ordered) {
                if (prev != null && (abs(g.baselineY - prev.baselineY) > 3.5f || GlyphSpacing.shouldInsertSpace(prev, g))) {
                    sb.append(' ')
                }
                sb.append(g.unicode)
                prev = g
                if (sb.length >= 14000) break
            }
            sb.append('\n')
            if (sb.length >= 14000) break
        }
        return sb.toString().lowercase().replace(Regex("\\s+"), " ")
    }

    companion object {
        val TOC_LEADER_REGEX = Regex("(?:\\.{4,}|(?:\\.\\s){3,})\\s*(?:[ivxlcdmIVXLCDM]{1,6}|\\d{1,4})\\s*$")

        private val DISSERTATION_MARKERS = listOf(
            "dissertação apresentada",
            "dissertacao apresentada",
            "dissertação de mestrado",
            "dissertacao de mestrado",
            "tese apresentada",
            "tese de doutorado",
            "monografia apresentada",
            "trabalho de conclusão de curso",
            "trabalho de conclusao de curso",
            "programa de pós-graduação",
            "programa de pos-graduacao",
            "orientador:",
            "orientadora:",
            "coorientador:",
            "coorientadora:",
            "banca examinadora",
            "ficha catalográfica",
            "ficha catalografica",
            "folha de aprovação",
            "folha de aprovacao",
            "mestre em ",
            "doutor em ",
            "thesis submitted",
            "dissertation submitted",
            "in partial fulfillment",
            "in partial fulfilment",
            "doctor of philosophy",
            "master of science",
            "master of arts",
            "tesis presentada",
            "tesis doctoral",
            "tesis de maestría",
            "trabajo de fin de máster",
            "trabajo de grado"
        )

        private val PREPRINT_MARKERS = listOf(
            "preprint",
            "working paper",
            "texto para discussão",
            "texto para discussao",
            "arxiv:",
            "biorxiv",
            "medrxiv",
            "scielo preprints",
            "ssrn",
            "manuscript submitted"
        )
    }
}
