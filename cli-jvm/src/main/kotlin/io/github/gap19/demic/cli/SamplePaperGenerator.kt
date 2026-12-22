package io.github.gap19.demic.cli

import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.PDPageContentStream
import org.apache.pdfbox.pdmodel.common.PDRectangle
import org.apache.pdfbox.pdmodel.font.PDType1Font
import java.awt.Color
import java.io.File

/**
 * Generates an original, clean-room, MIT/CC0 two-column academic demonstration PDF
 * used both in automated tests and as an optional built-in sample inside Demic.
 */
object SamplePaperGenerator {

    fun generate(outputFile: File) {
        outputFile.parentFile?.mkdirs()
        PDDocument().use { doc ->
            doc.documentInformation.title = "Adaptive Reflow Strategies for Academic Reading on Compact Screens"
            doc.documentInformation.author = "Demic Open Source Contributors"

            // Page 1: Full-width title/authors/abstract + two-column body + vector figure
            val p1 = PDPage(PDRectangle.A4)
            doc.addPage(p1)
            PDPageContentStream(doc, p1).use { cs ->
                // Running header
                drawText(cs, PDType1Font.HELVETICA, 8f, 54f, 812f, "Journal of Portable Document Engineering, Vol. 1, 2026")
                drawText(cs, PDType1Font.HELVETICA, 8f, 520f, 812f, "1")

                // Centered title
                drawText(cs, PDType1Font.TIMES_BOLD, 16f, 64f, 770f, "Adaptive Reflow Strategies for Academic Reading")
                drawText(cs, PDType1Font.TIMES_BOLD, 16f, 168f, 750f, "on Compact Mobile Screens")
                drawText(cs, PDType1Font.TIMES_ROMAN, 10.5f, 182f, 728f, "Demic Open Source Contributors")
                drawText(cs, PDType1Font.TIMES_ITALIC, 9f, 174f, 714f, "Independent Offline Document Research Group")

                // Abstract spanning width
                drawText(cs, PDType1Font.TIMES_BOLD, 10.5f, 54f, 686f, "Abstract")
                val abstractLines = listOf(
                    "Reading two-column scientific publications on smartphones with screens under seven inches requires",
                    "constant horizontal panning and repeated pinch zooming. This demonstration manuscript illustrates",
                    "deterministic offline segmentation, dehyphenation, vector figure extraction, responsive academic",
                    "tables, and clickable bibliographic previews without external cloud services [1, 2]."
                )
                var y = 670f
                for (line in abstractLines) {
                    drawText(cs, PDType1Font.TIMES_ROMAN, 9.5f, 54f, y, line)
                    y -= 13f
                }

                // Left column
                var ly = 602f
                drawText(cs, PDType1Font.TIMES_BOLD, 11f, 54f, ly, "1. Introduction")
                ly -= 16f
                val leftCol = listOf(
                    "Scientific articles are conventionally typeset for",
                    "printed A4 or US Letter paper using multi-column",
                    "grids that optimize line length on desktop moni-",
                    "tors and physical sheets [1]. On compact displays,",
                    "however, fixed layouts disrupt reading continuity",
                    "and increase ocular fatigue during long study",
                    "sessions (Bringhurst, 2012).",
                    "",
                    "Deterministic local analysis recovers the under-",
                    "lying document hierarchy directly on the reader's",
                    "device. As illustrated in Figure 1, geometric pro-",
                    "jection separates column gutters before merging",
                    "broken lines and isolating mathematical blocks.",
                    "Because all stages execute offline, personal and",
                    "institutional libraries remain strictly private [2]."
                )
                for (line in leftCol) {
                    if (line.isNotEmpty()) drawText(cs, PDType1Font.TIMES_ROMAN, 9.5f, 54f, ly, line)
                    ly -= 13f
                }

                // Vector chart in left column bottom
                val figX = 60f
                val figY = 235f
                val figW = 210f
                val figH = 120f
                cs.setStrokingColor(Color(40, 40, 40))
                cs.setLineWidth(0.9f)
                cs.moveTo(figX + 24f, figY + 20f)
                cs.lineTo(figX + 24f, figY + figH - 12f)
                cs.moveTo(figX + 24f, figY + 20f)
                cs.lineTo(figX + figW - 10f, figY + 20f)
                cs.stroke()

                val barHeights = listOf(42f, 68f, 88f, 76f)
                val barLabels = listOf("1-Col", "2-Col", "Mixed", "Thesis")
                cs.setNonStrokingColor(Color(85, 85, 85))
                barHeights.forEachIndexed { idx, bh ->
                    val bx = figX + 40f + idx * 38f
                    cs.addRect(bx, figY + 20f, 22f, bh)
                    cs.fill()
                    cs.setNonStrokingColor(Color(30, 30, 30))
                    drawText(cs, PDType1Font.HELVETICA, 7.5f, bx, figY + 10f, barLabels[idx])
                    cs.setNonStrokingColor(Color(85, 85, 85))
                }
                cs.setNonStrokingColor(Color.BLACK)
                drawText(cs, PDType1Font.TIMES_BOLD, 8.5f, 54f, 218f, "Figure 1: Reflow extraction throughput across")
                drawText(cs, PDType1Font.TIMES_ROMAN, 8.5f, 54f, 206f, "four common academic document layouts.")

                // Right column
                var ry = 602f
                drawText(cs, PDType1Font.TIMES_BOLD, 11f, 314f, ry, "2. Layout Segmentation Model")
                ry -= 16f
                val rightCol1 = listOf(
                    "Given a page with glyph bounding boxes, the",
                    "segmenter evaluates horizontal occupancy across",
                    "the central gutter interval. Let G denote the",
                    "minimal crossing score defined in Equation (1):"
                )
                for (line in rightCol1) {
                    drawText(cs, PDType1Font.TIMES_ROMAN, 9.5f, 314f, ry, line)
                    ry -= 13f
                }

                // Display equation block
                ry -= 8f
                drawText(cs, PDType1Font.TIMES_ITALIC, 10.5f, 342f, ry, "G(x) = sum_i I(x0_i < x < x1_i) / N   (1)")
                ry -= 22f

                val rightCol2 = listOf(
                    "When G(x) remains below the column threshold",
                    "and both halves hold balanced textual mass, the",
                    "page splits cleanly into left and right reading",
                    "streams while keeping spanning banners intact.",
                    "",
                    "2.1 Bilingual Considerations",
                    "Academic manuscripts in Portuguese frequently",
                    "contain enclitic pronouns across line breaks,",
                    "such as observa-se and trata-se, which must re-",
                    "tain their grammatical hyphen during paragraph",
                    "reconstruction [3]. Table 1 summarizes the key",
                    "metrics evaluated across test templates."
                )
                for (line in rightCol2) {
                    val font = if (line.startsWith("2.1 ")) PDType1Font.TIMES_BOLD else PDType1Font.TIMES_ROMAN
                    if (line.isNotEmpty()) drawText(cs, font, 9.5f, 314f, ry, line)
                    ry -= 13f
                }

                // Footer
                drawText(cs, PDType1Font.HELVETICA, 8f, 54f, 40f, "Demic Clean-Room Demonstration Manuscript")
            }

            // Page 2: Booktabs table + Conclusion + References
            val p2 = PDPage(PDRectangle.A4)
            doc.addPage(p2)
            PDPageContentStream(doc, p2).use { cs ->
                drawText(cs, PDType1Font.HELVETICA, 8f, 54f, 812f, "Journal of Portable Document Engineering, Vol. 1, 2026")
                drawText(cs, PDType1Font.HELVETICA, 8f, 520f, 812f, "2")

                // Spanning Table 1 with booktabs rules
                drawText(cs, PDType1Font.TIMES_BOLD, 9.5f, 54f, 768f, "Table 1: Summary of deterministic offline pipeline stages and target resolutions.")
                cs.setLineWidth(1.0f)
                cs.moveTo(54f, 756f); cs.lineTo(536f, 756f); cs.stroke()
                drawText(cs, PDType1Font.TIMES_BOLD, 9f, 60f, 742f, "Stage")
                drawText(cs, PDType1Font.TIMES_BOLD, 9f, 220f, 742f, "Primary Mechanism")
                drawText(cs, PDType1Font.TIMES_BOLD, 9f, 420f, 742f, "Output Form")
                cs.setLineWidth(0.6f)
                cs.moveTo(54f, 735f); cs.lineTo(536f, 735f); cs.stroke()

                val rows = listOf(
                    Triple("Columns", "Adaptive XY-Cut projection", "Ordered text stream"),
                    Triple("Figures", "Vector and bitmap clustering", "300 DPI crop"),
                    Triple("Equations", "Math density and ink alpha", "350 DPI transparent PNG"),
                    Triple("Citations", "Hyperref and regex matcher", "Interactive sheet")
                )
                var ty = 720f
                for ((c1, c2, c3) in rows) {
                    drawText(cs, PDType1Font.TIMES_ROMAN, 9f, 60f, ty, c1)
                    drawText(cs, PDType1Font.TIMES_ROMAN, 9f, 220f, ty, c2)
                    drawText(cs, PDType1Font.TIMES_ROMAN, 9f, 420f, ty, c3)
                    ty -= 15f
                }
                cs.setLineWidth(1.0f)
                cs.moveTo(54f, ty + 8f); cs.lineTo(536f, ty + 8f); cs.stroke()

                // Left column conclusion
                var ly = 620f
                drawText(cs, PDType1Font.TIMES_BOLD, 11f, 54f, ly, "3. Conclusion")
                ly -= 16f
                val concLines = listOf(
                    "Combining deterministic PDF geometry with warm",
                    "paper typography yields a comfortable mobile",
                    "reading experience without remote processing.",
                    "Readers may toggle between reflowed text and",
                    "the exact original page at any moment to verify",
                    "fine typographical details [1, 3]."
                )
                for (line in concLines) {
                    drawText(cs, PDType1Font.TIMES_ROMAN, 9.5f, 54f, ly, line)
                    ly -= 13f
                }

                // Right column references
                var ry = 620f
                drawText(cs, PDType1Font.TIMES_BOLD, 11f, 314f, ry, "References")
                ry -= 16f
                val refs = listOf(
                    "[1] Bringhurst, R. (2012). The Elements of Typo-",
                    "graphic Style, 4th ed. Hartley & Marks.",
                    "",
                    "[2] Knuth, D. E. (1984). The TeXbook. Addison-",
                    "Wesley Professional.",
                    "",
                    "[3] Sociedade Brasileira de Computacao (2023).",
                    "Diretrizes de formatacao de artigos academicos",
                    "em lingua portuguesa. Porto Alegre."
                )
                for (line in refs) {
                    if (line.isNotEmpty()) drawText(cs, PDType1Font.TIMES_ROMAN, 8.8f, 314f, ry, line)
                    ry -= 12f
                }

                drawText(cs, PDType1Font.HELVETICA, 8f, 54f, 40f, "Demic Clean-Room Demonstration Manuscript")
            }

            doc.save(outputFile)
        }
    }

    private fun drawText(
        cs: PDPageContentStream,
        font: PDType1Font,
        size: Float,
        x: Float,
        y: Float,
        text: String
    ) {
        cs.beginText()
        cs.setFont(font, size)
        cs.newLineAtOffset(x, y)
        cs.showText(text)
        cs.endText()
    }
}
