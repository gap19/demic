package io.github.gap19.demic.core.model

import kotlinx.serialization.Serializable

enum class ReflowProfile(val storageKey: String) {
    AUTO("auto"),
    ARTICLE("article"),
    DISSERTATION("dissertation");

    companion object {
        fun fromKey(key: String?): ReflowProfile =
            entries.firstOrNull { it.storageKey.equals(key, ignoreCase = true) } ?: AUTO
    }
}

enum class ResolvedDocumentProfile(val storageKey: String) {
    ARTICLE("article"),
    DISSERTATION("dissertation");

    companion object {
        fun fromKey(key: String?): ResolvedDocumentProfile =
            entries.firstOrNull { it.storageKey.equals(key, ignoreCase = true) } ?: ARTICLE
    }
}

@Serializable
data class DemicManifest(
    val version: Int = 1,
    val documentId: String,
    val title: String,
    val authors: String,
    val language: String,
    val pageCount: Int,
    val detectedColumnsMode: Int,
    val sourceFormat: String = "pdf",
    val chapters: List<ChapterMeta>,
    val toc: List<TocEntry>,
    val figures: List<FigureAssetMeta>,
    val tables: List<TableAssetMeta>,
    val references: Map<String, ReferenceEntry>,
    val paragraphAnchors: List<ParagraphAnchor>,
    val coverImageFile: String? = null,
    val documentProfile: String = "article"
) {
    companion object {
        const val CURRENT_VERSION: Int = 2
    }
}

@Serializable
data class ChapterMeta(
    val index: Int,
    val id: String,
    val title: String,
    val htmlFile: String,
    val startPdfPage: Int,
    val endPdfPage: Int,
    val wordCount: Int
)

@Serializable
data class TocEntry(
    val id: String,
    val title: String,
    val level: Int,
    val chapterIndex: Int,
    val anchorId: String,
    val sourcePage: Int
)

@Serializable
data class FigureAssetMeta(
    val id: String,
    val label: String,
    val caption: String,
    val imageFile: String,
    val chapterIndex: Int,
    val anchorId: String,
    val sourcePage: Int,
    val aspectRatio: Float
)

@Serializable
data class TableAssetMeta(
    val id: String,
    val label: String,
    val caption: String,
    val imageFile: String,
    val hasStructuredHtml: Boolean,
    val chapterIndex: Int,
    val anchorId: String,
    val sourcePage: Int
)

@Serializable
data class ReferenceEntry(
    val id: String,
    val numericKey: String?,
    val authorYearKeys: List<String>,
    val rawText: String,
    val sourcePage: Int,
    val anchorId: String
)

@Serializable
data class ParagraphAnchor(
    val anchorId: String,
    val chapterIndex: Int,
    val sourcePage: Int
)

sealed class InlineSpan {
    data class Plain(val text: String) : InlineSpan()
    data class Bold(val text: String) : InlineSpan()
    data class Italic(val text: String) : InlineSpan()
    data class Superscript(val text: String) : InlineSpan()
    data class Subscript(val text: String) : InlineSpan()
    data class MathVar(val text: String) : InlineSpan()
    data class CitationLink(
        val text: String,
        val refIds: List<String>,
        val superscript: Boolean = false
    ) : InlineSpan()
    data class FigureRef(val text: String, val targetAssetId: String) : InlineSpan()
}

sealed class ReflowBlock {
    abstract val anchorId: String
    abstract val sourcePage: Int

    data class Heading(
        override val anchorId: String,
        override val sourcePage: Int,
        val level: Int,
        val text: String
    ) : ReflowBlock()

    data class Paragraph(
        override val anchorId: String,
        override val sourcePage: Int,
        val spans: List<InlineSpan>,
        val isAbstract: Boolean = false
    ) : ReflowBlock()

    data class BlockQuote(
        override val anchorId: String,
        override val sourcePage: Int,
        val spans: List<InlineSpan>
    ) : ReflowBlock()

    data class Footnote(
        override val anchorId: String,
        override val sourcePage: Int,
        val marker: String?,
        val spans: List<InlineSpan>
    ) : ReflowBlock()

    data class DisplayEquation(
        override val anchorId: String,
        override val sourcePage: Int,
        val imageFile: String,
        val equationNumber: String?,
        val aspectRatio: Float,
        val widthEm: Float = 0f
    ) : ReflowBlock()

    data class Figure(
        override val anchorId: String,
        override val sourcePage: Int,
        val assetId: String,
        val label: String,
        val caption: String,
        val imageFile: String,
        val aspectRatio: Float
    ) : ReflowBlock()

    data class Table(
        override val anchorId: String,
        override val sourcePage: Int,
        val assetId: String,
        val label: String,
        val caption: String,
        val headers: List<String>,
        val rows: List<List<String>>,
        val fallbackImageFile: String,
        val aspectRatio: Float = 0f
    ) : ReflowBlock()

    data class ReferenceItem(
        override val anchorId: String,
        override val sourcePage: Int,
        val refId: String,
        val label: String?,
        val text: String,
        val yNorm: Float = -1f
    ) : ReflowBlock()
}

data class ReflowChapter(
    val index: Int,
    val id: String,
    val title: String,
    val startPdfPage: Int,
    val endPdfPage: Int,
    val blocks: List<ReflowBlock>
)

data class ReflowDiagnostics(
    val title: String,
    val authors: String,
    val language: String,
    val pageCount: Int,
    val detectedColumnsMode: Int,
    val chapterCount: Int,
    val headingCount: Int,
    val paragraphCount: Int,
    val figureCount: Int,
    val tableCount: Int,
    val equationCount: Int,
    val referenceCount: Int,
    val linkedCitationCount: Int,
    val strippedBoilerplateLines: Int,
    val elapsedMs: Long,
    val documentProfile: String = "article"
)
