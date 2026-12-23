package io.github.gap19.demic.core.epub

import io.github.gap19.demic.core.model.DemicManifest
import io.github.gap19.demic.core.model.InlineSpan
import io.github.gap19.demic.core.model.ReflowBlock
import io.github.gap19.demic.core.model.ReflowChapter

class HtmlChapterBuilder {

    fun buildChapterFragment(
        manifest: DemicManifest,
        chapter: ReflowChapter,
        includeHeader: Boolean
    ): String {
        val sb = StringBuilder(16384)
        sb.append("<article class=\"demic-chapter\" lang=\"")
            .append(escapeAttr(manifest.language))
            .append("\" data-chapter=\"")
            .append(chapter.index)
            .append("\">\n")

        if (includeHeader && chapter.index == 0) {
            sb.append("<header class=\"paper-header\">\n")
            sb.append("<h1 class=\"paper-title\">").append(escapeHtml(manifest.title)).append("</h1>\n")
            if (manifest.authors.isNotBlank()) {
                sb.append("<p class=\"paper-authors\">").append(escapeHtml(manifest.authors)).append("</p>\n")
            }
            sb.append("<hr class=\"editorial-rule\" />\n")
            sb.append("</header>\n")
        }

        var insideRefList = false

        for (block in chapter.blocks) {
            if (block !is ReflowBlock.ReferenceItem && insideRefList) {
                sb.append("</section>\n")
                insideRefList = false
            }

            when (block) {
                is ReflowBlock.Heading -> {
                    val tag = when (block.level) {
                        1 -> "h2"
                        2 -> "h3"
                        else -> "h4"
                    }
                    sb.append("<").append(tag)
                        .append(" id=\"").append(escapeAttr(block.anchorId)).append("\"")
                        .append(" class=\"sec-heading sec-l").append(block.level).append("\"")
                        .append(" data-anchor=\"").append(escapeAttr(block.anchorId)).append("\"")
                        .append(" data-pdf-page=\"").append(block.sourcePage).append("\">")
                        .append(escapeHtml(block.text))
                        .append("</").append(tag).append(">\n")
                }

                is ReflowBlock.Paragraph -> {
                    val cls = if (block.isAbstract) "body-para abstract-para" else "body-para"
                    sb.append("<p id=\"").append(escapeAttr(block.anchorId)).append("\"")
                        .append(" class=\"").append(cls).append("\"")
                        .append(" data-anchor=\"").append(escapeAttr(block.anchorId)).append("\"")
                        .append(" data-pdf-page=\"").append(block.sourcePage).append("\">")
                    renderSpans(sb, block.spans)
                    sb.append("</p>\n")
                }

                is ReflowBlock.BlockQuote -> {
                    sb.append("<blockquote id=\"").append(escapeAttr(block.anchorId)).append("\"")
                        .append(" class=\"academic-quote\"")
                        .append(" data-anchor=\"").append(escapeAttr(block.anchorId)).append("\"")
                        .append(" data-pdf-page=\"").append(block.sourcePage).append("\">")
                    renderSpans(sb, block.spans)
                    sb.append("</blockquote>\n")
                }

                is ReflowBlock.Footnote -> {
                    sb.append("<aside id=\"").append(escapeAttr(block.anchorId)).append("\"")
                        .append(" class=\"page-footnote\"")
                        .append(" data-anchor=\"").append(escapeAttr(block.anchorId)).append("\"")
                        .append(" data-pdf-page=\"").append(block.sourcePage).append("\">")
                    renderSpans(sb, block.spans)
                    sb.append("</aside>\n")
                }

                is ReflowBlock.DisplayEquation -> {
                    val eqStyle = buildString {
                        if (block.widthEm > 0f) append("width:min(100%,").append(fmt(block.widthEm)).append("em);")
                        if (block.aspectRatio > 0f) append("aspect-ratio:").append(fmt(block.aspectRatio)).append(";")
                    }
                    sb.append("<div id=\"").append(escapeAttr(block.anchorId)).append("\"")
                        .append(" class=\"equation-block\"")
                        .append(" data-anchor=\"").append(escapeAttr(block.anchorId)).append("\"")
                        .append(" data-pdf-page=\"").append(block.sourcePage).append("\"")
                        .append(" data-zoom-src=\"").append(escapeAttr(block.imageFile)).append("\">")
                        .append("<img class=\"equation-img\" src=\"").append(escapeAttr(block.imageFile)).append("\" alt=\"Equation\"")
                    if (eqStyle.isNotEmpty()) sb.append(" style=\"").append(eqStyle).append("\"")
                    sb.append(" />")
                    if (!block.equationNumber.isNullOrBlank()) {
                        sb.append("<span class=\"eq-num\">(").append(escapeHtml(block.equationNumber)).append(")</span>")
                    }
                    sb.append("</div>\n")
                }

                is ReflowBlock.Figure -> {
                    sb.append("<figure id=\"").append(escapeAttr(block.anchorId)).append("\"")
                        .append(" class=\"academic-figure\"")
                        .append(" data-anchor=\"").append(escapeAttr(block.anchorId)).append("\"")
                        .append(" data-asset-id=\"").append(escapeAttr(block.assetId)).append("\"")
                        .append(" data-pdf-page=\"").append(block.sourcePage).append("\">")
                        .append("<img class=\"figure-img\" src=\"").append(escapeAttr(block.imageFile)).append("\"")
                        .append(" alt=\"").append(escapeAttr(block.label)).append("\"")
                        .append(" data-zoom-src=\"").append(escapeAttr(block.imageFile)).append("\"")
                        .append(" data-zoom-caption=\"").append(escapeAttr(block.caption)).append("\"")
                        .append(aspectStyle(block.aspectRatio)).append(" />")
                    if (block.caption.isNotBlank()) {
                        sb.append("<figcaption class=\"figure-caption\">").append(escapeHtml(block.caption)).append("</figcaption>")
                    }
                    sb.append("</figure>\n")
                }

                is ReflowBlock.Table -> {
                    val hasStructured = block.headers.isNotEmpty() && block.rows.isNotEmpty()
                    sb.append("<figure id=\"").append(escapeAttr(block.anchorId)).append("\"")
                        .append(" class=\"academic-table\"")
                        .append(" data-anchor=\"").append(escapeAttr(block.anchorId)).append("\"")
                        .append(" data-asset-id=\"").append(escapeAttr(block.assetId)).append("\"")
                        .append(" data-pdf-page=\"").append(block.sourcePage).append("\">")
                    if (block.caption.isNotBlank()) {
                        sb.append("<figcaption class=\"table-caption\">").append(escapeHtml(block.caption)).append("</figcaption>")
                    }
                    if (hasStructured) {
                        val wrapClass = if (block.headers.size > 7) "table-scroll-wrap table-scroll-wrap--wide" else "table-scroll-wrap"
                        sb.append("<div class=\"").append(wrapClass).append("\"><table class=\"reflow-table\">")
                        appendColGroup(sb, block.headers, block.rows)
                        sb.append("<thead><tr>")
                        for (h in block.headers) {
                            sb.append("<th>").append(escapeHtml(h)).append("</th>")
                        }
                        sb.append("</tr></thead><tbody>")
                        for (row in block.rows) {
                            sb.append("<tr>")
                            for (cell in row) {
                                sb.append("<td>").append(escapeHtml(cell)).append("</td>")
                            }
                            sb.append("</tr>")
                        }
                        sb.append("</tbody></table></div>")
                        sb.append("<button type=\"button\" class=\"table-original-btn\" data-zoom-src=\"")
                            .append(escapeAttr(block.fallbackImageFile))
                            .append("\" data-zoom-caption=\"").append(escapeAttr(block.caption))
                            .append("\">300 DPI</button>")
                    } else {
                        sb.append("<img class=\"figure-img\" src=\"").append(escapeAttr(block.fallbackImageFile)).append("\"")
                            .append(" alt=\"").append(escapeAttr(block.label)).append("\"")
                            .append(" data-zoom-src=\"").append(escapeAttr(block.fallbackImageFile)).append("\"")
                            .append(" data-zoom-caption=\"").append(escapeAttr(block.caption)).append("\"")
                            .append(aspectStyle(block.aspectRatio)).append(" />")
                    }
                    sb.append("</figure>\n")
                }

                is ReflowBlock.ReferenceItem -> {
                    if (!insideRefList) {
                        sb.append("<section class=\"references-list\">\n")
                        insideRefList = true
                    }
                    sb.append("<p id=\"").append(escapeAttr(block.anchorId)).append("\"")
                        .append(" class=\"reference-item\"")
                        .append(" data-ref-id=\"").append(escapeAttr(block.refId)).append("\"")
                        .append(" data-anchor=\"").append(escapeAttr(block.anchorId)).append("\"")
                        .append(" data-pdf-page=\"").append(block.sourcePage).append("\">")
                        .append(escapeHtml(block.text))
                        .append("</p>\n")
                }
            }
        }

        if (insideRefList) {
            sb.append("</section>\n")
        }
        sb.append("</article>\n")
        return sb.toString()
    }

