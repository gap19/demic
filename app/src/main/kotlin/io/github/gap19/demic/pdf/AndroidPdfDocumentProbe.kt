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
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.font.PDSimpleFont
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImage
import com.tom_roush.pdfbox.pdmodel.interactive.action.PDActionGoTo
import com.tom_roush.pdfbox.pdmodel.interactive.action.PDActionURI
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDNamedDestination
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageDestination
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageFitWidthDestination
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
import io.github.gap19.demic.core.pipeline.DiacriticAndGlyphNormalizer
import io.github.gap19.demic.core.pipeline.PdfDocumentProbe
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.roundToInt

class AndroidPdfDocumentProbe(pdfFile: File) : PdfDocumentProbe {

    // Mixed memory mode spills large parsed structures to a scratch file instead of the heap
    private val document: PDDocument = PDDocument.load(pdfFile, MemoryUsageSetting.setupMixed(PARSER_MAIN_MEMORY_BYTES))
    private val pfd: ParcelFileDescriptor = ParcelFileDescriptor.open(pdfFile, ParcelFileDescriptor.MODE_READ_ONLY)
    private val nativeRenderer: PdfRenderer = try {
        PdfRenderer(pfd)
    } catch (t: Throwable) {
        try { pfd.close() } catch (_: Exception) {}
        try { document.close() } catch (_: Exception) {}
        throw t
    }

    override val pageCount: Int
        get() = document.numberOfPages

    override val rawMetadataTitle: String?
        get() = DiacriticAndGlyphNormalizer.repairMetadataMojibake(document.documentInformation?.title)

    override val rawMetadataAuthor: String?
        get() = DiacriticAndGlyphNormalizer.repairMetadataMojibake(document.documentInformation?.author)

    override val outlines: List<PdfOutlineItem> by lazy { extractOutlines() }

    override fun probePage(pageIndex: Int): ProbedPage {
        val page = document.getPage(pageIndex)
        val box = page.cropBox ?: page.mediaBox
        return ProbedPage(
            pageIndex = pageIndex,
            widthPt = box.width,
            heightPt = box.height,
            glyphs = extractGlyphs(pageIndex),
            graphics = extractGraphics(page, box.width, box.height),
            links = extractLinks(page, box.width, box.height)
        )
    }

