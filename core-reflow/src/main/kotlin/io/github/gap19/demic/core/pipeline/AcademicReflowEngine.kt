package io.github.gap19.demic.core.pipeline

import io.github.gap19.demic.core.epub.DemicPackageWriter
import io.github.gap19.demic.core.model.ChapterMeta
import io.github.gap19.demic.core.model.DemicManifest
import io.github.gap19.demic.core.model.FigureAssetMeta
import io.github.gap19.demic.core.model.InlineSpan
import io.github.gap19.demic.core.model.ParagraphAnchor
import io.github.gap19.demic.core.model.PdfInternalLink
import io.github.gap19.demic.core.model.ReflowBlock
import io.github.gap19.demic.core.model.ReflowChapter
import io.github.gap19.demic.core.model.ReflowDiagnostics
import io.github.gap19.demic.core.model.TableAssetMeta
import io.github.gap19.demic.core.model.TocEntry
import java.io.File

data class ReflowConversionResult(
    val manifest: DemicManifest,
    val chapters: List<ReflowChapter>,
    val diagnostics: ReflowDiagnostics
)

class AcademicReflowEngine(
    private val boilerplateStripper: BoilerplateStripper = BoilerplateStripper(),
    private val metadataExtractor: TitleAndMetadataExtractor = TitleAndMetadataExtractor(),
    private val columnSegmenter: ColumnLayoutSegmenter = ColumnLayoutSegmenter(),
    private val figureAndTableDetector: FigureAndTableDetector = FigureAndTableDetector(),
    private val paragraphReconstructor: ParagraphAndMathReconstructor = ParagraphAndMathReconstructor(),
    private val citationLinker: CitationAndReferenceLinker = CitationAndReferenceLinker(),
    private val packageWriter: DemicPackageWriter = DemicPackageWriter()
) {

    fun processToCacheDir(
        probe: PdfDocumentProbe,
        documentId: String,
        fallbackFileName: String,
        outputDir: File,
        onProgress: ((currentPage: Int, totalPages: Int) -> Unit)? = null
    ): ReflowConversionResult {
        val startNs = System.nanoTime()
        outputDir.mkdirs()
        val assetsDir = File(outputDir, "assets").apply { mkdirs() }

        val totalPages = probe.pageCount
        val probedPages = ArrayList<io.github.gap19.demic.core.model.ProbedPage>(totalPages)
        for (p in 0 until totalPages) {
            probedPages.add(probe.probePage(p))
            onProgress?.invoke(p + 1, totalPages * 2)
        }

        // 1. Strip running headers, footers, page numbers and lateral margin stamps
        val stripped = boilerplateStripper.strip(probedPages)
        val cleanPages = stripped.pages

        // 2. Extract real visual title, authors and language
        val metadata = metadataExtractor.extract(
            pages = cleanPages,
            rawMetadataTitle = probe.rawMetadataTitle,
            rawMetadataAuthor = probe.rawMetadataAuthor,
            fallbackFileName = fallbackFileName
        )

        val bodyFontSize = estimateBodyFontSize(cleanPages)

        // 3. Segment columns, extract figures/tables/equations and build draft blocks page by page
        val rawBlocks = mutableListOf<ReflowBlock>()
        val figureAssets = mutableListOf<FigureAssetMeta>()
        val tableAssets = mutableListOf<TableAssetMeta>()
        val pageLinks = mutableMapOf<Int, List<PdfInternalLink>>()

        var twoColumnPages = 0
        var inReferences = false
        var blockSeq = 0
        var figSeq = 0
        var tblSeq = 0
        var eqSeq = 0
        var refSeq = 0

        for (rawPage in cleanPages) {
            val cutoffY = if (rawPage.pageIndex == 0) metadata.firstPagePreambleCutoffY else null
            val page = if (cutoffY != null) {
                rawPage.copy(glyphs = rawPage.glyphs.filter { it.y >= cutoffY })
            } else {
                rawPage
            }
            pageLinks[page.pageIndex] = page.links
            val layout = columnSegmenter.segmentPage(page)
            if (layout.isTwoColumnPage) twoColumnPages++

            val visuals = figureAndTableDetector.detectOnPage(page, layout)
            val (drafts, stillInRefs) = paragraphReconstructor.reconstructPage(
                layout = layout,
                visuals = visuals,
                bodyFontSize = bodyFontSize,
                language = metadata.language,
                inReferencesInitially = inReferences
            )
            inReferences = stillInRefs

            for (draft in drafts) {
                blockSeq++
                val anchorId = "b_${page.pageIndex + 1}_$blockSeq"

                when (draft) {
                    is DraftBlock.Heading -> {
                        rawBlocks.add(
                            ReflowBlock.Heading(
                                anchorId = anchorId,
                                sourcePage = draft.sourcePage,
                                level = draft.level,
                                text = draft.text
                            )
                        )
                    }

                    is DraftBlock.Paragraph -> {
                        if (draft.isReferenceItem) {
                            val plain = draft.spans.joinToString("") { spanText(it) }.trim()
                            if (plain.length >= 16) {
                                refSeq++
                                val refId = "ref_$refSeq"
                                val label = Regex("^(\\[\\d{1,3}\\]|\\d{1,3}\\.)").find(plain)?.groupValues?.get(1)
                                rawBlocks.add(
                                    ReflowBlock.ReferenceItem(
                                        anchorId = "ref_anchor_$refSeq",
                                        sourcePage = draft.sourcePage,
                                        refId = refId,
                                        label = label,
                                        text = plain
                                    )
                                )
                            }
                        } else {
                            rawBlocks.add(
                                ReflowBlock.Paragraph(
                                    anchorId = anchorId,
                                    sourcePage = draft.sourcePage,
                                    spans = draft.spans,
                                    isAbstract = draft.isAbstract
                                )
                            )
                        }
                    }

                    is DraftBlock.DisplayEquation -> {
                        eqSeq++
                        val fileName = "eq_p${draft.sourcePage + 1}_$eqSeq.png"
                        val pngBytes = probe.renderRegionPng(
                            pageIndex = draft.sourcePage,
                            normRect = draft.cropRect,
                            dpi = 320,
                            transparentInk = true
                        )
                        if (pngBytes.isNotEmpty()) {
                            File(assetsDir, fileName).writeBytes(pngBytes)
                            val aspect = if (draft.cropRect.height > 0.001f) {
                                (draft.cropRect.width * page.widthPt) / (draft.cropRect.height * page.heightPt)
                            } else 4f
                            rawBlocks.add(
                                ReflowBlock.DisplayEquation(
                                    anchorId = anchorId,
                                    sourcePage = draft.sourcePage,
                                    imageFile = "assets/$fileName",
                                    equationNumber = draft.equationNumber,
                                    aspectRatio = aspect
                                )
                            )
                        }
                    }

                    is DraftBlock.Visual -> {
                        val el = draft.element
                        if (el.isTable) {
                            tblSeq++
                            val assetId = "tbl_$tblSeq"
                            val fileName = "tbl_p${draft.sourcePage + 1}_$tblSeq.png"
                            val pngBytes = probe.renderRegionPng(
                                pageIndex = draft.sourcePage,
                                normRect = el.cropRect,
                                dpi = 260,
                                transparentInk = false
                            )
                            if (pngBytes.isNotEmpty()) {
                                File(assetsDir, fileName).writeBytes(pngBytes)
                                val tableBlock = ReflowBlock.Table(
                                    anchorId = anchorId,
                                    sourcePage = draft.sourcePage,
                                    assetId = assetId,
                                    label = el.label,
                                    caption = el.caption,
                                    headers = el.structuredHeaders,
                                    rows = el.structuredRows,
                                    fallbackImageFile = "assets/$fileName"
                                )
                                rawBlocks.add(tableBlock)
                                tableAssets.add(
                                    TableAssetMeta(
                                        id = assetId,
                                        label = el.label,
                                        caption = el.caption,
                                        imageFile = "assets/$fileName",
                                        hasStructuredHtml = el.structuredHeaders.isNotEmpty() && el.structuredRows.isNotEmpty(),
                                        chapterIndex = 0,
                                        anchorId = anchorId,
                                        sourcePage = draft.sourcePage
                                    )
                                )
                            }
                        } else {
                            figSeq++
                            val assetId = "fig_$figSeq"
                            val fileName = "fig_p${draft.sourcePage + 1}_$figSeq.png"
                            val pngBytes = probe.renderRegionPng(
                                pageIndex = draft.sourcePage,
                                normRect = el.cropRect,
                                dpi = 260,
                                transparentInk = false
                            )
                            if (pngBytes.isNotEmpty()) {
                                File(assetsDir, fileName).writeBytes(pngBytes)
                                val aspect = if (el.cropRect.height > 0.001f) {
                                    (el.cropRect.width * page.widthPt) / (el.cropRect.height * page.heightPt)
                                } else 1.5f
                                val figureBlock = ReflowBlock.Figure(
                                    anchorId = anchorId,
                                    sourcePage = draft.sourcePage,
                                    assetId = assetId,
                                    label = el.label,
                                    caption = el.caption,
                                    imageFile = "assets/$fileName",
                                    aspectRatio = aspect
                                )
                                rawBlocks.add(figureBlock)
                                figureAssets.add(
                                    FigureAssetMeta(
                                        id = assetId,
                                        label = el.label,
                                        caption = el.caption,
                                        imageFile = "assets/$fileName",
                                        chapterIndex = 0,
                                        anchorId = anchorId,
                                        sourcePage = draft.sourcePage,
                                        aspectRatio = aspect
                                    )
                                )
                            }
                        }
                    }
                }
            }
            onProgress?.invoke(totalPages + page.pageIndex + 1, totalPages * 2)
        }

        // 4. Merge consecutive cross-page split paragraphs cleanly
        val stitchedBlocks = stitchCrossPageParagraphs(rawBlocks)

        // 5. Link citations and figure/table references
        val linked = citationLinker.linkAll(stitchedBlocks, pageLinks, figureAssets, tableAssets)

        // 6. Partition into chapters (single spine for papers <= 24 pages; logical chunks for dissertations)
        val chapters = partitionIntoChapters(linked.blocks, metadata.title, totalPages)

        // 7. Build TOC, anchors, and final manifest with resolved chapterIndex values
        val chapterByAnchor = mutableMapOf<String, Int>()
        val toc = mutableListOf<TocEntry>()
        val anchors = mutableListOf<ParagraphAnchor>()

        for (ch in chapters) {
            for (block in ch.blocks) {
                chapterByAnchor[block.anchorId] = ch.index
                anchors.add(ParagraphAnchor(block.anchorId, ch.index, block.sourcePage))
                if (block is ReflowBlock.Heading) {
                    toc.add(
                        TocEntry(
                            id = "toc_${toc.size + 1}",
                            title = block.text,
                            level = block.level,
                            chapterIndex = ch.index,
                            anchorId = block.anchorId,
                            sourcePage = block.sourcePage
                        )
                    )
                }
            }
        }

        val resolvedFigures = figureAssets.map { it.copy(chapterIndex = chapterByAnchor[it.anchorId] ?: 0) }
        val resolvedTables = tableAssets.map { it.copy(chapterIndex = chapterByAnchor[it.anchorId] ?: 0) }

        val chapterMetas = chapters.map { ch ->
            ChapterMeta(
                index = ch.index,
                id = ch.id,
                title = ch.title,
                htmlFile = "chapter_${ch.index}.html",
                startPdfPage = ch.startPdfPage,
                endPdfPage = ch.endPdfPage,
                wordCount = countWords(ch.blocks)
            )
        }

        val detectedColumns = if (twoColumnPages * 2 >= totalPages.coerceAtLeast(1)) 2 else 1

        val manifest = DemicManifest(
            documentId = documentId,
            title = metadata.title,
            authors = metadata.authors,
            language = metadata.language,
            pageCount = totalPages,
            detectedColumnsMode = detectedColumns,
            sourceFormat = "pdf",
            chapters = chapterMetas,
            toc = toc,
            figures = resolvedFigures,
            tables = resolvedTables,
            references = linked.references,
            paragraphAnchors = anchors
        )

        packageWriter.writeCacheDirectory(outputDir, manifest, chapters)

        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
        val diagnostics = ReflowDiagnostics(
            title = manifest.title,
            authors = manifest.authors,
            language = manifest.language,
            pageCount = totalPages,
            detectedColumnsMode = detectedColumns,
            chapterCount = chapters.size,
            headingCount = toc.size,
            paragraphCount = linked.blocks.count { it is ReflowBlock.Paragraph },
            figureCount = resolvedFigures.size,
            tableCount = resolvedTables.size,
            equationCount = eqSeq,
            referenceCount = linked.references.size,
            linkedCitationCount = linked.linkedCitationCount,
            strippedBoilerplateLines = stripped.strippedLineCount,
            elapsedMs = elapsedMs
        )

        return ReflowConversionResult(manifest, chapters, diagnostics)
    }

    private fun stitchCrossPageParagraphs(blocks: List<ReflowBlock>): List<ReflowBlock> {
        if (blocks.size < 2) return blocks
        val out = mutableListOf<ReflowBlock>()
        for (block in blocks) {
            val prev = out.lastOrNull()
            if (prev is ReflowBlock.Paragraph && block is ReflowBlock.Paragraph &&
                prev.sourcePage + 1 == block.sourcePage && !prev.isAbstract && !block.isAbstract
            ) {
                val prevText = prev.spans.joinToString("") { spanText(it) }.trimEnd()
                val curText = block.spans.joinToString("") { spanText(it) }.trimStart()
                val prevIncomplete = prevText.isNotEmpty() && !prevText.endsWith(".") && !prevText.endsWith("?") && !prevText.endsWith("!") && !prevText.endsWith(":")
                val curContinues = curText.firstOrNull()?.isLowerCase() == true
                if (prevIncomplete && curContinues) {
                    val combinedSpans = if (prevText.endsWith("-") && !prevText.endsWith("--")) {
                        val lastSpan = prev.spans.last()
                        val updatedLast = when (lastSpan) {
                            is InlineSpan.Plain -> lastSpan.copy(text = lastSpan.text.trimEnd().dropLast(1))
                            else -> lastSpan
                        }
                        prev.spans.dropLast(1) + updatedLast + block.spans
                    } else {
                        prev.spans + InlineSpan.Plain(" ") + block.spans
                    }
                    out[out.lastIndex] = prev.copy(spans = combinedSpans)
                    continue
                }
            }
            out.add(block)
        }
        return out
    }

    private fun partitionIntoChapters(
        blocks: List<ReflowBlock>,
        docTitle: String,
        totalPages: Int
    ): List<ReflowChapter> {
        if (blocks.isEmpty()) {
            return listOf(ReflowChapter(0, "ch_0", docTitle, 0, (totalPages - 1).coerceAtLeast(0), emptyList()))
        }
        if (totalPages <= 24) {
            return listOf(
                ReflowChapter(
                    index = 0,
                    id = "ch_0",
                    title = docTitle,
                    startPdfPage = blocks.minOf { it.sourcePage },
                    endPdfPage = blocks.maxOf { it.sourcePage },
                    blocks = blocks
                )
            )
        }

        // For long documents (e.g. dissertations), split into clean chapters around level-1 headings or every ~12 pages
        val chapters = mutableListOf<ReflowChapter>()
        var current = mutableListOf<ReflowBlock>()
        var currentTitle = docTitle
        var chunkStartPage = blocks.first().sourcePage

        fun flushChapter() {
            if (current.isEmpty()) return
            val idx = chapters.size
            chapters.add(
                ReflowChapter(
                    index = idx,
                    id = "ch_$idx",
                    title = currentTitle,
                    startPdfPage = current.minOf { it.sourcePage },
                    endPdfPage = current.maxOf { it.sourcePage },
                    blocks = current.toList()
                )
            )
            current = mutableListOf()
        }

        for (block in blocks) {
            val pagesInChunk = block.sourcePage - chunkStartPage
            val isLevel1Break = block is ReflowBlock.Heading && block.level == 1 && pagesInChunk >= 4 && current.size >= 10
            val isMaxPageBreak = pagesInChunk >= 14 && current.size >= 15
            if (isLevel1Break || isMaxPageBreak) {
                flushChapter()
                chunkStartPage = block.sourcePage
                currentTitle = if (block is ReflowBlock.Heading) block.text else "$docTitle (p. ${block.sourcePage + 1})"
            }
            current.add(block)
        }
        flushChapter()
        return chapters
    }

    private fun estimateBodyFontSize(pages: List<io.github.gap19.demic.core.model.ProbedPage>): Float {
        val counts = mutableMapOf<Int, Int>()
        for (page in pages.take(8)) {
            for (g in page.glyphs) {
                if (g.unicode.isNotBlank() && g.fontSizePt in 6f..22f) {
                    val b = (g.fontSizePt * 2f).toInt()
                    counts[b] = (counts[b] ?: 0) + 1
                }
            }
        }
        return (counts.maxByOrNull { it.value }?.key ?: 20) / 2f
    }

    private fun countWords(blocks: List<ReflowBlock>): Int {
        var words = 0
        for (b in blocks) {
            val text = when (b) {
                is ReflowBlock.Heading -> b.text
                is ReflowBlock.Paragraph -> b.spans.joinToString("") { spanText(it) }
                is ReflowBlock.Figure -> b.caption
                is ReflowBlock.Table -> b.caption + " " + b.headers.joinToString(" ")
                is ReflowBlock.ReferenceItem -> b.text
                is ReflowBlock.DisplayEquation -> ""
            }
            if (text.isNotBlank()) {
                words += text.trim().split(Regex("\\s+")).size
            }
        }
        return words
    }

    private fun spanText(span: InlineSpan): String = when (span) {
        is InlineSpan.Plain -> span.text
        is InlineSpan.Bold -> span.text
        is InlineSpan.Italic -> span.text
        is InlineSpan.Superscript -> span.text
        is InlineSpan.Subscript -> span.text
        is InlineSpan.MathVar -> span.text
        is InlineSpan.CitationLink -> span.text
        is InlineSpan.FigureRef -> span.text
    }
}