    fun wrapStandaloneXhtml(title: String, lang: String, bodyFragment: String): String {
        return """<?xml version="1.0" encoding="utf-8"?>
<!DOCTYPE html>
<html xmlns="http://www.w3.org/1999/xhtml" xml:lang="${escapeAttr(lang)}" lang="${escapeAttr(lang)}">
<head>
  <meta charset="utf-8" />
  <title>${escapeHtml(title)}</title>
  <link rel="stylesheet" type="text/css" href="styles/epub.css" />
</head>
<body>
$bodyFragment
</body>
</html>
"""
    }

    private fun appendColGroup(sb: StringBuilder, headers: List<String>, rows: List<List<String>>) {
        val colCount = headers.size
        if (colCount !in 2..7) return
        val weights = FloatArray(colCount)
        for (c in 0 until colCount) {
            val lengths = ArrayList<Int>(rows.size + 1)
            lengths.add(headers[c].trim().length.coerceAtLeast(3))
            for (row in rows) {
                val cellLen = row.getOrNull(c)?.trim()?.length ?: 0
                if (cellLen > 0) lengths.add(cellLen)
            }
            lengths.sort()
            val p75 = lengths[((lengths.size - 1) * 0.75f).toInt()].toFloat()
            // Square-root damping prevents huge Title/Abstract columns from starving compact Year/Criteria columns
            weights[c] = kotlin.math.sqrt(p75.coerceIn(3f, 160f))
        }
        val minPct = when {
            colCount <= 3 -> 14f
            colCount == 4 -> 11f
            colCount == 5 -> 9.5f
            else -> 8.5f
        }
        val sum = weights.sum().coerceAtLeast(1f)
        val pcts = FloatArray(colCount) { (weights[it] / sum) * 100f }
        var deficit = 0f
        var surplusTotal = 0f
        for (c in 0 until colCount) {
            if (pcts[c] < minPct) {
                deficit += (minPct - pcts[c])
                pcts[c] = minPct
            } else {
                surplusTotal += (pcts[c] - minPct)
            }
        }
        if (deficit > 0f && surplusTotal > 0.1f) {
            for (c in 0 until colCount) {
                if (pcts[c] > minPct) {
                    val share = (pcts[c] - minPct) / surplusTotal
                    pcts[c] = (pcts[c] - deficit * share).coerceAtLeast(minPct)
                }
            }
        }
        sb.append("<colgroup>")
        for (c in 0 until colCount) {
            sb.append("<col style=\"width:")
                .append(String.format(java.util.Locale.ROOT, "%.1f", pcts[c]))
                .append("%;\" />")
        }
        sb.append("</colgroup>")
    }