    override fun probePageText(pageIndex: Int): ProbedPage {
        val page = document.getPage(pageIndex)
        val box = page.cropBox ?: page.mediaBox
        return ProbedPage(pageIndex, box.width, box.height, extractGlyphs(pageIndex), emptyList(), emptyList())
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
            val regionWidthPt = clamped.width * page.width
            val regionHeightPt = clamped.height * page.height
            // Reduce the scale (instead of truncating the crop) so large regions always fit
            val scale = minOf(
                dpi / 72f,
                MAX_CROP_PX / regionWidthPt.coerceAtLeast(1f),
                MAX_CROP_PX / regionHeightPt.coerceAtLeast(1f)
            ).coerceAtLeast(0.5f)
            val fullW = (page.width * scale).roundToInt().coerceAtLeast(1)
            val fullH = (page.height * scale).roundToInt().coerceAtLeast(1)

            val cropX = (clamped.x0 * fullW).roundToInt().coerceIn(0, fullW - 1)
            val cropY = (clamped.y0 * fullH).roundToInt().coerceIn(0, fullH - 1)
            val cropW = (clamped.width * fullW).roundToInt().coerceIn(1, fullW - cropX)
            val cropH = (clamped.height * fullH).roundToInt().coerceIn(1, fullH - cropY)

            val bitmap = Bitmap.createBitmap(cropW, cropH, Bitmap.Config.ARGB_8888)
            try {
                Canvas(bitmap).drawColor(Color.WHITE)
                val matrix = Matrix().apply {
                    postScale(scale, scale)
                    postTranslate(-cropX.toFloat(), -cropY.toFloat())
                }
                page.render(bitmap, null, matrix, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                if (transparentInk) applyTransparentInkInPlace(bitmap)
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
            val h = (page.height * scale).roundToInt().coerceAtLeast(1)
            val bmp = Bitmap.createBitmap(maxWidthPx, h, Bitmap.Config.ARGB_8888)
            try {
                Canvas(bmp).drawColor(Color.WHITE)
                page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                destinationFile.parentFile?.mkdirs()
                FileOutputStream(destinationFile).use { out -> bmp.compress(Bitmap.CompressFormat.PNG, 90, out) }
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
            pixels[i] = if (alpha < 10) 0 else (alpha shl 24) or (0x1E shl 16) or (0x1C shl 8) or 0x1A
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
                val font = text.font
                val fontName = font?.name ?: ""
                val lowerFont = fontName.lowercase()
                val isBold = lowerFont.contains("bold") || lowerFont.contains("bx") || lowerFont.contains("demi") ||
                    lowerFont.contains("black") || lowerFont.contains("heavy") || lowerFont.contains("medi")
                val isItalic = lowerFont.contains("italic") || lowerFont.contains("oblique") ||
                    (lowerFont.contains("ti") && lowerFont.contains("cm")) || lowerFont.contains("sl")
                val isMath = lowerFont.contains("cmmi") || lowerFont.contains("cmsy") || lowerFont.contains("cmex") ||
                    lowerFont.contains("msbm") || lowerFont.contains("msam") || lowerFont.contains("math") ||
                    lowerFont.contains("symbol") || lowerFont.contains("stix")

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
                val angleDeg = Math.toDegrees(atan2(matrix.shearY.toDouble(), matrix.scaleX.toDouble())).toFloat()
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
                val baseline = text.yDirAdj
                val validSpace = text.widthOfSpace.takeIf { it >= fontPt * 0.16f && it <= fontPt * 0.50f } ?: 0f

                glyphs.add(
                    GlyphPosition(
                        unicode = unicode,
                        x = text.xDirAdj,
                        y = (baseline - h).coerceAtLeast(0f),
                        width = text.widthDirAdj.coerceAtLeast(0.5f),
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
                if (abs(ctm.scalingFactorX) >= 8f && abs(ctm.scalingFactorY) >= 8f) {
                    val x0 = minOf(x, x + ctm.scalingFactorX).coerceIn(0f, widthPt)
                    val x1 = maxOf(x, x + ctm.scalingFactorX).coerceIn(0f, widthPt)
                    val yPdfMin = minOf(y, y + ctm.scalingFactorY)
                    val yPdfMax = maxOf(y, y + ctm.scalingFactorY)
                    regions.add(
                        GraphicRegion(
                            x0,
                            (heightPt - yPdfMax).coerceIn(0f, heightPt),
                            x1,
                            (heightPt - yPdfMin).coerceIn(0f, heightPt),
                            GraphicKind.BITMAP
                        )
                    )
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

            @Suppress("DEPRECATION")
            private fun recordCurrentPath() {
                path.computeBounds(bounds, true)
                val w = bounds.width()
                val h = bounds.height()
                if (w < 1f && h < 1f) return
                val kind = when {
                    h <= 3.0f && w >= 18f -> GraphicKind.HORIZONTAL_RULE
                    w <= 3.0f && h >= 18f -> GraphicKind.VERTICAL_RULE
                    else -> GraphicKind.VECTOR_CLUSTER
                }
                regions.add(
                    GraphicRegion(
                        bounds.left.coerceIn(0f, widthPt),
                        (heightPt - bounds.bottom).coerceIn(0f, heightPt),
                        bounds.right.coerceIn(0f, widthPt),
                        (heightPt - bounds.top).coerceIn(0f, heightPt),
                        kind
                    )
                )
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
                    dest is PDPageFitWidthDestination && dest.top > 0 -> ((targetHeightPt - dest.top) / targetHeightPt).coerceIn(0f, 1f)
                    else -> null
                }
                if (targetIdx >= 0) out.add(PdfInternalLink(norm, targetIdx, targetY, null))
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
                if (idx >= 0 && !cleanTitle.isNullOrBlank()) result.add(PdfOutlineItem(cleanTitle, idx, level))
                if (level < 4) walk(cur.firstChild, level + 1)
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
        private const val MAX_CROP_PX = 2200f
        private const val PARSER_MAIN_MEMORY_BYTES = 48L * 1024 * 1024
    }
}

/**
 * Persistent PdfRenderer session for the original PDF mirror. Calls after [close]
 * return null instead of touching a released native renderer.
 */
class PdfPageRenderSession(pdfFile: File) : Closeable {
    private val pfd: ParcelFileDescriptor = ParcelFileDescriptor.open(pdfFile, ParcelFileDescriptor.MODE_READ_ONLY)
    private val renderer: PdfRenderer = PdfRenderer(pfd)
    private var closed = false

    val pageCount: Int
        @Synchronized get() = if (closed) 0 else renderer.pageCount

    @Synchronized
    fun renderPage(pageIndex: Int, targetWidthPx: Int): Bitmap? {
        if (closed || pageIndex !in 0 until renderer.pageCount) return null
        renderer.openPage(pageIndex).use { page ->
            val width = targetWidthPx.coerceIn(480, 2400)
            val scale = width.toFloat() / page.width.coerceAtLeast(1)
            val height = (page.height * scale).roundToInt().coerceIn(1, 3600)
            val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            Canvas(bmp).drawColor(Color.WHITE)
            page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            return bmp
        }
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        try { renderer.close() } catch (_: Exception) {}
        try { pfd.close() } catch (_: Exception) {}
    }
}
