package io.github.gap19.demic.core

import io.github.gap19.demic.core.SyntheticGlyphs.line
import io.github.gap19.demic.core.model.PdfOutlineItem
import io.github.gap19.demic.core.pipeline.AcademicReflowEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class ReflowEngineTest {

    @Test
    fun longDocumentUsesStreamingPassStripsRunningHeadersAndPrefersOutlineToc() {
        val pages = (0 until 50).map { idx ->
            val glyphs = mutableListOf<io.github.gap19.demic.core.model.GlyphPosition>()
            glyphs += line("Synthetic Journal of Offline Reading", 60f, 40f, fontSize = 8f)
            if (idx == 0) {
                glyphs += line("A Synthetic Study of Offline Reflow Reading", 60f, 100f, fontSize = 16f, bold = true)
            }
            glyphs += line("the reading pipeline processes page number content", 60f, 160f)
            glyphs += line("with deterministic offline analysis of the text", 60f, 174f)
            glyphs += line("and produces clean paragraphs for page $idx.", 60f, 188f)
            glyphs += line("${idx + 1}", 290f, 800f, fontSize = 8f)
            FakeProbe.page(idx, glyphs)
        }
        val outlines = listOf(
            PdfOutlineItem("Introduction", 0, 1),
            PdfOutlineItem("Method", 10, 1),
            PdfOutlineItem("Results", 30, 1)
        )
        val probe = FakeProbe(pages, outlines)
        val dir = Files.createTempDirectory("demic_core_long").toFile()
        try {
            val result = AcademicReflowEngine().processToCacheDir(probe, "long", "long.pdf", dir)
            assertTrue("Pages beyond the metadata window must use the glyph-only pass", probe.textProbeCalls >= 42)
            assertEquals(listOf("Introduction", "Method", "Results"), result.manifest.toc.map { it.title })
            val html = dir.listFiles()!!.filter { it.name.startsWith("chapter_") }.joinToString("") { it.readText() }
            assertFalse("Running header must be stripped from body text", html.contains("Synthetic Journal of Offline Reading"))
            assertTrue(html.contains("deterministic offline analysis"))
            assertEquals("A Synthetic Study of Offline Reflow Reading", result.manifest.title)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun paragraphSplitAcrossPagesIsStitchedEvenWithFigureBetween() {
        val page0 = FakeProbe.page(
            0,
            line("A Study of Stitched Paragraph Reading", 60f, 100f, fontSize = 16f, bold = true) +
                line("this paragraph begins on the first page and the", 60f, 700f) +
                line("method that we evaluate in this study is", 60f, 714f)
        )
        val page1 = FakeProbe.page(
            1,
            line("Figure 1: Overview of the synthetic pipeline.", 100f, 265f, fontSize = 9f) +
                line("described below in detail for every reader.", 60f, 300f),
            graphics = listOf(FakeProbe.vectorFigure(100f, 80f, 450f, 250f))
        )
        val dir = Files.createTempDirectory("demic_core_stitch").toFile()
        try {
            val result = AcademicReflowEngine().processToCacheDir(FakeProbe(listOf(page0, page1)), "stitch", "s.pdf", dir)
            assertEquals(1, result.manifest.figures.size)
            val html = File(dir, "chapter_0.html").readText()
            assertTrue(
                "Paragraph continuation must be merged across the figure: $html",
                html.contains("study is described below in detail")
            )
            assertTrue("Figure must carry a reserved aspect ratio", html.contains("aspect-ratio:"))
            assertFalse("Assets must not be lazily loaded", html.contains("loading=\"lazy\""))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun twoColumnPageKeepsColumnsSeparateAcrossAlignedHeadingAndStripsPublisherBoxes() {
        val glyphs = mutableListOf<io.github.gap19.demic.core.model.GlyphPosition>()
        glyphs += line("Permissioned Systems for Compact Academic Reading", 70f, 100f, fontSize = 16f, bold = true)
        // Left column: x = 54..294 (width 240pt); Right column: x = 314..544 (20pt gutter)
        glyphs += line("ABSTRACT", 54f, 260f, fontSize = 11f, bold = true)
        glyphs += line("This architecture avoids systemic dependency on a native", 54f, 280f, fontSize = 9.5f)
        glyphs += line("cryptocurrency and contrasts with existing block-", 54f, 294f, fontSize = 9.5f)
        glyphs += line("chain platforms that require domain-specific code.", 54f, 308f, fontSize = 9.5f)
        glyphs += line("Throughput scales cleanly across distributed peers", 54f, 322f, fontSize = 9.5f)
        glyphs += line("under realistic Byzantine fault workloads in tests", 54f, 336f, fontSize = 9.5f)
        glyphs += line("with sub-second end-to-end validation latency.", 54f, 350f, fontSize = 9.5f)
        // Bottom-left copyright block (7pt) aligned vertically with normal right-column prose
        glyphs += line("Permission to make digital or hard copies of all or part", 54f, 680f, fontSize = 7f)
        glyphs += line("of this work for personal or classroom use is granted.", 54f, 690f, fontSize = 7f)
        glyphs += line("ACM ISBN 978-1-4503-5584-1/18/04.", 54f, 700f, fontSize = 7f)

        // Top-right ACM self-citation box (8pt), followed by "1 INTRODUCTION" on the exact same baseline (294f)
        glyphs += line("ACM Reference Format:", 314f, 260f, fontSize = 8f, bold = true)
        glyphs += line("Synthetic Authors. 2026. Permissioned Systems. https://doi.org/10.1145/000", 314f, 272f, fontSize = 7.8f)
        glyphs += line("1 INTRODUCTION", 314f, 294f, fontSize = 11.5f, bold = true)
        glyphs += line("A distributed ledger records validated transactions", 314f, 308f, fontSize = 9.5f)
        glyphs += line("across mutually untrusting nodes in the network", 314f, 322f, fontSize = 9.5f)
        glyphs += line("using modular endorsement policies and channels", 314f, 336f, fontSize = 9.5f)
        glyphs += line("without relying on proof-of-work mining.", 314f, 350f, fontSize = 9.5f)
        glyphs += line("Consensus protocols order blocks deterministically", 314f, 680f, fontSize = 9.5f)
        glyphs += line("while preserving end-to-end safety guarantees.", 314f, 694f, fontSize = 9.5f)

        val dir = Files.createTempDirectory("demic_core_twocol").toFile()
        try {
            val result = AcademicReflowEngine().processToCacheDir(FakeProbe(listOf(FakeProbe.page(0, glyphs))), "twocol", "t.pdf", dir)
            val html = File(dir, "chapter_0.html").readText()
            assertTrue("Hyphenated word in left column must stay joined: $html", html.contains("existing blockchain platforms"))
            assertTrue("Right-column heading must be preserved as a heading: $html", html.contains(">1 INTRODUCTION</h2>"))
            assertFalse("ACM Reference Format box must be stripped: $html", html.contains("ACM Reference Format"))
            assertFalse("Bottom-left copyright block must be stripped: $html", html.contains("Permission to make digital"))
            assertTrue("Right-column prose beside copyright block must remain intact: $html", html.contains("preserving end-to-end safety guarantees"))
            assertEquals(2, result.manifest.detectedColumnsMode)
        } finally {
            dir.deleteRecursively()
        }
    }
}