    private fun renderSpans(sb: StringBuilder, spans: List<InlineSpan>) {
        for (span in spans) {
            when (span) {
                is InlineSpan.Plain -> sb.append(escapeHtml(span.text))
                is InlineSpan.Bold -> sb.append("<strong>").append(escapeHtml(span.text)).append("</strong>")
                is InlineSpan.Italic -> sb.append("<em>").append(escapeHtml(span.text)).append("</em>")
                is InlineSpan.Superscript -> sb.append("<sup>").append(escapeHtml(span.text)).append("</sup>")
                is InlineSpan.Subscript -> sb.append("<sub>").append(escapeHtml(span.text)).append("</sub>")
                is InlineSpan.MathVar -> sb.append("<var class=\"math-var\">").append(escapeHtml(span.text)).append("</var>")
                is InlineSpan.CitationLink -> {
                    if (span.superscript) sb.append("<sup>")
                    sb.append("<a href=\"#\" class=\"cite-link\" data-ref-ids=\"")
                        .append(escapeAttr(span.refIds.joinToString(",")))
                        .append("\">")
                        .append(escapeHtml(span.text))
                        .append("</a>")
                    if (span.superscript) sb.append("</sup>")
                }
                is InlineSpan.FigureRef -> {
                    sb.append("<a href=\"#\" class=\"asset-ref\" data-asset-id=\"")
                        .append(escapeAttr(span.targetAssetId))
                        .append("\">")
                        .append(escapeHtml(span.text))
                        .append("</a>")
                }
            }
        }
    }

    companion object {
        private fun fmt(value: Float): String = String.format(java.util.Locale.ROOT, "%.4f", value)

        private fun aspectStyle(aspect: Float): String =
            if (aspect > 0.05f) " style=\"aspect-ratio:${fmt(aspect)};\"" else ""

        fun escapeHtml(text: String): String {
            val sb = StringBuilder(text.length + 16)
            for (ch in text) {
                when (ch) {
                    '&' -> sb.append("&amp;")
                    '<' -> sb.append("&lt;")
                    '>' -> sb.append("&gt;")
                    '"' -> sb.append("&quot;")
                    '\'' -> sb.append("&#39;")
                    else -> sb.append(ch)
                }
            }
            return sb.toString()
        }

        fun escapeAttr(text: String): String = escapeHtml(text)
    }
}
