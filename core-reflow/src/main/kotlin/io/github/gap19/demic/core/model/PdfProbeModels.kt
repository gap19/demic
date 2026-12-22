package io.github.gap19.demic.core.model

import kotlinx.serialization.Serializable

@Serializable
data class NormalizedRect(
    val x0: Float,
    val y0: Float,
    val x1: Float,
    val y1: Float
) {
    val width: Float get() = (x1 - x0).coerceAtLeast(0f)
    val height: Float get() = (y1 - y0).coerceAtLeast(0f)
    val centerX: Float get() = (x0 + x1) * 0.5f
    val centerY: Float get() = (y0 + y1) * 0.5f

    fun clamped(): NormalizedRect = NormalizedRect(
        x0 = x0.coerceIn(0f, 1f),
        y0 = y0.coerceIn(0f, 1f),
        x1 = x1.coerceIn(0f, 1f),
        y1 = y1.coerceIn(0f, 1f)
    )

    fun expand(dx: Float, dy: Float): NormalizedRect = NormalizedRect(
        x0 = (x0 - dx).coerceIn(0f, 1f),
        y0 = (y0 - dy).coerceIn(0f, 1f),
        x1 = (x1 + dx).coerceIn(0f, 1f),
        y1 = (y1 + dy).coerceIn(0f, 1f)
    )

    fun intersects(other: NormalizedRect, pad: Float = 0f): Boolean {
        return x0 - pad <= other.x1 &&
            x1 + pad >= other.x0 &&
            y0 - pad <= other.y1 &&
            y1 + pad >= other.y0
    }

    fun union(other: NormalizedRect): NormalizedRect = NormalizedRect(
        x0 = minOf(x0, other.x0),
        y0 = minOf(y0, other.y0),
        x1 = maxOf(x1, other.x1),
        y1 = maxOf(y1, other.y1)
    )
}

data class GlyphPosition(
    val unicode: String,
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float,
    val baselineY: Float,
    val fontSizePt: Float,
    val fontName: String,
    val isBold: Boolean,
    val isItalic: Boolean,
    val isMathFont: Boolean,
    val rotationDeg: Float = 0f,
    val spaceWidth: Float = 0f
) {
    val xEnd: Float get() = x + width
    val yEnd: Float get() = y + height
}

object GlyphSpacing {
    fun shouldInsertSpace(prev: GlyphPosition, cur: GlyphPosition): Boolean {
        if (cur.unicode.startsWith(" ") || prev.unicode.endsWith(" ")) return false
        val gap = cur.x - prev.xEnd
        val refFont = minOf(prev.fontSizePt, cur.fontSizePt).coerceAtLeast(5f)
        val threshold = if (prev.spaceWidth > 0.5f) {
            maxOf(0.82f, minOf(prev.spaceWidth * 0.42f, refFont * 0.16f))
        } else {
            maxOf(0.82f, refFont * 0.135f)
        }
        return gap > threshold
    }
}

enum class GraphicKind {
    BITMAP,
    VECTOR_CLUSTER,
    HORIZONTAL_RULE,
    VERTICAL_RULE
}

data class GraphicRegion(
    val x0: Float,
    val y0: Float,
    val x1: Float,
    val y1: Float,
    val kind: GraphicKind
) {
    val width: Float get() = (x1 - x0).coerceAtLeast(0f)
    val height: Float get() = (y1 - y0).coerceAtLeast(0f)
}

data class PdfInternalLink(
    val sourceRect: NormalizedRect,
    val targetPageIndex: Int?,
    val targetYNorm: Float?,
    val externalUri: String? = null
)

/**
 * Text covered by a native internal PDF link (for example a hyperref citation)
 * together with its destination, used to resolve citations that regular
 * expressions cannot recognize.
 */
data class LinkTextAnchor(
    val sourcePage: Int,
    val text: String,
    val targetPageIndex: Int,
    val targetYNorm: Float?
)

data class PdfOutlineItem(
    val title: String,
    val pageIndex: Int,
    val level: Int
)

data class ProbedPage(
    val pageIndex: Int,
    val widthPt: Float,
    val heightPt: Float,
    val glyphs: List<GlyphPosition>,
    val graphics: List<GraphicRegion>,
    val links: List<PdfInternalLink>
)
