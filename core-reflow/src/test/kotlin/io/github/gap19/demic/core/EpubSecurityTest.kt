package io.github.gap19.demic.core

import io.github.gap19.demic.core.epub.EpubImporter
import io.github.gap19.demic.core.epub.EpubLimitExceededException
import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class EpubSecurityTest {

    private fun zip(entries: Map<String, String>): ByteArray {
        val bos = ByteArrayOutputStream()
        ZipOutputStream(bos).use { zos ->
            for ((name, content) in entries) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(content.toByteArray())
                zos.closeEntry()
            }
        }
        return bos.toByteArray()
    }

    private val opf = """<?xml version="1.0"?>
<package xmlns="http://www.idpf.org/2007/opf" version="3.0">
  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>Safe Book</dc:title><dc:language>en</dc:language></metadata>
  <manifest><item id="c1" href="c1.xhtml" media-type="application/xhtml+xml"/></manifest>
  <spine><itemref idref="c1"/></spine>
</package>"""

    private val container = """<?xml version="1.0"?>
<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
  <rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles>
</container>"""

    @Test
    fun activeContentIsRemovedFromChapters() {
        val chapter = """<html><body><p onclick="steal()">Hello</p><script>alert(1)</script>
            <iframe src="x.html"></iframe><a href="javascript:alert(2)">link</a><img src="missing.png" onerror="boom()"/></body></html>"""
        val dir = Files.createTempDirectory("demic_epub_sanitize").toFile()
        try {
            EpubImporter().importToCacheDir(
                ByteArrayInputStream(zip(mapOf("META-INF/container.xml" to container, "OEBPS/content.opf" to opf, "OEBPS/c1.xhtml" to chapter))),
                "safe", "Safe", dir
            )
            val html = File(dir, "chapter_0.html").readText()
            val doc = Jsoup.parse(html)
            assertTrue(doc.select("script, iframe").isEmpty())
            assertFalse(html.contains("onclick"))
            assertFalse(html.contains("onerror"))
            assertFalse(html.contains("javascript:"))
            assertTrue(html.contains("Hello"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun zipSlipEntriesAreIgnored() {
        val parent = Files.createTempDirectory("demic_epub_slip").toFile()
        val dir = File(parent, "cache")
        try {
            val manifest = EpubImporter().importToCacheDir(
                ByteArrayInputStream(
                    zip(
                        mapOf(
                            "META-INF/container.xml" to container,
                            "OEBPS/content.opf" to opf,
                            "OEBPS/c1.xhtml" to "<html><body><p>Body</p></body></html>",
                            "../../evil.txt" to "owned"
                        )
                    )
                ),
                "slip", "Slip", dir
            )
            assertEquals("Safe Book", manifest.title)
            assertFalse(File(parent, "evil.txt").exists())
            assertFalse(File(parent.parentFile, "evil.txt").exists())
        } finally {
            parent.deleteRecursively()
        }
    }

    @Test(expected = EpubLimitExceededException::class)
    fun oversizedArchivesAreRejected() {
        val dir = Files.createTempDirectory("demic_epub_limit").toFile()
        try {
            EpubImporter(maxTotalBytes = 64).importToCacheDir(
                ByteArrayInputStream(zip(mapOf("OEBPS/big.xhtml" to "x".repeat(4096)))),
                "big", "Big", dir
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun divOnlyChaptersStillReceiveAnchors() {
        val chapter = """<html><body><div>First div block without p tags.</div><div>Second div block.</div></body></html>"""
        val dir = Files.createTempDirectory("demic_epub_div").toFile()
        try {
            val manifest = EpubImporter().importToCacheDir(
                ByteArrayInputStream(zip(mapOf("META-INF/container.xml" to container, "OEBPS/content.opf" to opf, "OEBPS/c1.xhtml" to chapter))),
                "divs", "Divs", dir
            )
            assertTrue("Div-only EPUB chapters must produce paragraph anchors", manifest.paragraphAnchors.size >= 2)
            val html = File(dir, "chapter_0.html").readText()
            assertTrue(html.contains("data-anchor=\"ep_0_1\""))
        } finally {
            dir.deleteRecursively()
        }
    }
}
