package io.github.gap19.demic.core

import io.github.gap19.demic.core.SyntheticGlyphs.line
import io.github.gap19.demic.core.model.GlyphPosition
import io.github.gap19.demic.core.model.GraphicKind
import io.github.gap19.demic.core.model.GraphicRegion
import io.github.gap19.demic.core.model.ReflowProfile
import io.github.gap19.demic.core.pipeline.AcademicReflowEngine
import io.github.gap19.demic.core.pipeline.DiacriticAndGlyphNormalizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class DissertationAndDiacriticsTest {

    @Test
    fun texOt1OverstruckPortugueseDiacriticsAndAglFallbacksAreRecomposedCleanly() {
        // Build a synthetic Portuguese line with detached TeX OT1 cedilla, tilde, acute over dotless-i,
        // circumflex, grave, and non-breaking spaces that previously fractured words and lines.
        val glyphs = mutableListOf<GlyphPosition>()
        glyphs += line("Estudo de Preservação Digital", 60f, 100f, fontSize = 16f, bold = true)

        // Base letters without diacritics: "A solucao cientıfica preve analise a distancia."
        val baseLine = line("A solucao cient\u0131fica preve analise a distancia.", 60f, 180f, fontSize = 12f)
        glyphs += baseLine

        fun findChar(target: Char, occurrence: Int = 0): GlyphPosition {
            var seen = 0
            for (g in baseLine) {
                if (g.unicode.length == 1 && g.unicode[0] == target) {
                    if (seen == occurrence) return g
                    seen++
                }
            }
            error("Glyph '$target' #$occurrence not found")
        }

        val cInSolucao = findChar('c', 0)
        val aInSolucao = findChar('a', 0)
        val dotlessI = findChar('\u0131', 0)
        val secondEInPreve = findChar('e', 2) // c-i-e(0)-n-t-ı-f-i-c-a p-r-e(1)-v-e(2)
        val secondAInAnalise = findChar('a', 2) // A(upper), soluc-a(0)-o, cientific-a(1), an-a(2)-lise? wait: 'a' in "analise" is index 2 ('a'0 in solucao, 'a'1 in cientifica, 'a'2 first 'a' of analise, 'a'3 second 'a' of analise)
        val standalonePrepA = findChar('a', 4)
        val aInDistancia = findChar('a', 5)

        // Add detached cedilla slightly below baseline of 'c' (used to create a separate VisualRow & fake paragraph break!)
        glyphs += cInSolucao.copy(unicode = "\u00B8", baselineY = cInSolucao.baselineY + 6.2f, y = cInSolucao.y + 6.2f, fontSizePt = 9f)
        // Add raised tilde above 'a' in "solucao"
        glyphs += aInSolucao.copy(unicode = "\u02DC", baselineY = aInSolucao.baselineY - 6.0f, y = aInSolucao.y - 6.0f, fontSizePt = 9f)
        // Add acute above dotless 'ı' in "cientıfica"
        glyphs += dotlessI.copy(unicode = "\u00B4", baselineY = dotlessI.baselineY - 5.5f, y = dotlessI.y - 5.5f, fontSizePt = 9f)
        // Add circumflex above final 'e' in "preve"
        glyphs += secondEInPreve.copy(unicode = "\u02C6", baselineY = secondEInPreve.baselineY - 5.5f, y = secondEInPreve.y - 5.5f, fontSizePt = 9f)
        // Add acute above second 'a' of "analise" ("análise" -> 'a' index 3)
        val secondLetterAOfAnalise = findChar('a', 3)
        glyphs += secondLetterAOfAnalise.copy(unicode = "\u00B4", baselineY = secondLetterAOfAnalise.baselineY - 5.5f, y = secondLetterAOfAnalise.y - 5.5f, fontSizePt = 9f)
        // Add grave above standalone preposition 'a' -> 'à'
        glyphs += standalonePrepA.copy(unicode = "`", baselineY = standalonePrepA.baselineY - 5.0f, y = standalonePrepA.y - 5.0f, fontSizePt = 9f)
        // Add circumflex above first 'a' of "distancia" -> "distância"
        glyphs += aInDistancia.copy(unicode = "^", baselineY = aInDistancia.baselineY - 5.0f, y = aInDistancia.y - 5.0f, fontSizePt = 9f)

        // Verify AGL & WinAnsi fallback decoder directly as well
        assertEquals("ç", DiacriticAndGlyphNormalizer.decodeGlyphText(null, "ccedilla", -1, false))
        assertEquals("ã", DiacriticAndGlyphNormalizer.decodeGlyphText("\uFFFD", "ABCDEF+atilde.sc", -1, false))
        assertEquals("é", DiacriticAndGlyphNormalizer.decodeGlyphText("", "uni00E9", -1, false))
        assertEquals("õ", DiacriticAndGlyphNormalizer.decodeGlyphText(null, ".notdef", 0xF5, false))
        assertEquals("Dissertação de Mestrado", DiacriticAndGlyphNormalizer.repairMetadataMojibake("DissertaÃ§Ã£o de Mestrado"))

        val dir = Files.createTempDirectory("demic_diacritics").toFile()
        try {
            AcademicReflowEngine().processToCacheDir(FakeProbe(listOf(FakeProbe.page(0, glyphs))), "diac", "d.pdf", dir)
            val html = File(dir, "chapter_0.html").readText()
            assertTrue("Expected recomposed Portuguese sentence in HTML, got: $html",
                html.contains("A solução científica prevê análise à distância.")
            )
            assertFalse("Detached cedilla must not survive as a standalone paragraph: $html", html.contains(">\u00B8<"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun dissertationWith15SpacingSumarioBlockquoteFootnotesAndPostRefAppendixReflowsCleanly() {
        // Page 0: ABNT Cover / Folha de Rosto (University header at top, author, title, thesis nature, advisor)
        val p0 = mutableListOf<GlyphPosition>().apply {
            addAll(line("UNIVERSIDADE FEDERAL DO RIO DE JANEIRO", 85f, 80f, fontSize = 13f, bold = true))
            addAll(line("Maria Eduarda Gonçalves", 85f, 190f, fontSize = 12f))
            addAll(line("Arquiteturas Descentralizadas para Preservação", 85f, 280f, fontSize = 16f, bold = true))
            addAll(line("Digital de Acervos Acadêmicos", 85f, 304f, fontSize = 16f, bold = true))
            addAll(line("Dissertação apresentada ao Programa de Pós-Graduação em Informática", 220f, 430f, fontSize = 10f))
            addAll(line("Orientador: Prof. Dr. Carlos Alberto Silva", 220f, 470f, fontSize = 10f))
        }

        // Page 1: SUMÁRIO with dotted leaders including "REFERÊNCIAS .......... 45"
        val p1 = mutableListOf<GlyphPosition>().apply {
            addAll(line("SUMÁRIO", 240f, 90f, fontSize = 13f, bold = true))
            addAll(line("1 INTRODUÇÃO ........................................ 12", 85f, 140f, fontSize = 12f))
            addAll(line("2 FUNDAMENTAÇÃO TEÓRICA ............................. 24", 85f, 162f, fontSize = 12f))
            addAll(line("REFERÊNCIAS ......................................... 45", 85f, 184f, fontSize = 12f, bold = true))
            addAll(line("APÊNDICE A .......................................... 52", 85f, 206f, fontSize = 12f))
        }

        // Page 2: Chapter 1 with 1.5 line spacing (12pt font, 21.5pt baseline gap = 1.79x bodyFont!),
        // an ABNT 4cm indented blockquote, and a cross-page paragraph above a page-bottom footnote!
        val p2 = mutableListOf<GlyphPosition>().apply {
            addAll(line("1 INTRODUÇÃO", 85f, 95f, fontSize = 13.5f, bold = true))
            // Paragraph 1 (first line indented to 120f, subsequent lines at 85f with 21.5pt 1.5-spacing)
            addAll(line("A preservação digital de longo prazo demanda mecanismos capazes", 120f, 140f, fontSize = 12f))
            addAll(line("de assegurar a integridade e a autenticidade documental em redes", 85f, 161.5f, fontSize = 12f))
            addAll(line("institucionais distribuídas sem dependência de autoridade central.", 85f, 183.0f, fontSize = 12f))
            // Paragraph 2 (indented to 120f)
            addAll(line("Nesse contexto, conforme argumentado na literatura recente sobre", 120f, 205.5f, fontSize = 12f))
            addAll(line("governança arquivística colaborativa:", 85f, 227.0f, fontSize = 12f))
            // ABNT direct quote > 3 lines (indented to 198f = +113pt ~= 4cm, 10pt single-spaced)
            addAll(line("A confiabilidade de um repositório acadêmico descentralizado repousa", 198f, 256f, fontSize = 10f))
            addAll(line("tanto na verificação criptográfica contínua quanto na pluralidade", 198f, 270f, fontSize = 10f))
            addAll(line("institucional das entidades custodiantes do acervo (SILVA, 2023).", 198f, 284f, fontSize = 10f))
            // Incomplete cross-page paragraph at bottom of page 2, above a footnote rule at y = 710
            addAll(line("Por conseguinte, a presente dissertação investiga como protocolos", 120f, 650f, fontSize = 12f))
            addAll(line("de consenso federado podem operar de maneira", 85f, 671.5f, fontSize = 12f))
            // Page-bottom footnote (9pt below rule at y = 710)
            addAll(line("1 Adota-se aqui a definição de custódia distribuída da norma OAIS.", 85f, 732f, fontSize = 9f))
        }
        val p2Graphics = listOf(GraphicRegion(85f, 710f, 230f, 711f, GraphicKind.HORIZONTAL_RULE))

        // Page 3: Continuation of page 2's paragraph, then REFERÊNCIAS and APÊNDICE A
        val p3 = mutableListOf<GlyphPosition>().apply {
            addAll(line("eficiente em instituições públicas de ensino superior.", 85f, 95f, fontSize = 12f))
            addAll(line("REFERÊNCIAS", 85f, 150f, fontSize = 13f, bold = true))
            addAll(line("SILVA, Carlos Alberto. Governança arquivística colaborativa. Rio de", 85f, 185f, fontSize = 11f))
            addAll(line("Janeiro: Editora Acadêmica, 2023.", 85f, 200f, fontSize = 11f))
            addAll(line("APÊNDICE A – ROTEIRO DE VALIDAÇÃO", 85f, 260f, fontSize = 13f, bold = true))
            addAll(line("Este apêndice descreve os parâmetros empregados nos ensaios", 120f, 295f, fontSize = 12f))
            addAll(line("experimentais conduzidos em laboratório.", 85f, 316.5f, fontSize = 12f))
        }

        val pages = listOf(
            FakeProbe.page(0, p0),
            FakeProbe.page(1, p1),
            FakeProbe.page(2, p2, graphics = p2Graphics),
            FakeProbe.page(3, p3)
        )
        val dir = Files.createTempDirectory("demic_dissertation").toFile()
        try {
            val result = AcademicReflowEngine().processToCacheDir(
                probe = FakeProbe(pages),
                documentId = "diss_test",
                fallbackFileName = "dissertacao.pdf",
                outputDir = dir,
                profile = ReflowProfile.AUTO
            )
            assertEquals("dissertation", result.manifest.documentProfile)
            assertEquals("pt-BR", result.manifest.language)
            assertTrue(
                "Dissertation title must not pick University masthead, got: ${result.manifest.title}",
                result.manifest.title.contains("Arquiteturas Descentralizadas")
            )

            val html = dir.listFiles()!!.filter { it.name.startsWith("chapter_") }
                .sortedBy { it.name }
                .joinToString("\n") { it.readText() }

            // 1. 1.5-spaced lines must stay merged in one single paragraph, NOT broken per line
            assertTrue(
                "1.5-spaced paragraph lines must merge into unified prose: $html",
                html.contains("demanda mecanismos capazes de assegurar a integridade e a autenticidade documental em redes institucionais distribuídas")
            )
            // 2. Sumário 'REFERÊNCIAS .... 45' must NOT have poisoned Chapter 1 into reference-items
            assertTrue("Chapter 1 heading must be detected after Sumário: $html", html.contains(">1 INTRODUÇÃO</h2>"))
            // 3. ABNT indented citation must become an academic blockquote with linked citation
            assertTrue("ABNT indented direct quote must render as <blockquote class=\"academic-quote\">: $html", html.contains("<blockquote"))
            assertEquals(1, result.diagnostics.linkedCitationCount)
            // 4. Footnote separated as <aside class="page-footnote"> AND cross-page paragraph stitched right across it!
            assertTrue("Footnote must render as <aside class=\"page-footnote\">: $html", html.contains("class=\"page-footnote\""))
            assertTrue(
                "Cross-page paragraph must stitch smoothly across page-bottom footnote: $html",
                html.contains("operar de maneira eficiente em instituições públicas")
            )
            // 5. Appendix after References must exit inReferences mode back to normal body-para
            assertTrue(
                "Post-reference Appendix prose must return to body-para instead of reference-item: $html",
                html.contains("parâmetros empregados nos ensaios experimentais conduzidos em laboratório.</p>")
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun cleanAsciiPageUsesZeroAllocationIdentityFastPath() {
        val plainPage = FakeProbe.page(
            0,
            line("Plain ASCII paragraph without combining marks or exotic spaces.", 60f, 140f, fontSize = 11f)
        )
        val normalized = DiacriticAndGlyphNormalizer.normalizePage(plainPage)
        assertTrue(
            "Expected normalizePage to return the exact same ProbedPage instance on clean ASCII input",
            normalized === plainPage
        )
    }

    @Test
    fun dotlessTocContinuationAndCrossPageAbbrevAndBlockQuoteWorkCleanly() {
        // Page 0: Dotless ToC continuation page (right-aligned page numbers with wide gap, no dots)
        fun tocEntry(leftText: String, pageNum: String, baselineY: Float, bold: Boolean = false): List<GlyphPosition> =
            line(leftText, 85f, baselineY, fontSize = 12f, bold = bold) +
                line(pageNum, 495f, baselineY, fontSize = 12f, bold = bold)

        val p0 = mutableListOf<GlyphPosition>().apply {
            addAll(tocEntry("1 INTRODUÇÃO", "12", 120f))
            addAll(tocEntry("2 REVISÃO DE LITERATURA", "24", 142f))
            addAll(tocEntry("3 METODOLOGIA EXPERIMENTAL", "41", 164f))
            addAll(tocEntry("4 RESULTADOS E DISCUSSÃO", "63", 186f))
            addAll(tocEntry("REFERÊNCIAS", "88", 208f, bold = true))
            addAll(tocEntry("APÊNDICE A", "95", 230f))
        }

        // Page 1: Paragraph ending with "et al." (must NOT terminate sentence) + start of indented blockquote
        val p1 = mutableListOf<GlyphPosition>().apply {
            addAll(line("1 INTRODUÇÃO", 85f, 95f, fontSize = 13.5f, bold = true))
            addAll(line("A arquitetura federada foi proposta anteriormente por Silva et al.", 120f, 140f, fontSize = 12f))
            addAll(line("A confiabilidade de um repositório acadêmico descentralizado repousa", 198f, 650f, fontSize = 10f))
            addAll(line("na verificação criptográfica contínua entre as entidades custodiantes", 198f, 664f, fontSize = 10f))
        }

        // Page 2: Body continuation starting lowercase for page 1's "et al."? Wait: put blockquote continuation
        // cleanly and test "et al." stitching on separate adjacent pages p2 -> p3!
        val p2 = mutableListOf<GlyphPosition>().apply {
            addAll(line("e auditorias independentes de integridade documental.", 198f, 95f, fontSize = 10f))
            addAll(line("dos registros preservados em rede institucional.", 198f, 109f, fontSize = 10f))
            addAll(line("Conforme demonstrado em trabalhos prévios de Souza et al.", 120f, 680f, fontSize = 12f))
        }

        val p3 = mutableListOf<GlyphPosition>().apply {
            addAll(line("em cenários de alta latência entre campi universitários.", 85f, 95f, fontSize = 12f))
        }

        val pages = listOf(
            FakeProbe.page(0, p0),
            FakeProbe.page(1, p1),
            FakeProbe.page(2, p2),
            FakeProbe.page(3, p3)
        )
        val dir = Files.createTempDirectory("demic_dotless_toc").toFile()
        try {
            val result = AcademicReflowEngine().processToCacheDir(
                probe = FakeProbe(pages),
                documentId = "dotless_toc",
                fallbackFileName = "dissertacao.pdf",
                outputDir = dir,
                profile = ReflowProfile.DISSERTATION
            )
            val html = dir.listFiles()!!.filter { it.name.startsWith("chapter_") }
                .sortedBy { it.name }
                .joinToString("\n") { it.readText() }

            // 1. Dotless ToC page must NOT trigger inReferences or merge entries together
            assertFalse("Dotless ToC entries must not turn into reference-item: $html", html.contains("class=\"reference-item\""))
            assertTrue("Chapter heading after dotless ToC must still be recognized: $html", html.contains(">1 INTRODUÇÃO</h2>"))

            // 2. Cross-page BlockQuote must stitch into a single blockquote
            assertTrue(
                "Cross-page blockquote must stitch cleanly: $html",
                html.contains("entidades custodiantes e auditorias independentes")
            )

            // 3. Paragraph ending with "et al." must stitch to lowercase continuation on next page
            assertTrue(
                "Cross-page paragraph ending with 'et al.' must stitch cleanly: $html",
                html.contains("Souza et al. em cenários de alta latência")
            )
        } finally {
            dir.deleteRecursively()
        }
    }
}
