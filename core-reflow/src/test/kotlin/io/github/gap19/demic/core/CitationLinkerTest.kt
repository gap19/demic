package io.github.gap19.demic.core

import io.github.gap19.demic.core.model.InlineSpan
import io.github.gap19.demic.core.model.LinkTextAnchor
import io.github.gap19.demic.core.model.ReflowBlock
import io.github.gap19.demic.core.pipeline.CitationAndReferenceLinker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CitationLinkerTest {

    private fun paragraph(page: Int, vararg spans: InlineSpan) =
        ReflowBlock.Paragraph("p_$page", page, spans.toList())

    private fun reference(id: Int, page: Int, text: String, y: Float = 0.5f) =
        ReflowBlock.ReferenceItem("ref_anchor_$id", page, "ref_$id", null, text, y)

    @Test
    fun citationSpanningItalicEtAlIsLinked() {
        val blocks = listOf(
            paragraph(0, InlineSpan.Plain("As argued by (Lumineau "), InlineSpan.Italic("et al."), InlineSpan.Plain(", 2021), trust matters.")),
            reference(1, 3, "Lumineau, F., Wang, W. and Schilke, O. (2021). Blockchain governance. Organization Science.")
        )
        val result = CitationAndReferenceLinker().linkAll(blocks, emptyList(), emptyList(), emptyList())
        val para = result.blocks.first() as ReflowBlock.Paragraph
        val link = para.spans.filterIsInstance<InlineSpan.CitationLink>().single()
        assertEquals("(Lumineau et al., 2021)", link.text)
        assertEquals(listOf("ref_1"), link.refIds)
        assertEquals("As argued by (Lumineau et al., 2021), trust matters.", para.spans.joinToString("") { CitationAndReferenceLinker.spanText(it) })
    }

    @Test
    fun hyphenatedSurnameIsIndexed() {
        val blocks = listOf(
            paragraph(0, InlineSpan.Plain("Governance frameworks (M\u00fcller-Bloch et al., 2018) remain open.")),
            reference(1, 4, "M\u00fcller-Bloch, C., Beck, R. and King, J. (2018). Governance in the blockchain economy.")
        )
        val result = CitationAndReferenceLinker().linkAll(blocks, emptyList(), emptyList(), emptyList())
        assertEquals(1, result.linkedCitationCount)
    }

    @Test
    fun superscriptCitationIsResolvedThroughNativeLink() {
        val blocks = listOf(
            paragraph(0, InlineSpan.Plain("Ledgers are replicated"), InlineSpan.Superscript("12"), InlineSpan.Plain(" across peers.")),
            reference(1, 5, "Androulaki, E. et al. Hyperledger Fabric. EuroSys 2018.", y = 0.20f),
            reference(2, 5, "Nakamoto, S. Bitcoin: a peer-to-peer electronic cash system. 2008.", y = 0.42f)
        )
        val anchors = listOf(LinkTextAnchor(sourcePage = 0, text = "12", targetPageIndex = 5, targetYNorm = 0.41f))
        val result = CitationAndReferenceLinker().linkAll(blocks, anchors, emptyList(), emptyList())
        val link = (result.blocks.first() as ReflowBlock.Paragraph).spans.filterIsInstance<InlineSpan.CitationLink>().single()
        assertTrue(link.superscript)
        assertEquals(listOf("ref_2"), link.refIds)
    }
}
