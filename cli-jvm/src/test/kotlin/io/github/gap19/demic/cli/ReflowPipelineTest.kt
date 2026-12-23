package io.github.gap19.demic.cli

import io.github.gap19.demic.core.epub.DemicPackageWriter
import io.github.gap19.demic.core.epub.EpubImporter
import io.github.gap19.demic.core.model.GlyphPosition
import io.github.gap19.demic.core.model.GlyphSpacing
import io.github.gap19.demic.core.pipeline.AcademicReflowEngine
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.PDPageContentStream
import org.apache.pdfbox.pdmodel.common.PDRectangle
import org.apache.pdfbox.pdmodel.font.PDType1Font
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class ReflowPipelineTest {

    @Test
    fun twoColumnSampleExtractsTitleColumnsFiguresTablesAndCitations() {
        val tmpDir = Files.createTempDirectory("demic_test_2col").toFile()
        try {
            val pdfFile = File(tmpDir, "sample.pdf")
            SamplePaperGenerator.generate(pdfFile)

            val cacheDir = File(tmpDir, "cache")
            val engine = AcademicReflowEngine()
            JvmPdfDocumentProbe(pdfFile).use { probe ->
                val result = engine.processToCacheDir(
                    probe = probe,
                    documentId = "test_sample",
                    fallbackFileName = pdfFile.name,
                    outputDir = cacheDir
                )
                val d = result.diagnostics
                assertTrue("Expected real visual title, got: ${d.title}", d.title.contains("Adaptive Reflow Strategies"))
                assertEquals("Expected 2-column detection", 2, d.detectedColumnsMode)
                assertTrue("Expected stripped running headers/footers", d.strippedBoilerplateLines >= 2)
                assertTrue("Expected at least 3 section headings", d.headingCount >= 3)
                assertTrue("Expected at least 1 cropped figure", d.figureCount >= 1)
                assertTrue("Expected at least 1 table", d.tableCount >= 1)
                assertTrue("Expected at least 3 parsed references", d.referenceCount >= 3)
                assertTrue("Expected linked inline citations", d.linkedCitationCount >= 3)

                // Verify dehyphenation fixed split word "monitors" and preserved Portuguese enclitic "observa-se"
                val allHtml = File(cacheDir, "chapter_0.html").readText(Charsets.UTF_8)
                assertTrue("Dehyphenation should join moni-tors", allHtml.contains("monitors"))
                assertTrue("Portuguese enclitic observa-se must preserve hyphen", allHtml.contains("observa-se"))
                assertTrue("Clickable citation links must be emitted", allHtml.contains("class=\"cite-link\""))

                // Verify .demic.epub round-trip export and re-import
                val epubFile = File(tmpDir, "sample.demic.epub")
                DemicPackageWriter().exportDemicEpub(cacheDir, result.manifest, epubFile)
                assertTrue(epubFile.isFile && epubFile.length() > 1000L)

                val reimportDir = File(tmpDir, "reimport")
                val imported = EpubImporter().importToCacheDir(
                    epubStream = epubFile.inputStream(),
                    documentId = "reimported_1",
                    fallbackTitle = "Fallback",
                    outputDir = reimportDir
                )
                assertEquals(result.manifest.title, imported.title)
                assertEquals(result.manifest.references.size, imported.references.size)
            }
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun sbcPortuguesePaperIgnoresPoisonedTemplateMetadataAndLinksSbcCitations() {
        val tmpDir = Files.createTempDirectory("demic_test_sbc").toFile()
        try {
            val pdfFile = File(tmpDir, "artigo_sbc.pdf")
            PDDocument().use { doc ->
                // Simulate the classic poisoned SBC Word template metadata
                doc.documentInformation.title = "Instruções aos Autores de Contribuições para o SIBGRAPI"
                doc.documentInformation.author = "Sociedade Brasileira de Computação"

                val page = PDPage(PDRectangle.A4)
                doc.addPage(page)
                PDPageContentStream(doc, page).use { cs ->
                    fun line(font: PDType1Font, size: Float, x: Float, y: Float, text: String) {
                        cs.beginText()
                        cs.setFont(font, size)
                        cs.newLineAtOffset(x, y)
                        cs.showText(text)
                        cs.endText()
                    }
                    line(PDType1Font.TIMES_BOLD, 15f, 70f, 770f, "Colaboracao em Sistemas Interorganizacionais")
                    line(PDType1Font.TIMES_ROMAN, 11f, 160f, 745f, "Maria Silva, Joao Santos")
                    line(PDType1Font.TIMES_ITALIC, 9.5f, 120f, 730f, "Universidade Federal do Estado do Rio de Janeiro")
                    line(PDType1Font.TIMES_BOLD, 11f, 70f, 700f, "Resumo")
                    line(PDType1Font.TIMES_ROMAN, 10f, 70f, 682f, "Este artigo analisa mecanismos de governanca para redes de colaboracao")
                    line(PDType1Font.TIMES_ROMAN, 10f, 70f, 668f, "entre instituicoes publicas com base em estudos empiricos anteriores.")
                    line(PDType1Font.TIMES_BOLD, 11f, 70f, 636f, "1. Introducao")
                    line(PDType1Font.TIMES_ROMAN, 10f, 70f, 618f, "De acordo com a literatura de sistemas de informacao [Diirr e Cappelli 2019],")
                    line(PDType1Font.TIMES_ROMAN, 10f, 70f, 604f, "observa-")
                    line(PDType1Font.TIMES_ROMAN, 10f, 70f, 590f, "se uma necessidade crescente de alinhamento entre parceiros [Yin 2015].")
                    line(PDType1Font.TIMES_BOLD, 11f, 70f, 550f, "Referencias")
                    line(PDType1Font.TIMES_ROMAN, 9.5f, 70f, 532f, "Diirr, B. e Cappelli, C. (2019). Revisao Sistematica sobre Gestao e Colaboracao.")
                    line(PDType1Font.TIMES_ROMAN, 9.5f, 70f, 514f, "Yin, R. K. (2015). Estudo de Caso: Planejamento e Metodos. Bookman.")
                }
                doc.save(pdfFile)
            }

            val cacheDir = File(tmpDir, "cache")
            JvmPdfDocumentProbe(pdfFile).use { probe ->
                val result = AcademicReflowEngine().processToCacheDir(
                    probe = probe,
                    documentId = "sbc_test",
                    fallbackFileName = pdfFile.name,
                    outputDir = cacheDir
                )
                assertFalse(
                    "Must never keep poisoned SIBGRAPI template title",
                    result.manifest.title.contains("SIBGRAPI", ignoreCase = true)
                )
                assertTrue(
                    "Must extract real visual title",
                    result.manifest.title.contains("Colaboracao em Sistemas Interorganizacionais")
                )
                assertEquals("pt-BR", result.manifest.language)
                assertEquals(1, result.manifest.detectedColumnsMode)
                assertTrue("Must parse SBC alphabetical references", result.diagnostics.referenceCount >= 2)
                assertTrue(
                    "Must link SBC square-bracket author-year citations (got=${result.diagnostics.linkedCitationCount}, refs=${result.manifest.references.values.map { it.authorYearKeys }}, html=${File(cacheDir, "chapter_0.html").readText()})",
                    result.diagnostics.linkedCitationCount >= 2
                )

                val html = File(cacheDir, "chapter_0.html").readText(Charsets.UTF_8)
                assertTrue("Enclitic observa-se across line break must keep hyphen", html.contains("observa-se"))
                assertFalse("First-page preamble must not duplicate author/affiliation block before Resumo", html.contains("Universidade Federal do Estado do Rio de Janeiro"))
            }
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun oversizedTexSpaceWidthStillDetectsWordBoundaries() {
        val prev = GlyphPosition(
            unicode = "r",
            x = 100f,
            y = 50f,
            width = 5.0f,
            height = 10f,
            baselineY = 60f,
            fontSizePt = 10f,
            fontName = "SubsetTexFont",
            isBold = true,
            isItalic = false,
            isMathFont = false,
            spaceWidth = 9.8f
        )
        val nextWord = prev.copy(unicode = "F", x = 107.6f)
        val sameWord = prev.copy(unicode = "a", x = 105.5f)
        assertTrue("Expected word space for 2.6pt gap in 10pt font even with bogus 9.8pt spaceWidth", GlyphSpacing.shouldInsertSpace(prev, nextWord))
        assertFalse("Expected no word space for tight kerning 0.5pt gap", GlyphSpacing.shouldInsertSpace(prev, sameWord))
    }

    @Test
    fun twoColumnSampleDoesNotDuplicateTitleOrAuthorsBeforeAbstract() {
        val tmpDir = Files.createTempDirectory("demic_test_preamble").toFile()
        try {
            val pdfFile = File(tmpDir, "sample.pdf")
            SamplePaperGenerator.generate(pdfFile)
            val cacheDir = File(tmpDir, "cache")
            JvmPdfDocumentProbe(pdfFile).use { probe ->
                AcademicReflowEngine().processToCacheDir(
                    probe = probe,
                    documentId = "preamble_test",
                    fallbackFileName = pdfFile.name,
                    outputDir = cacheDir
                )
                val html = File(cacheDir, "chapter_0.html").readText(Charsets.UTF_8)
                val afterHeader = html.substringAfter("</header>")
                assertFalse(
                    "Title should appear only inside <header>, not duplicated before Abstract",
                    afterHeader.contains("Adaptive Reflow Strategies for Academic Reading")
                )
                assertFalse(
                    "Affiliation line should not be duplicated as body paragraph before Abstract",
                    afterHeader.contains("Independent Offline Document Research Group")
                )
            }
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun realPdfBoxPortugueseDissertationWith15LineSpacingAndAccentsReflowsWithoutBrokenParagraphs() {
        val tmpDir = Files.createTempDirectory("demic_test_pdfbox_diss").toFile()
        try {
            val pdfFile = File(tmpDir, "dissertacao_pt.pdf")
            PDDocument().use { doc ->
                val p0 = PDPage(PDRectangle.A4)
                doc.addPage(p0)
                PDPageContentStream(doc, p0).use { cs ->
                    fun write(font: PDType1Font, size: Float, x: Float, y: Float, text: String) {
                        cs.beginText()
                        cs.setFont(font, size)
                        cs.newLineAtOffset(x, y)
                        cs.showText(text)
                        cs.endText()
                    }
                    write(PDType1Font.TIMES_BOLD, 13f, 85f, 770f, "PONTIFICIA UNIVERSIDADE CATOLICA DO RIO DE JANEIRO")
                    write(PDType1Font.TIMES_ROMAN, 12f, 85f, 690f, "Joao Pedro Conceicao")
                    write(PDType1Font.TIMES_BOLD, 16f, 85f, 610f, "Avaliacao de Protocolos de Consenso para")
                    write(PDType1Font.TIMES_BOLD, 16f, 85f, 586f, "Preservacao de Dissertacoes e Teses")
                    write(PDType1Font.TIMES_ROMAN, 10f, 220f, 470f, "Dissertacao apresentada ao Programa de Pos-Graduacao em Informatica")
                    write(PDType1Font.TIMES_ROMAN, 10f, 220f, 445f, "Orientador: Prof. Dr. Ricardo Magalhaes")
                }

                val p1 = PDPage(PDRectangle.A4)
                doc.addPage(p1)
                PDPageContentStream(doc, p1).use { cs ->
                    fun write(font: PDType1Font, size: Float, x: Float, y: Float, text: String) {
                        cs.beginText()
                        cs.setFont(font, size)
                        cs.newLineAtOffset(x, y)
                        cs.showText(text)
                        cs.endText()
                    }
                    write(PDType1Font.TIMES_BOLD, 14f, 85f, 750f, "1 INTRODUCAO")
                    // WinAnsi accented Portuguese strings at 12pt with 21.5pt (1.5x) leading
                    write(PDType1Font.TIMES_ROMAN, 12f, 120f, 710f, "A preserva\u00e7\u00e3o digital de disserta\u00e7\u00f5es, teses e textos acad\u00eamicos")
                    write(PDType1Font.TIMES_ROMAN, 12f, 85f, 688.5f, "exige solu\u00e7\u00f5es resilientes contra falhas de codifica\u00e7\u00e3o e quebras")
                    write(PDType1Font.TIMES_ROMAN, 12f, 85f, 667.0f, "indevidas de par\u00e1grafos em telas compactas de leitura.")
                    write(PDType1Font.TIMES_ROMAN, 12f, 120f, 645.5f, "Al\u00e9m disso, a integra\u00e7\u00e3o de dicion\u00e1rios tril\u00edngues amplia a")
                    write(PDType1Font.TIMES_ROMAN, 12f, 85f, 624.0f, "compreens\u00e3o de conceitos em portugu\u00eas, ingl\u00eas e espanhol.")
                }
                doc.save(pdfFile)
            }

            val cacheDir = File(tmpDir, "cache")
            JvmPdfDocumentProbe(pdfFile).use { probe ->
                val result = AcademicReflowEngine().processToCacheDir(
                    probe = probe,
                    documentId = "pdfbox_diss",
                    fallbackFileName = pdfFile.name,
                    outputDir = cacheDir
                )
                assertEquals("dissertation", result.manifest.documentProfile)
                assertEquals("pt-BR", result.manifest.language)
                val html = File(cacheDir, "chapter_0.html").readText(Charsets.UTF_8)
                assertTrue(
                    "Accents, cedillas, tildes, and 1.5-spaced lines must form intact paragraphs: $html",
                    html.contains("A preservação digital de dissertações, teses e textos acadêmicos exige soluções resilientes contra falhas de codificação e quebras indevidas de parágrafos")
                )
                assertTrue(
                    "Second indented paragraph must be kept distinct and intact: $html",
                    html.contains("Além disso, a integração de dicionários trilíngues amplia a compreensão de conceitos em português, inglês e espanhol.")
                )
            }
        } finally {
            tmpDir.deleteRecursively()
        }
    }
}
