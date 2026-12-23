package io.github.gap19.demic.cli

import io.github.gap19.demic.core.model.GlyphPosition
import io.github.gap19.demic.core.model.GraphicKind
import io.github.gap19.demic.core.model.GraphicRegion
import io.github.gap19.demic.core.model.NormalizedRect
import io.github.gap19.demic.core.model.PdfInternalLink
import io.github.gap19.demic.core.model.PdfOutlineItem
import io.github.gap19.demic.core.model.ProbedPage
import io.github.gap19.demic.core.pipeline.DiacriticAndGlyphNormalizer
import io.github.gap19.demic.core.pipeline.PdfDocumentProbe
import org.apache.pdfbox.contentstream.PDFGraphicsStreamEngine
import org.apache.pdfbox.cos.COSName
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.font.PDSimpleFont
import org.apache.pdfbox.pdmodel.graphics.image.PDImage
import org.apache.pdfbox.pdmodel.interactive.action.PDActionGoTo
import org.apache.pdfbox.pdmodel.interactive.action.PDActionURI
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.destination.PDNamedDestination
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageDestination
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageFitHeightDestination
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageFitWidthDestination
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageXYZDestination
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem
import org.apache.pdfbox.rendering.ImageType
import org.apache.pdfbox.rendering.PDFRenderer
import org.apache.pdfbox.text.PDFTextStripper
import org.apache.pdfbox.text.TextPosition
import java.awt.geom.GeneralPath
import java.awt.geom.Point2D
import java.awt.geom.Rectangle2D
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.roundToInt

class JvmPdfDocumentProbe(private val pdfFile: File) : PdfDocumentProbe {

    private val document: PDDocument = PDDocument.load(pdfFile)
    private val renderer: PDFRenderer = PDFRenderer(document)

    private var cachedPageIndex: Int = -1
    private var cachedDpi: Int = -1
    private var cachedBitmap: BufferedImage? = null

    override val pageCount: Int
        get() = document.numberOfPages

    override val rawMetadataTitle: String?
        get() = DiacriticAndGlyphNormalizer.repairMetadataMojibake(document.documentInformation?.title)

    override val rawMetadataAuthor: String?
        get() = DiacriticAndGlyphNormalizer.repairMetadataMojibake(document.documentInformation?.author)

    override val outlines: List<PdfOutlineItem> by lazy { extractOutlines() }

    override fun probePage(pageIndex: Int): ProbedPage {
        val page = document.getPage(pageIndex)
        val mediaBox = page.cropBox ?: page.mediaBox
        val widthPt = mediaBox.width
        val heightPt = mediaBox.height

        val glyphs = extractGlyphs(pageIndex)
        val graphics = extractGraphics(page, widthPt, heightPt)
        val links = extractLinks(page, widthPt, heightPt)

        return ProbedPage(
            pageIndex = pageIndex,
            widthPt = widthPt,
            heightPt = heightPt,
            glyphs = glyphs,
            graphics = graphics,
            links = links
        )
    }

    override fun probePageText(pageIndex: Int): ProbedPage {
        val page = document.getPage(pageIndex)
        val box = page.cropBox ?: page.mediaBox
        return ProbedPage(
            pageIndex = pageIndex,
            widthPt = box.width,
            heightPt = box.height,
            glyphs = extractGlyphs(pageIndex),
            graphics = emptyList(),
            links = emptyList()
        )
    }

    override fun renderRegionPng(
        pageIndex: Int,
        normRect: NormalizedRect,
        dpi: Int,
        transparentInk: Boolean
    ): ByteArray {
        val clamped = normRect.clamped()
        if (clamped.width < 0.005f || clamped.height < 0.005f) return ByteArray(0)

        val fullImage = getOrRenderPage(pageIndex, dpi)
        val x = (clamped.x0 * fullImage.width).roundToInt().coerceIn(0, fullImage.width - 1)
        val y = (clamped.y0 * fullImage.height).roundToInt().coerceIn(0, fullImage.height - 1)
        val w = (clamped.width * fullImage.width).roundToInt().coerceIn(1, fullImage.width - x)
        val h = (clamped.height * fullImage.height).roundToInt().coerceIn(1, fullImage.height - y)

        val sub = fullImage.getSubimage(x, y, w, h)
        val outputImg = if (transparentInk) convertToTransparentInk(sub) else sub
        val baos = ByteArrayOutputStream()
        ImageIO.write(outputImg, "PNG", baos)
        return baos.toByteArray()
    }

