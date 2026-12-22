package io.github.gap19.demic.core

import io.github.gap19.demic.core.model.GlyphPosition
import io.github.gap19.demic.core.model.GraphicKind
import io.github.gap19.demic.core.model.GraphicRegion
import io.github.gap19.demic.core.model.NormalizedRect
import io.github.gap19.demic.core.model.PdfOutlineItem
import io.github.gap19.demic.core.model.ProbedPage
import io.github.gap19.demic.core.pipeline.PdfDocumentProbe

/** Builds synthetic glyph runs so the reflow pipeline can be tested without any PDF library. */
object SyntheticGlyphs {
    const val PAGE_W = 595f
    const val PAGE_H = 842f

    fun line(
        text: String,
        x: Float,
        baseline: Float,
        fontSize: Float = 10f,
        bold: Boolean = false
    ): List<GlyphPosition> {
        val out = mutableListOf<GlyphPosition>()
        var cursor = x
        val charW = fontSize * 0.5f
        for (ch in text) {
            if (ch == ' ') {
                cursor += fontSize * 0.3f
                continue
            }
            out.add(
                GlyphPosition(
                    unicode = ch.toString(),
                    x = cursor,
                    y = baseline - fontSize,
                    width = charW,
                    height = fontSize,
                    baselineY = baseline,
                    fontSizePt = fontSize,
                    fontName = if (bold) "Synthetic-Bold" else "Synthetic-Regular",
                    isBold = bold,
                    isItalic = false,
                    isMathFont = false
                )
            )
            cursor += charW
        }
        return out
    }
}

class FakeProbe(
    private val pages: List<ProbedPage>,
    override val outlines: List<PdfOutlineItem> = emptyList()
) : PdfDocumentProbe {
    var fullProbeCalls = 0
    var textProbeCalls = 0

    override val pageCount: Int get() = pages.size
    override val rawMetadataTitle: String? = null
    override val rawMetadataAuthor: String? = null

    override fun probePage(pageIndex: Int): ProbedPage {
        fullProbeCalls++
        return pages[pageIndex]
    }

    override fun probePageText(pageIndex: Int): ProbedPage {
        textProbeCalls++
        return pages[pageIndex].copy(graphics = emptyList(), links = emptyList())
    }

    override fun renderRegionPng(pageIndex: Int, normRect: NormalizedRect, dpi: Int, transparentInk: Boolean): ByteArray =
        byteArrayOf(1, 2, 3)

    override fun close() = Unit

    companion object {
        fun page(index: Int, glyphs: List<GlyphPosition>, graphics: List<GraphicRegion> = emptyList()) =
            ProbedPage(index, SyntheticGlyphs.PAGE_W, SyntheticGlyphs.PAGE_H, glyphs, graphics, emptyList())

        fun vectorFigure(x0: Float, y0: Float, x1: Float, y1: Float) =
            GraphicRegion(x0, y0, x1, y1, GraphicKind.VECTOR_CLUSTER)
    }
}
