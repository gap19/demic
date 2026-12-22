package io.github.gap19.demic.core.pipeline

import io.github.gap19.demic.core.epub.DemicPackageWriter
import io.github.gap19.demic.core.model.ChapterMeta
import io.github.gap19.demic.core.model.DemicManifest
import io.github.gap19.demic.core.model.FigureAssetMeta
import io.github.gap19.demic.core.model.GlyphPosition
import io.github.gap19.demic.core.model.GlyphSpacing
import io.github.gap19.demic.core.model.InlineSpan
import io.github.gap19.demic.core.model.LinkTextAnchor
import io.github.gap19.demic.core.model.ParagraphAnchor
import io.github.gap19.demic.core.model.ProbedPage
import io.github.gap19.demic.core.model.ReflowBlock
import io.github.gap19.demic.core.model.ReflowChapter
import io.github.gap19.demic.core.model.ReflowDiagnostics
import io.github.gap19.demic.core.model.TableAssetMeta
import io.github.gap19.demic.core.model.TocEntry
import java.io.File
import java.text.Normalizer
import kotlin.math.abs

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

    /**
     * Converts a PDF into the reflowable cache directory.
     *
     * Short documents are probed once and kept in memory. Long documents (for example
     * dissertations) use two passes: a glyph-only statistics pass and a streaming pass
     * that processes and discards one page at a time, bounding peak memory usage.
     *
     * [onProgress] receives (completedSteps, totalSteps). Callers may throw from it to
     * cancel a conversion cooperatively.
     */
    fun processToCacheDir(
        probe: PdfDocumentProbe,
        documentId: String,
        fallbackFileName: String,
        outputDir: File,
        onProgress: ((completedSteps: Int, totalSteps: Int) -> Unit)? = null
    ): ReflowConversionResult {
        val startNs = System.nanoTime()
        outputDir.mkdirs()
        val assetsDir = File(outputDir, "assets").apply { mkdirs() }

        val totalPages = probe.pageCount
        val totalSteps = (totalPages * 2).coerceAtLeast(1)
        val retainAll = totalPages <= RETAIN_ALL_PAGE_LIMIT
        val retained = HashMap<Int, ProbedPage>()
        val marginInfos = ArrayList<io.github.gap19.demic.core.pipeline.PageMarginInfo>(totalPages)

        // Pass 1: statistics for running headers, footers and body font size
        for (p in 0 until totalPages) {
            val keepFull = retainAll || p < METADATA_PAGES
            val page = if (keepFull) probe.probePage(p) else probe.probePageText(p)
            marginInfos.add(boilerplateStripper.analyze(page))
            if (keepFull) retained[p] = page
            onProgress?.invoke(p + 1, totalSteps)
        }
        val stats = boilerplateStripper.buildStats(marginInfos)

        // Metadata from the first cleaned pages
        val metaPages = (0 until minOf(METADATA_PAGES, totalPages)).mapNotNull { idx ->
            retained[idx]?.let { boilerplateStripper.stripPage(it, stats).page }
        }
        val metadata = metadataExtractor.extract(
            pages = metaPages,
            rawMetadataTitle = probe.rawMetadataTitle,
            rawMetadataAuthor = probe.rawMetadataAuthor,
            fallbackFileName = fallbackFileName
        )
        val bodyFontSize = estimateBodyFontSize(metaPages)

        val rawBlocks = mutableListOf<ReflowBlock>()
        val figureAssets = mutableListOf<FigureAssetMeta>()
        val tableAssets = mutableListOf<TableAssetMeta>()
        val linkAnchors = mutableListOf<LinkTextAnchor>()

        var twoColumnPages = 0
        var inReferences = false
        var blockSeq = 0
        var figSeq = 0
        var tblSeq = 0
        var eqSeq = 0
        var refSeq = 0
        var strippedLines = 0

        // Pass 2: streaming page processing
        for (p in 0 until totalPages) {
            val raw = retained.remove(p) ?: probe.probePage(p)
            val strippedPage = boilerplateStripper.stripPage(raw, stats)
            strippedLines += strippedPage.strippedLineCount
            val cutoffY = if (p == 0) metadata.firstPagePreambleCutoffY else null
            val page = if (cutoffY != null) {
                strippedPage.page.copy(glyphs = strippedPage.page.glyphs.filter { it.y >= cutoffY })
            } else {
                strippedPage.page
            }

            collectLinkAnchors(page, linkAnchors)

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
                    is DraftBlock.Heading -> rawBlocks.add(
                        ReflowBlock.Heading(
                            anchorId = anchorId,
                            sourcePage = draft.sourcePage,
                            level = draft.level,
                            text = draft.text
                        )
                    )

                    is DraftBlock.Paragraph -> {
                        if (draft.isReferenceItem) {
                            val plain = draft.spans.joinToString("") { spanText(it) }.trim()
                            if (plain.length >= 16) {
                                refSeq++
                                val label = Regex("^(\\[\\d{1,3}\\]|\\d{1,3}\\.)").find(plain)?.groupValues?.get(1)
                                rawBlocks.add(
                                    ReflowBlock.ReferenceItem(
                                        anchorId = "ref_anchor_$refSeq",
                                        sourcePage = draft.sourcePage,
                                        refId = "ref_$refSeq",
                                        label = label,
                                        text = plain,
                                        yNorm = (draft.y0 / page.heightPt).coerceIn(0f, 1f)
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
                        val pngBytes = probe.renderRegionPng(draft.sourcePage, draft.cropRect, 320, true)
                        if (pngBytes.isNotEmpty()) {
                            File(assetsDir, fileName).writeBytes(pngBytes)
                            val widthPt = draft.cropRect.width * page.widthPt
                            val heightPt = draft.cropRect.height * page.heightPt
                            rawBlocks.add(
                                ReflowBlock.DisplayEquation(
                                    anchorId = anchorId,
                                    sourcePage = draft.sourcePage,
                                    imageFile = "assets/$fileName",
                                    equationNumber = draft.equationNumber,
                                    aspectRatio = if (heightPt > 0.5f) widthPt / heightPt else 4f,
                                    widthEm = (widthPt / bodyFontSize.coerceAtLeast(4f)).coerceIn(2f, 60f)
                                )
                            )
                        }
                    }

                    is DraftBlock.Visual -> {
                        val el = draft.element
                        val widthPt = el.cropRect.width * page.widthPt
                        val heightPt = el.cropRect.height * page.heightPt
                        val aspect = if (heightPt > 0.5f) widthPt / heightPt else 1.5f
                        if (el.isTable) {
                            tblSeq++
                            val assetId = "tbl_$tblSeq"
                            val fileName = "tbl_p${draft.sourcePage + 1}_$tblSeq.png"
                            val pngBytes = probe.renderRegionPng(draft.sourcePage, el.cropRect, 260, false)
                            if (pngBytes.isNotEmpty()) {
                                File(assetsDir, fileName).writeBytes(pngBytes)
                                rawBlocks.add(
                                    ReflowBlock.Table(
                                        anchorId = anchorId,
                                        sourcePage = draft.sourcePage,
                                        assetId = assetId,
                                        label = el.label,
                                        caption = el.caption,
                                        headers = el.structuredHeaders,
                                        rows = el.structuredRows,
                                        fallbackImageFile = "assets/$fileName",
                                        aspectRatio = aspect
                                    )
                                )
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
                            val pngBytes = probe.renderRegionPng(draft.sourcePage, el.cropRect, 260, false)
                            if (pngBytes.isNotEmpty()) {
                                File(assetsDir, fileName).writeBytes(pngBytes)
                                rawBlocks.add(
                                    ReflowBlock.Figure(
                                        anchorId = anchorId,
                                        sourcePage = draft.sourcePage,
                                        assetId = assetId,
                                        label = el.label,
                                        caption = el.caption,
                                        imageFile = "assets/$fileName",
                                        aspectRatio = aspect
                                    )
                                )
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
            onProgress?.invoke(totalPages + p + 1, totalSteps)
        }

        // Merge paragraphs split across pages, even when a float sits between them
        val stitchedBlocks = stitchCrossPageParagraphs(rawBlocks, metadata.language)

        // Link citations and figure/table references
        val linked = citationLinker.linkAll(stitchedBlocks, linkAnchors, figureAssets, tableAssets)

        // Partition into chapters (single spine for papers; logical chunks for dissertations)
        val chapters = partitionIntoChapters(linked.blocks, metadata.title, totalPages)

        val chapterByAnchor = mutableMapOf<String, Int>()
        val detectedToc = mutableListOf<TocEntry>()
        val anchors = mutableListOf<ParagraphAnchor>()

        for (ch in chapters) {
            for (block in ch.blocks) {
                chapterByAnchor[block.anchorId] = ch.index
                anchors.add(ParagraphAnchor(block.anchorId, ch.index, block.sourcePage))
                if (block is ReflowBlock.Heading) {
                    detectedToc.add(
                        TocEntry(
                            id = "toc_${detectedToc.size + 1}",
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

        val toc = buildOutlineToc(probe, chapters, anchors) ?: detectedToc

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
            strippedBoilerplateLines = strippedLines,
            elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
        )

        return ReflowConversionResult(manifest, chapters, diagnostics)
    }

    private fun collectLinkAnchors(page: ProbedPage, out: MutableList<LinkTextAnchor>) {
        if (page.links.isEmpty() || page.glyphs.isEmpty()) return
        for (link in page.links) {
            val target = link.targetPageIndex ?: continue
            val r = link.sourceRect
            val inside = page.glyphs.filter { g ->
                val cx = (g.x + g.width * 0.5f) / page.widthPt
                val cy = (g.y + g.height * 0.5f) / page.heightPt
                cx in r.x0..r.x1 && cy in (r.y0 - 0.004f)..(r.y1 + 0.004f)
            }.sortedWith(compareBy<GlyphPosition> { it.baselineY }.thenBy { it.x })
            if (inside.isEmpty()) continue
            val sb = StringBuilder()
            var prev: GlyphPosition? = null
            for (g in inside) {
                if (prev != null && (abs(g.baselineY - prev.baselineY) > 2f || GlyphSpacing.shouldInsertSpace(prev, g))) sb.append(' ')
                sb.append(g.unicode)
                prev = g
            }
            val text = sb.toString().trim()
            if (text.isNotEmpty() && text.length <= 120) {
                out.add(LinkTextAnchor(page.pageIndex, text, target, link.targetYNorm))
            }
        }
    }

    /**
     * Builds the table of contents from native PDF bookmarks when they are rich enough,
     * mapping each bookmark to the matching heading (or first block) on its page.
     */
    private fun buildOutlineToc(
        probe: PdfDocumentProbe,
        chapters: List<ReflowChapter>,
        anchors: List<ParagraphAnchor>
    ): List<TocEntry>? {
        val outlines = try { probe.outlines } catch (_: Exception) { emptyList() }
        if (outlines.size < 3 || anchors.isEmpty()) return null

        val headings = chapters.flatMap { ch -> ch.blocks.filterIsInstance<ReflowBlock.Heading>().map { it to ch.index } }
        val result = mutableListOf<TocEntry>()
        for (item in outlines) {
            val key = normalizeTitle(item.title)
            if (key.isEmpty()) continue
            val heading = headings.firstOrNull { (h, _) ->
                h.sourcePage == item.pageIndex && normalizeTitle(h.text).let { it.isNotEmpty() && (it.startsWith(key) || key.startsWith(it)) }
            }
            val (anchorId, chapterIndex, page) = if (heading != null) {
                Triple(heading.first.anchorId, heading.second, heading.first.sourcePage)
            } else {
                val anchor = anchors.firstOrNull { it.sourcePage >= item.pageIndex } ?: anchors.last()
                Triple(anchor.anchorId, anchor.chapterIndex, anchor.sourcePage)
            }
            result.add(
                TocEntry(
                    id = "toc_${result.size + 1}",
                    title = item.title.trim(),
                    level = item.level.coerceIn(1, 3),
                    chapterIndex = chapterIndex,
                    anchorId = anchorId,
                    sourcePage = page
                )
            )
        }
        return result.takeIf { it.size >= 3 }
    }

    private fun normalizeTitle(raw: String): String {
        val decomposed = Normalizer.normalize(raw.lowercase(), Normalizer.Form.NFD)
        return decomposed.replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "")
            .replace(Regex("[^a-z0-9]"), "")
            .take(40)
    }

    private fun stitchCrossPageParagraphs(blocks: List<ReflowBlock>, language: String): List<ReflowBlock> {
        if (blocks.size < 2) return blocks
        val out = mutableListOf<ReflowBlock>()
        var lastParagraphIdx = -1
        for (block in blocks) {
            if (block is ReflowBlock.Paragraph && lastParagraphIdx >= 0) {
                val prev = out[lastParagraphIdx] as ReflowBlock.Paragraph
                val onlyFloatsBetween = (lastParagraphIdx + 1 until out.size).all {
                    val b = out[it]
                    b is ReflowBlock.Figure || b is ReflowBlock.Table || b is ReflowBlock.DisplayEquation
                }
                if (onlyFloatsBetween && prev.sourcePage + 1 == block.sourcePage && !prev.isAbstract && !block.isAbstract) {
                    val prevText = prev.spans.joinToString("") { spanText(it) }.trimEnd()
                    val curText = block.spans.joinToString("") { spanText(it) }.trimStart()
                    val prevIncomplete = prevText.isNotEmpty() && !prevText.endsWith(".") &&
                        !prevText.endsWith("?") && !prevText.endsWith("!") && !prevText.endsWith(":")
                    val curContinues = curText.firstOrNull()?.isLowerCase() == true
                    if (prevIncomplete && curContinues) {
                        val combinedSpans = if (prevText.endsWith("-") && !prevText.endsWith("--")) {
                            if (ParagraphAndMathReconstructor.shouldKeepHyphenAcrossBreak(prevText, curText, language)) {
                                val lastSpan = prev.spans.last()
                                val trimmedLast = CitationAndReferenceLinker.replaceSpanText(lastSpan, spanText(lastSpan).trimEnd())
                                prev.spans.dropLast(1) + trimmedLast + block.spans
                            } else {
                                val lastSpan = prev.spans.last()
                                val stripped = spanText(lastSpan).trimEnd().dropLast(1)
                                val head = if (stripped.isEmpty()) prev.spans.dropLast(1) else {
                                    prev.spans.dropLast(1) + CitationAndReferenceLinker.replaceSpanText(lastSpan, stripped)
                                }
                                head + block.spans
                            }
                        } else {
                            prev.spans + InlineSpan.Plain(" ") + block.spans
                        }
                        out[lastParagraphIdx] = prev.copy(spans = combinedSpans)
                        continue
                    }
                }
            }
            out.add(block)
            when (block) {
                is ReflowBlock.Paragraph -> lastParagraphIdx = out.lastIndex
                is ReflowBlock.Heading, is ReflowBlock.ReferenceItem -> lastParagraphIdx = -1
                else -> Unit
            }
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

    private fun estimateBodyFontSize(pages: List<ProbedPage>): Float {
        val counts = mutableMapOf<Int, Int>()
        for (page in pages) {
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
            if (text.isNotBlank()) words += text.trim().split(Regex("\\s+")).size
        }
        return words
    }

    private fun spanText(span: InlineSpan): String = CitationAndReferenceLinker.spanText(span)

    companion object {
        private const val RETAIN_ALL_PAGE_LIMIT = 40
        private const val METADATA_PAGES = 8
    }
}
