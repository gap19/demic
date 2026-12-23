package io.github.gap19.demic.core.epub

import io.github.gap19.demic.core.model.DemicManifest
import io.github.gap19.demic.core.model.ReflowChapter
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class DemicPackageWriter(
    private val htmlBuilder: HtmlChapterBuilder = HtmlChapterBuilder()
) {
    private val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
    }

    fun writeCacheDirectory(
        outputDir: File,
        manifest: DemicManifest,
        chapters: List<ReflowChapter>
    ) {
        outputDir.mkdirs()
        for (ch in chapters) {
            val html = htmlBuilder.buildChapterFragment(manifest, ch, includeHeader = ch.index == 0)
            File(outputDir, "chapter_${ch.index}.html").writeText(html, Charsets.UTF_8)
        }
        File(outputDir, MANIFEST_FILE_NAME).writeText(json.encodeToString(manifest), Charsets.UTF_8)
    }

    fun readManifest(cacheDir: File): DemicManifest {
        val raw = File(cacheDir, MANIFEST_FILE_NAME).readText(Charsets.UTF_8)
        return json.decodeFromString(raw)
    }

    fun exportDemicEpub(
        cacheDir: File,
        manifest: DemicManifest,
        destinationFile: File
    ) {
        destinationFile.parentFile?.mkdirs()
        ZipOutputStream(BufferedOutputStream(FileOutputStream(destinationFile))).use { zos ->
            // 1. Uncompressed mimetype entry MUST be first in a valid EPUB 3 archive
            val mimeBytes = "application/epub+zip".toByteArray(Charsets.US_ASCII)
            val mimeEntry = ZipEntry("mimetype").apply {
                method = ZipEntry.STORED
                size = mimeBytes.size.toLong()
                compressedSize = mimeBytes.size.toLong()
                crc = CRC32().apply { update(mimeBytes) }.value
            }
            zos.putNextEntry(mimeEntry)
            zos.write(mimeBytes)
            zos.closeEntry()

            // 2. META-INF/container.xml
            writeTextEntry(
                zos,
                "META-INF/container.xml",
                """<?xml version="1.0" encoding="UTF-8"?>
<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
  <rootfiles>
    <rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/>
  </rootfiles>
</container>
"""
            )

            // 3. Minimal stylesheet for standard EPUB readers
            writeTextEntry(
                zos,
                "OEBPS/styles/epub.css",
                """body { font-family: serif; line-height: 1.55; margin: 1.2em; }
h1, h2, h3 { line-height: 1.25; }
p { text-align: justify; hyphens: auto; margin: 0 0 0.75em 0; }
blockquote.academic-quote { font-size: 0.92em; margin: 0.85em 0 0.95em 1.2em; padding-left: 0.8em; border-left: 1.5px solid #bbb; }
aside.page-footnote { font-size: 0.83em; color: #555; margin: 0.45em 0; padding-left: 0.6em; border-left: 1px dotted #bbb; }
figure { margin: 1.2em 0; text-align: center; }
img { max-width: 100%; height: auto; }
figcaption { font-size: 0.88em; margin-top: 0.4em; }
table { border-collapse: collapse; width: 100%; font-size: 0.85em; }
th, td { border-bottom: 1px solid #bbb; padding: 0.35em 0.5em; text-align: left; }
"""
            )

            // 4. Chapters wrapped as valid XHTML
            val manifestItems = StringBuilder()
            val spineItems = StringBuilder()
            val navItems = StringBuilder()

            for (ch in manifest.chapters) {
                val frag = File(cacheDir, ch.htmlFile).readText(Charsets.UTF_8)
                val xhtmlName = "chapter_${ch.index}.xhtml"
                val xhtml = htmlBuilder.wrapStandaloneXhtml(ch.title, manifest.language, frag)
                writeTextEntry(zos, "OEBPS/$xhtmlName", xhtml)
                manifestItems.append("    <item id=\"ch_${ch.index}\" href=\"$xhtmlName\" media-type=\"application/xhtml+xml\"/>\n")
                spineItems.append("    <itemref idref=\"ch_${ch.index}\"/>\n")
                navItems.append("      <li><a href=\"$xhtmlName\">${HtmlChapterBuilder.escapeHtml(ch.title)}</a></li>\n")
            }

            // 5. Assets (cropped figures, tables, equations)
            val assetsDir = File(cacheDir, "assets")
            if (assetsDir.isDirectory) {
                var imgIdx = 0
                for (img in assetsDir.listFiles().orEmpty().sortedBy { it.name }) {
                    if (!img.isFile) continue
                    imgIdx++
                    val rel = "assets/${img.name}"
                    val mime = if (img.name.endsWith(".jpg", true) || img.name.endsWith(".jpeg", true)) "image/jpeg" else "image/png"
                    writeBytesEntry(zos, "OEBPS/$rel", img.readBytes())
                    manifestItems.append("    <item id=\"img_$imgIdx\" href=\"$rel\" media-type=\"$mime\"/>\n")
                }
            }

            // 6. Demic anchor manifest JSON inside package
            val manifestJson = json.encodeToString(manifest)
            writeTextEntry(zos, "OEBPS/$MANIFEST_FILE_NAME", manifestJson)
            manifestItems.append("    <item id=\"demic_manifest\" href=\"$MANIFEST_FILE_NAME\" media-type=\"application/json\"/>\n")

            // 7. EPUB 3 nav.xhtml
            writeTextEntry(
                zos,
                "OEBPS/nav.xhtml",
                """<?xml version="1.0" encoding="utf-8"?>
<!DOCTYPE html>
<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops" lang="${HtmlChapterBuilder.escapeAttr(manifest.language)}">
<head><meta charset="utf-8"/><title>Contents</title></head>
<body>
  <nav epub:type="toc" id="toc">
    <h1>Contents</h1>
    <ol>
$navItems    </ol>
  </nav>
</body>
</html>
"""
            )

            // 8. OEBPS/content.opf
            val opf = """<?xml version="1.0" encoding="utf-8"?>
<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="uid">
  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
    <dc:identifier id="uid">urn:demic:${HtmlChapterBuilder.escapeHtml(manifest.documentId)}</dc:identifier>
    <dc:title>${HtmlChapterBuilder.escapeHtml(manifest.title)}</dc:title>
    <dc:creator>${HtmlChapterBuilder.escapeHtml(manifest.authors.ifBlank { "Unknown" })}</dc:creator>
    <dc:language>${HtmlChapterBuilder.escapeHtml(manifest.language)}</dc:language>
  </metadata>
  <manifest>
    <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
    <item id="css" href="styles/epub.css" media-type="text/css"/>
$manifestItems  </manifest>
  <spine>
$spineItems  </spine>
</package>
"""
            writeTextEntry(zos, "OEBPS/content.opf", opf)
        }
    }

    private fun writeTextEntry(zos: ZipOutputStream, path: String, content: String) {
        writeBytesEntry(zos, path, content.toByteArray(Charsets.UTF_8))
    }

    private fun writeBytesEntry(zos: ZipOutputStream, path: String, bytes: ByteArray) {
        zos.putNextEntry(ZipEntry(path))
        zos.write(bytes)
        zos.closeEntry()
    }

    companion object {
        const val MANIFEST_FILE_NAME = "demic-manifest.json"
    }
}
