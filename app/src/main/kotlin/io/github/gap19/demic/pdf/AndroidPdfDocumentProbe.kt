package io.github.gap19.demic.pdf

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Path
import android.graphics.PointF
import android.graphics.RectF
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import com.tom_roush.pdfbox.contentstream.PDFGraphicsStreamEngine
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImage
import com.tom_roush.pdfbox.pdmodel.interactive.action.PDActionGoTo
import com.tom_roush.pdfbox.pdmodel.interactive.action.PDActionURI
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDNamedDestination
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageDestination
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageXYZDestination
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import io.github.gap19.demic.core.model.GlyphPosition
import io.github.gap19.demic.core.model.GraphicKind
import io.github.gap19.demic.core.model.GraphicRegion
import io.github.gap19.demic.core.model.NormalizedRect
import io.github.gap19.demic.core.model.PdfInternalLink
import io.github.gap19.demic.core.model.PdfOutlineItem
import io.github.gap19.demic.core.model.ProbedPage
import io.github.gap19.demic.core.pipeline.PdfDocumentProbe
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.roundToInt

class AndroidPdfDocumentProbe(private val pdfFile: File) : PdfDocumentProbe {

    private val document: PDDocument = PDDocument.load(pdfFile)
    private val pfd: ParcelFileDescriptor = ParcelFileDescriptor.open(pdfFile, ParcelFileDescriptor.MODE_READ_ONLY)
    private val nativeRenderer: PdfRenderer = PdfRenderer(pfd)

    override val pageCount: Int
        get() = document.numberOfPages

    override val rawMetadataTitle: String?
        get() = document.documentInformation?.title

    override val rawMetadataAuthor: String?
        get() = document.documentInformation?.author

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

    override fun renderRegionPng(
        pageIndex: Int,
        normRect: NormalizedRect,
        dpi: Int,
        transparentInk: Boolean
    ): ByteArray {
        val clamped = normRect.clamped()
        if (clamped.width < 0.005f || clamped.height < 0.005f) return ByteArray(0)
        if (pageIndex !in 0 until nativeRenderer.pageCount) return ByteArray(0)

        nativeRenderer.openPage(pageIndex).use { page ->
            val scale = (dpi / 72f).coerceIn(1.2f, 4.2f)
            val fullW = (page.width * scale).roundToInt().coerceAtLeast(1)
            val fullH = (page.height * scale).roundToInt().coerceAtLeast(1)

            val cropX = (clamped.x0 * fullW).roundToInt().coerceIn(0, fullW - 1)
            val cropY = (clamped.y0 * fullH).roundToInt().coerceIn(0, fullH - 1)
            val cropW = (clamped.width * fullW).roundToInt().coerceIn(1, (fullW - cropX).coerceAtMost(2200))
            val cropH = (clamped.height * fullH).roundToInt().coerceIn(1, (fullH - cropY).coerceAtMost(2200))

            // Render directly into the cropped target bitmap via Matrix translation to keep RAM tiny
            val bitmap = Bitmap.createBitmap(cropW, cropH, Bitmap.Config.ARGB_8888)
            try {
                Canvas(bitmap).drawColor(Color.WHITE)
                val matrix = Matrix().apply {
                    postScale(scale, scale)
                    postTranslate(-cropX.toFloat(), -cropY.toFloat())
                }
                page.render(bitmap, null, matrix, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)

                if (transparentInk) {
                    applyTransparentInkInPlace(bitmap)
                }

                val baos = ByteArrayOutputStream()
                bitmap.compress(Bitmap.CompressFormat.PNG, 95, baos)
                return baos.toByteArray()
            } finally {
                bitmap.recycle()
            }
        }
    }

    fun renderCoverThumbnail(destinationFile: File, maxWidthPx: Int = 260) {
        if (nativeRenderer.pageCount <= 0) return
        nativeRenderer.openPage(0).use { page ->
            val scale = maxWidthPx.toFloat() / page.width.coerceAtLeast(1)
            val w = maxWidthPx
            val h = (page.height * scale).roundToInt().coerceAtLeast(1)
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            try {
                Canvas(bmp).drawColor(Color.WHITE)
                page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                destinationFile.parentFile?.mkdirs()
                FileOutputStream(destinationFile).use { out ->
                    bmp.compress(Bitmap.CompressFormat.PNG, 90, out)
                }
            } finally {
                bmp.recycle()
            }
        }
    }