    private fun getOrRenderPage(pageIndex: Int, dpi: Int): BufferedImage {
        val current = cachedBitmap
        if (current != null && cachedPageIndex == pageIndex && cachedDpi == dpi) {
            return current
        }
        val rendered = renderer.renderImageWithDPI(pageIndex, dpi.toFloat(), ImageType.RGB)
        cachedPageIndex = pageIndex
        cachedDpi = dpi
        cachedBitmap = rendered
        return rendered
    }

    private fun convertToTransparentInk(src: BufferedImage): BufferedImage {
        val w = src.width
        val h = src.height
        val dst = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)
        for (py in 0 until h) {
            for (px in 0 until w) {
                val rgb = src.getRGB(px, py)
                val r = (rgb shr 16) and 0xFF
                val g = (rgb shr 8) and 0xFF
                val b = rgb and 0xFF
                val lum = (0.299 * r + 0.587 * g + 0.114 * b)
                val alpha = (((244.0 - lum) * 255.0) / 184.0).roundToInt().coerceIn(0, 255)
                val argb = if (alpha < 10) {
                    0x00000000
                } else {
                    (alpha shl 24) or (0x1E shl 16) or (0x1C shl 8) or 0x1A
                }
                dst.setRGB(px, py, argb)
            }
        }
        return dst
    }

    private fun extractGlyphs(pageIndex: Int): List<GlyphPosition> {
        val glyphs = ArrayList<GlyphPosition>(2048)
        val stripper = object : PDFTextStripper() {
            init {
                startPage = pageIndex + 1
                endPage = pageIndex + 1
                sortByPosition = false
            }

            override fun processTextPosition(text: TextPosition) {
                val font = text.font
                val fontName = font?.name ?: ""
                val lowerFont = fontName.lowercase()
                val isBold = lowerFont.contains("bold") || lowerFont.contains("bx") || lowerFont.contains("demi") || lowerFont.contains("black") || lowerFont.contains("heavy") || lowerFont.contains("medi")
                val isItalic = lowerFont.contains("italic") || lowerFont.contains("oblique") || lowerFont.contains("ti") && lowerFont.contains("cm") || lowerFont.contains("sl")
                val isMath = lowerFont.contains("cmmi") || lowerFont.contains("cmsy") || lowerFont.contains("cmex") || lowerFont.contains("msbm") || lowerFont.contains("msam") || lowerFont.contains("math") || lowerFont.contains("symbol") || lowerFont.contains("stix")

                val rawCode = text.characterCodes?.firstOrNull() ?: -1
                val rawUnicode = text.unicode
                val glyphName = if (rawCode >= 0 && (rawUnicode.isNullOrEmpty() || rawUnicode.contains('\uFFFD'))) {
                    try {
                        (font as? PDSimpleFont)?.encoding?.getName(rawCode)
                    } catch (_: Exception) {
                        null
                    }
                } else {
                    null
                }
                val unicode = DiacriticAndGlyphNormalizer.decodeGlyphText(
                    rawUnicode = rawUnicode,
                    glyphName = glyphName,
                    rawCode = rawCode,
                    isMathFont = isMath
                )
                if (unicode.isEmpty()) return

                val matrix = text.textMatrix
                val angleRad = atan2(matrix.shearY.toDouble(), matrix.scaleX.toDouble())
                val angleDeg = Math.toDegrees(angleRad).toFloat()

                // PDFBox's fontSizeInPt omits the page CTM, inflating font sizes 4x-10x on Word/GDI scaled-CTM PDFs;
                // yScale/xScale come from textRenderingMatrix (Tf * Tm * CTM) and give true user-space points.
                val renderedScale = abs(text.yScale).takeIf { it > 0.5f && it < 120f }
                    ?: abs(text.xScale).takeIf { it > 0.5f && it < 120f }
                val fontPt = when {
                    renderedScale != null && (renderedScale >= 2.0f || text.heightDir <= 2.0f) -> renderedScale
                    text.heightDir in 2.0f..90f -> (text.heightDir * 1.35f).coerceIn(4f, 96f)
                    text.fontSizeInPt in 2.0f..96f -> text.fontSizeInPt
                    else -> (renderedScale ?: text.heightDir).coerceIn(4f, 72f)
                }
                val h = text.heightDir.takeIf { it in 0.5f..(fontPt * 1.8f) } ?: fontPt
                val w = text.widthDirAdj.coerceAtLeast(0.5f)
                val baseline = text.yDirAdj
                val topY = (baseline - h).coerceAtLeast(0f)
                val validSpace = text.widthOfSpace.takeIf { it >= fontPt * 0.16f && it <= fontPt * 0.50f } ?: 0f

                glyphs.add(
                    GlyphPosition(
                        unicode = unicode,
                        x = text.xDirAdj,
                        y = topY,
                        width = w,
                        height = h,
                        baselineY = baseline,
                        fontSizePt = fontPt,
                        fontName = fontName,
                        isBold = isBold,
                        isItalic = isItalic,
                        isMathFont = isMath,
                        rotationDeg = angleDeg,
                        spaceWidth = validSpace
                    )
                )
            }
        }
        stripper.getText(document)
        return glyphs
    }

    private fun extractGraphics(page: PDPage, widthPt: Float, heightPt: Float): List<GraphicRegion> {
        val regions = mutableListOf<GraphicRegion>()
        val engine = object : PDFGraphicsStreamEngine(page) {
            private val path = GeneralPath()

            override fun appendRectangle(p0: Point2D, p1: Point2D, p2: Point2D, p3: Point2D) {
                path.moveTo(p0.x, p0.y)
                path.lineTo(p1.x, p1.y)
                path.lineTo(p2.x, p2.y)
                path.lineTo(p3.x, p3.y)
                path.closePath()
            }

            override fun drawImage(pdImage: PDImage) {
                val ctm = graphicsState.currentTransformationMatrix
                val x = ctm.translateX
                val y = ctm.translateY
                val w = abs(ctm.scalingFactorX)
                val h = abs(ctm.scalingFactorY)
                if (w >= 8f && h >= 8f) {
                    val x0 = minOf(x, x + ctm.scalingFactorX).coerceIn(0f, widthPt)
                    val x1 = maxOf(x, x + ctm.scalingFactorX).coerceIn(0f, widthPt)
                    val yPdfMin = minOf(y, y + ctm.scalingFactorY)
                    val yPdfMax = maxOf(y, y + ctm.scalingFactorY)
                    val y0 = (heightPt - yPdfMax).coerceIn(0f, heightPt)
                    val y1 = (heightPt - yPdfMin).coerceIn(0f, heightPt)
                    regions.add(GraphicRegion(x0, y0, x1, y1, GraphicKind.BITMAP))
                }
            }

            override fun clip(windingRule: Int) {}
            override fun moveTo(x: Float, y: Float) { path.moveTo(x.toDouble(), y.toDouble()) }
            override fun lineTo(x: Float, y: Float) { path.lineTo(x.toDouble(), y.toDouble()) }
            override fun curveTo(x1: Float, y1: Float, x2: Float, y2: Float, x3: Float, y3: Float) {
                path.curveTo(x1.toDouble(), y1.toDouble(), x2.toDouble(), y2.toDouble(), x3.toDouble(), y3.toDouble())
            }
            override fun getCurrentPoint(): Point2D = path.currentPoint ?: Point2D.Float(0f, 0f)
            override fun closePath() { path.closePath() }
            override fun endPath() { path.reset() }
            override fun strokePath() { recordCurrentPath(); path.reset() }
            override fun fillPath(windingRule: Int) { recordCurrentPath(); path.reset() }
            override fun fillAndStrokePath(windingRule: Int) { recordCurrentPath(); path.reset() }
            override fun shadingFill(shadingName: COSName) {}

            private fun recordCurrentPath() {
                val b: Rectangle2D = path.bounds2D ?: return
                val w = b.width.toFloat()
                val h = b.height.toFloat()
                if (w < 1f && h < 1f) return
                val x0 = b.minX.toFloat().coerceIn(0f, widthPt)
                val x1 = b.maxX.toFloat().coerceIn(0f, widthPt)
                val y0 = (heightPt - b.maxY.toFloat()).coerceIn(0f, heightPt)
                val y1 = (heightPt - b.minY.toFloat()).coerceIn(0f, heightPt)

                val kind = when {
                    h <= 3.0f && w >= 18f -> GraphicKind.HORIZONTAL_RULE
                    w <= 3.0f && h >= 18f -> GraphicKind.VERTICAL_RULE
                    else -> GraphicKind.VECTOR_CLUSTER
                }
                regions.add(GraphicRegion(x0, y0, x1, y1, kind))
            }
        }
        try {
            engine.processPage(page)
        } catch (_: Exception) {
            // Gracefully keep extracted glyphs if malformed vector stream exists on a page
        }
        return regions
    }

    private fun extractLinks(page: PDPage, widthPt: Float, heightPt: Float): List<PdfInternalLink> {
        val out = mutableListOf<PdfInternalLink>()
        val annotations = try { page.annotations } catch (_: Exception) { emptyList() }
        for (ann in annotations) {
            if (ann !is PDAnnotationLink) continue
            val rect = ann.rectangle ?: continue
            val norm = NormalizedRect(
                x0 = (rect.lowerLeftX / widthPt).coerceIn(0f, 1f),
                y0 = ((heightPt - rect.upperRightY) / heightPt).coerceIn(0f, 1f),
                x1 = (rect.upperRightX / widthPt).coerceIn(0f, 1f),
                y1 = ((heightPt - rect.lowerLeftY) / heightPt).coerceIn(0f, 1f)
            )
            var dest = try { ann.destination } catch (_: Exception) { null }
            var uri: String? = null
            if (dest == null) {
                when (val act = try { ann.action } catch (_: Exception) { null }) {
                    is PDActionGoTo -> dest = try { act.destination } catch (_: Exception) { null }
                    is PDActionURI -> uri = act.uri
                }
            }
            if (dest is PDNamedDestination) {
                dest = try { document.documentCatalog.findNamedDestinationPage(dest) } catch (_: Exception) { null }
            }
            if (dest is PDPageDestination) {
                val targetIdx = try { dest.retrievePageNumber() } catch (_: Exception) { -1 }
                val targetHeightPt = if (targetIdx in 0 until document.numberOfPages) {
                    val targetBox = document.getPage(targetIdx).let { it.cropBox ?: it.mediaBox }
                    targetBox.height.takeIf { it > 0f } ?: heightPt
                } else {
                    heightPt
                }
                val targetY = when {
                    dest is PDPageXYZDestination && dest.top > 0 -> ((targetHeightPt - dest.top) / targetHeightPt).coerceIn(0f, 1f)
                    dest is PDPageFitHeightDestination -> null
                    dest is PDPageFitWidthDestination && dest.top > 0 -> ((targetHeightPt - dest.top) / targetHeightPt).coerceIn(0f, 1f)
                    else -> null
                }
                if (targetIdx >= 0) {
                    out.add(PdfInternalLink(norm, targetIdx, targetY, null))
                }
            } else if (uri != null) {
                out.add(PdfInternalLink(norm, null, null, uri))
            }
        }
        return out
    }

    private fun extractOutlines(): List<PdfOutlineItem> {
        val root = document.documentCatalog?.documentOutline ?: return emptyList()
        val result = mutableListOf<PdfOutlineItem>()
        fun walk(node: PDOutlineItem?, level: Int) {
            var cur = node
            var guard = 0
            while (cur != null && guard++ < 2000) {
                val destPage = try { cur.findDestinationPage(document) } catch (_: Exception) { null }
                val idx = if (destPage != null) document.pages.indexOf(destPage) else -1
                val cleanTitle = DiacriticAndGlyphNormalizer.repairMetadataMojibake(cur.title)?.trim()
                if (idx >= 0 && !cleanTitle.isNullOrBlank()) {
                    result.add(PdfOutlineItem(cleanTitle, idx, level))
                }
                if (level < 4) walk(cur.firstChild, level + 1)
                cur = cur.nextSibling
            }
        }
        walk(root.firstChild, 1)
        return result
    }

    override fun close() {
        cachedBitmap = null
        document.close()
    }
}
