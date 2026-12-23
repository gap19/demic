package io.github.gap19.demic.core

import io.github.gap19.demic.core.SyntheticGlyphs.line
import io.github.gap19.demic.core.model.GlyphPosition
import io.github.gap19.demic.core.model.ReflowProfile
import io.github.gap19.demic.core.pipeline.AcademicReflowEngine
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * Regressions found while auditing the RelaTe-DIA technical report (Word export, 86 pages):
 * raised footnote markers split into stray lines, bullet hanging indents split into separate
 * paragraphs, roman-numbered running footers kept as body text, and ToC page numbers glued to
 * the following entry in the article profile.
 */
class ReportLayoutRegressionTest {

    private fun convert(pages: List<List<GlyphPosition>>, profile: ReflowProfile = ReflowProfile.ARTICLE): String {
        val dir = Files.createTempDirectory("demic_report_regression").toFile()
        try {
            AcademicReflowEngine().processToCacheDir(
                probe = FakeProbe(pages.mapIndexed { idx, glyphs -> FakeProbe.page(idx, glyphs) }),
                documentId = "report",
                fallbackFileName = "report.pdf",
                outputDir = dir,
                profile = profile
            )
            return dir.listFiles()!!
                .filter { it.name.startsWith("chapter_") }
                .sortedBy { it.name }
                .joinToString("\n") { File(it.path).readText() }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun raisedFootnoteMarkerStaysInlineAsSuperscript() {
        val glyphs = mutableListOf<GlyphPosition>()
        glyphs += line("Interorganizational Systems Mapping Protocol", 72f, 90f, fontSize = 16f, bold = true)
        val first = line("These sources are considered significant as they contribute to the result", 72f, 160f)
        glyphs += first
        val markerX = first.last().xEnd + 0.4f
        glyphs += line("1", markerX, 156.4f, fontSize = 6.5f)
        glyphs += line("and the remaining analysis proceeds with every selected study.", 72f, 174f)

        val html = convert(listOf(glyphs))
        assertTrue("Raised marker must render inline as superscript: $html", html.contains("result<sup>1</sup>"))
        assertTrue(
            "Line after the marker must continue the same paragraph: $html",
            html.contains("result<sup>1</sup> and the remaining analysis")
        )
    }

    @Test
    fun bulletHangingIndentContinuationStaysInOneItem() {
        val glyphs = mutableListOf<GlyphPosition>()
        glyphs += line("Interorganizational Systems Mapping Protocol", 72f, 90f, fontSize = 16f, bold = true)
        glyphs += line("The approach structures the research question into:", 72f, 150f)
        // Bullet glyph at x=86, item text starts right after it; the wrapped line aligns with the text start
        val item = line("\u2022 Population \u2013 the observed group (research, projects, initiatives and discussions in", 86f, 168f)
        glyphs += item
        val hangX = item[1].x
        glyphs += line("interorganizational relationships management);", hangX, 182f)
        glyphs += line("\u2022 Intervention \u2013 what is going to be observed in the planned mapping study.", 86f, 200f)

        val html = convert(listOf(glyphs))
        assertTrue(
            "Wrapped bullet line must stay in the same item: $html",
            html.contains("discussions in interorganizational relationships management);")
        )
        assertTrue("Next bullet must still start its own item: $html", html.contains(">\u2022 Intervention"))
    }

    @Test
    fun romanNumberedRunningFooterIsStrippedLikeArabicOne() {
        val pages = (0 until 6).map { idx ->
            val glyphs = mutableListOf<GlyphPosition>()
            if (idx == 0) glyphs += line("Interorganizational Systems Mapping Protocol", 72f, 90f, fontSize = 16f, bold = true)
            glyphs += line("Body text of page ${idx + 1} explains the offline reading pipeline in detail.", 72f, 200f)
            glyphs += line("It continues with a second line that keeps the paragraph realistic.", 72f, 214f)
            val pageLabel = when (idx) {
                0 -> "ii"
                1 -> "iii"
                else -> "${idx + 2}"
            }
            glyphs += line("RelaTe-DIA: Interorganizational Mapping Protocol $pageLabel", 72f, 805f, fontSize = 8f)
            glyphs
        }
        val html = convert(pages)
        assertFalse("Running footer must be stripped on roman and arabic pages: $html", html.contains("RelaTe-DIA: Interorganizational"))
    }

    @Test
    fun tableOfContentsPageNumbersStayOnTheirEntryInArticleProfile() {
        val cover = line("Interorganizational Systems Mapping Protocol", 72f, 80f, fontSize = 16f, bold = true) +
            line("This technical report documents a systematic mapping protocol.", 72f, 200f)
        val glyphs = mutableListOf<GlyphPosition>()
        glyphs += line("Table of Contents", 72f, 90f, fontSize = 13f, bold = true)
        val entries = listOf("1 Introduction" to "4", "2 Execution results" to "5", "2.1 Retrieved papers" to "5", "References" to "18", "Appendix 1. Protocol" to "19")
        entries.forEachIndexed { i, (title, pageNo) ->
            val y = 130f + i * 16f
            glyphs += line(title, 72f, y, fontSize = 11f)
            glyphs += line(pageNo, 515f, y, fontSize = 11f)
        }
        val html = convert(listOf(cover, glyphs))
        assertTrue("Entry and page number must stay together: $html", html.contains(">1 Introduction 4<"))
        assertFalse("Page number must not be glued to the next entry: $html", html.contains("4 2 Execution"))
        assertTrue(html.contains(">Appendix 1. Protocol 19<"))
    }
}