    private fun applyTransparentInkInPlace(bitmap: Bitmap) {
        val w = bitmap.width
        val h = bitmap.height
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        for (i in pixels.indices) {
            val rgb = pixels[i]
            val r = (rgb shr 16) and 0xFF
            val g = (rgb shr 8) and 0xFF
            val b = rgb and 0xFF
            val lum = 0.299 * r + 0.587 * g + 0.114 * b
            val alpha = (((244.0 - lum) * 255.0) / 184.0).roundToInt().coerceIn(0, 255)
            pixels[i] = if (alpha < 10) {
                0x00000000
            } else {
                (alpha shl 24) or (0x1E shl 16) or (0x1C shl 8) or 0x1A
            }
        }
        bitmap.setPixels(pixels, 0, w, 0, 0, w, h)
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
                val unicode = text.unicode ?: return
                if (unicode.isEmpty()) return
                val fontName = text.font?.name ?: ""
                val lowerFont = fontName.lowercase()
                val isBold = lowerFont.contains("bold") || lowerFont.contains("bx") || lowerFont.contains("demi") || lowerFont.contains("black") || lowerFont.contains("heavy") || lowerFont.contains("medi")
                val isItalic = lowerFont.contains("italic") || lowerFont.contains("oblique") || (lowerFont.contains("ti") && lowerFont.contains("cm")) || lowerFont.contains("sl")
                val isMath = lowerFont.contains("cmmi") || lowerFont.contains("cmsy") || lowerFont.contains("cmex") || lowerFont.contains("msbm") || lowerFont.contains("msam") || lowerFont.contains("math") || lowerFont.contains("symbol") || lowerFont.contains("stix")

                val matrix = text.textMatrix
                val angleRad = atan2(matrix.shearY.toDouble(), matrix.scaleX.toDouble())
                val angleDeg = Math.toDegrees(angleRad).toFloat()

                val rawFontPt = maxOf(text.fontSizeInPt, abs(text.xScale))
                val fontPt = rawFontPt.takeIf { it > 0.5f && it < 120f } ?: text.heightDir.coerceIn(4f, 72f)
                val h = text.heightDir.takeIf { it > 0.5f } ?: fontPt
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
            private val path = Path()
            private var lastPt = PointF(0f, 0f)
            private val bounds = RectF()

            override fun appendRectangle(p0: PointF, p1: PointF, p2: PointF, p3: PointF) {
                path.moveTo(p0.x, p0.y)
                path.lineTo(p1.x, p1.y)
                path.lineTo(p2.x, p2.y)
                path.lineTo(p3.x, p3.y)
                path.close()
                lastPt = p0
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

            override fun clip(windingRule: Path.FillType) {}
            override fun moveTo(x: Float, y: Float) {
                path.moveTo(x, y)
                lastPt = PointF(x, y)
            }
            override fun lineTo(x: Float, y: Float) {
                path.lineTo(x, y)
                lastPt = PointF(x, y)
            }
            override fun curveTo(x1: Float, y1: Float, x2: Float, y2: Float, x3: Float, y3: Float) {
                path.cubicTo(x1, y1, x2, y2, x3, y3)
                lastPt = PointF(x3, y3)
            }
            override fun getCurrentPoint(): PointF = lastPt
            override fun closePath() { path.close() }
            override fun endPath() { path.reset() }
            override fun strokePath() { recordCurrentPath(); path.reset() }
            override fun fillPath(windingRule: Path.FillType) { recordCurrentPath(); path.reset() }
            override fun fillAndStrokePath(windingRule: Path.FillType) { recordCurrentPath(); path.reset() }
            override fun shadingFill(shadingName: COSName) {}

            private fun recordCurrentPath() {
                path.computeBounds(bounds, true)
                val w = bounds.width()
                val h = bounds.height()
                if (w < 1f && h < 1f) return
                val x0 = bounds.left.coerceIn(0f, widthPt)
                val x1 = bounds.right.coerceIn(0f, widthPt)
                val y0 = (heightPt - bounds.bottom).coerceIn(0f, heightPt)
                val y1 = (heightPt - bounds.top).coerceIn(0f, heightPt)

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
            // Keep extracted glyphs if a page contains malformed vector operators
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
            var dest = ann.destination
            var uri: String? = null
            if (dest == null) {
                when (val act = ann.action) {
                    is PDActionGoTo -> dest = act.destination
                    is PDActionURI -> uri = act.uri
                }
            }
            if (dest is PDNamedDestination) {
                dest = try { document.documentCatalog.findNamedDestinationPage(dest) } catch (_: Exception) { null }
            }
            if (dest is PDPageDestination) {
                val targetIdx = try { dest.retrievePageNumber() } catch (_: Exception) { -1 }
                val targetY = if (dest is PDPageXYZDestination && dest.top > 0) {
                    ((heightPt - dest.top) / heightPt).coerceIn(0f, 1f)
                } else null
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
            while (cur != null) {
                val destPage = try { cur.findDestinationPage(document) } catch (_: Exception) { null }
                val idx = if (destPage != null) document.pages.indexOf(destPage) else -1
                if (idx >= 0 && !cur.title.isNullOrBlank()) {
                    result.add(PdfOutlineItem(cur.title.trim(), idx, level))
                }
                walk(cur.firstChild, level + 1)
                cur = cur.nextSibling
            }
        }
        walk(root.firstChild, 1)
        return result
    }

    override fun close() {
        try { nativeRenderer.close() } catch (_: Exception) {}
        try { pfd.close() } catch (_: Exception) {}
        try { document.close() } catch (_: Exception) {}
    }

    companion object {
        fun renderFullPageBitmap(pdfFile: File, pageIndex: Int, targetWidthPx: Int): Bitmap? {
            if (!pdfFile.isFile) return null
            PdfPageRenderSession(pdfFile).use { session ->
                return session.renderPage(pageIndex, targetWidthPx)
            }
        }
    }
}

/**
 * Maintains a persistent PdfRenderer session for smooth page flipping in the original PDF mirror.
 */
class PdfPageRenderSession(pdfFile: File) : Closeable {
    private val pfd: ParcelFileDescriptor = ParcelFileDescriptor.open(pdfFile, ParcelFileDescriptor.MODE_READ_ONLY)
    private val renderer: PdfRenderer = PdfRenderer(pfd)

    @Synchronized
    fun renderPage(pageIndex: Int, targetWidthPx: Int): Bitmap? {
        if (pageIndex !in 0 until renderer.pageCount) return null
        renderer.openPage(pageIndex).use { page ->
            val clampedW = targetWidthPx.coerceIn(600, 2200)
            val scale = clampedW.toFloat() / page.width.coerceAtLeast(1)
            val h = (page.height * scale).roundToInt().coerceAtLeast(1)
            val bmp = Bitmap.createBitmap(clampedW, h, Bitmap.Config.ARGB_8888)
            Canvas(bmp).drawColor(Color.WHITE)
            page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            return bmp
        }
    }

    @Synchronized
    override fun close() {
        try { renderer.close() } catch (_: Exception) {}
        try { pfd.close() } catch (_: Exception) {}
    }
}
