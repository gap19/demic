package io.github.gap19.demic.core.pipeline

import io.github.gap19.demic.core.model.NormalizedRect
import io.github.gap19.demic.core.model.PdfOutlineItem
import io.github.gap19.demic.core.model.ProbedPage
import java.io.Closeable

interface PdfDocumentProbe : Closeable {
    val pageCount: Int
    val rawMetadataTitle: String?
    val rawMetadataAuthor: String?
    val outlines: List<PdfOutlineItem>

    fun probePage(pageIndex: Int): ProbedPage

    fun renderRegionPng(
        pageIndex: Int,
        normRect: NormalizedRect,
        dpi: Int,
        transparentInk: Boolean
    ): ByteArray
}
