package io.github.gap19.demic.core.epub

import io.github.gap19.demic.core.model.ChapterMeta
import io.github.gap19.demic.core.model.DemicManifest
import io.github.gap19.demic.core.model.ParagraphAnchor
import io.github.gap19.demic.core.model.TocEntry
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.jsoup.Jsoup
import org.jsoup.parser.Parser
import java.io.File
import java.io.InputStream
import java.util.zip.ZipInputStream

class EpubImporter {

    private val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
    }

    fun importToCacheDir(
        epubStream: InputStream,
        documentId: String,
        fallbackTitle: String,
        outputDir: File
    ): DemicManifest {
        outputDir.mkdirs()
        val rawDir = File(outputDir, "_epub_extract").apply { mkdirs() }

        ZipInputStream(epubStream).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                if (!entry.isDirectory) {
                    val dest = File(rawDir, entry.name)
                    if (dest.canonicalPath.startsWith(rawDir.canonicalPath)) {
                        dest.parentFile?.mkdirs()
                        dest.outputStream().use { out -> zis.copyTo(out) }
                    }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }

        // If this is already a .demic.epub package, reuse its rich manifest directly
        val embeddedDemicManifest = File(rawDir, "OEBPS/${DemicPackageWriter.MANIFEST_FILE_NAME}")
        if (embeddedDemicManifest.isFile) {
            val existing = json.decodeFromString<DemicManifest>(embeddedDemicManifest.readText(Charsets.UTF_8))
            val oebps = embeddedDemicManifest.parentFile
            val assetsOut = File(outputDir, "assets").apply { mkdirs() }
            File(oebps, "assets").takeIf { it.isDirectory }?.listFiles()?.forEach { f ->
                if (f.isFile) f.copyTo(File(assetsOut, f.name), overwrite = true)
            }
            for (ch in existing.chapters) {
                val xhtml = File(oebps, "chapter_${ch.index}.xhtml")
                val bodyHtml = if (xhtml.isFile) {
                    Jsoup.parse(xhtml.readText(Charsets.UTF_8)).body().html()
                } else ""
                File(outputDir, ch.htmlFile).writeText(bodyHtml, Charsets.UTF_8)
            }
            val updated = existing.copy(documentId = documentId, sourceFormat = "demic-epub")
            File(outputDir, DemicPackageWriter.MANIFEST_FILE_NAME).writeText(json.encodeToString(updated), Charsets.UTF_8)
            rawDir.deleteRecursively()
            return updated
        }

        // Standard EPUB 2 / EPUB 3 import
        val containerFile = File(rawDir, "META-INF/container.xml")
        val opfRelPath = if (containerFile.isFile) {
            val doc = Jsoup.parse(containerFile.readText(Charsets.UTF_8), "", Parser.xmlParser())
            doc.selectFirst("rootfile")?.attr("full-path")
        } else null

        val opfFile = opfRelPath?.let { File(rawDir, it) } ?: rawDir.walkTopDown().firstOrNull { it.extension.equals("opf", true) }
        val opfDir = opfFile?.parentFile ?: rawDir

        var title = fallbackTitle
        var authors = ""
        var language = "en"
        val spineFiles = mutableListOf<File>()

        if (opfFile != null && opfFile.isFile) {
            val opfDoc = Jsoup.parse(opfFile.readText(Charsets.UTF_8), "", Parser.xmlParser())
            opfDoc.selectFirst("dc|title, title")?.text()?.trim()?.takeIf { it.isNotBlank() }?.let { title = it }
            opfDoc.select("dc|creator, creator").mapNotNull { it.text().trim().takeIf(String::isNotBlank) }
                .joinToString(", ").takeIf { it.isNotBlank() }?.let { authors = it }
            opfDoc.selectFirst("dc|language, language")?.text()?.trim()?.takeIf { it.isNotBlank() }?.let {
                language = if (it.lowercase().startsWith("pt")) "pt-BR" else "en"
            }

            val idToHref = mutableMapOf<String, String>()
            for (item in opfDoc.select("manifest > item")) {
                val id = item.attr("id")
                val href = item.attr("href")
                if (id.isNotBlank() && href.isNotBlank()) idToHref[id] = href
            }
            for (itemref in opfDoc.select("spine > itemref")) {
                val href = idToHref[itemref.attr("idref")] ?: continue
                val file = File(opfDir, href)
                if (file.isFile) spineFiles.add(file)
            }
        }

        if (spineFiles.isEmpty()) {
            spineFiles.addAll(
                rawDir.walkTopDown()
                    .filter { it.isFile && (it.extension.equals("xhtml", true) || it.extension.equals("html", true)) }
                    .sortedBy { it.path }
                    .toList()
            )
        }

        val assetsDir = File(outputDir, "assets").apply { mkdirs() }
        val chapters = mutableListOf<ChapterMeta>()
        val toc = mutableListOf<TocEntry>()
        val anchors = mutableListOf<ParagraphAnchor>()
        var imgCounter = 0

        spineFiles.forEachIndexed { idx, htmlFile ->
            val doc = Jsoup.parse(htmlFile.readText(Charsets.UTF_8))
            doc.select("script, style, link").remove()

            // Relocate local images into cache assets/
            for (img in doc.select("img[src]")) {
                val src = img.attr("src").substringBefore('#').substringBefore('?')
                val resolved = File(htmlFile.parentFile, src)
                if (resolved.isFile && resolved.canonicalPath.startsWith(rawDir.canonicalPath)) {
                    imgCounter++
                    val outName = "epub_img_${imgCounter}.${resolved.extension.ifBlank { "png" }}"
                    resolved.copyTo(File(assetsDir, outName), overwrite = true)
                    img.attr("src", "assets/$outName")
                    img.attr("data-zoom-src", "assets/$outName")
                    img.addClass("figure-img")
                }
            }

            val chTitle = doc.selectFirst("h1, h2, title")?.text()?.trim()?.takeIf { it.isNotBlank() }
                ?: "${title} (${idx + 1})"

            var pIdx = 0
            for (el in doc.body().select("h1, h2, h3, p")) {
                pIdx++
                val anchorId = "ep_${idx}_$pIdx"
                el.attr("id", anchorId)
                el.attr("data-anchor", anchorId)
                el.attr("data-pdf-page", idx.toString())
                anchors.add(ParagraphAnchor(anchorId, idx, idx))
                if (el.tagName() in setOf("h1", "h2", "h3")) {
                    val level = el.tagName().substring(1).toIntOrNull() ?: 1
                    toc.add(TocEntry("toc_${toc.size + 1}", el.text().trim(), level, idx, anchorId, idx))
                }
            }

            val frag = "<article class=\"demic-chapter\" lang=\"$language\" data-chapter=\"$idx\">\n${doc.body().html()}\n</article>"
            val outHtmlName = "chapter_$idx.html"
            File(outputDir, outHtmlName).writeText(frag, Charsets.UTF_8)

            val words = doc.body().text().trim().split(Regex("\\s+")).count { it.isNotBlank() }
            chapters.add(
                ChapterMeta(
                    index = idx,
                    id = "ch_$idx",
                    title = chTitle,
                    htmlFile = outHtmlName,
                    startPdfPage = idx,
                    endPdfPage = idx,
                    wordCount = words
                )
            )
        }

        val manifest = DemicManifest(
            documentId = documentId,
            title = title,
            authors = authors,
            language = language,
            pageCount = chapters.size.coerceAtLeast(1),
            detectedColumnsMode = 1,
            sourceFormat = "epub",
            chapters = chapters,
            toc = toc,
            figures = emptyList(),
            tables = emptyList(),
            references = emptyMap(),
            paragraphAnchors = anchors
        )

        File(outputDir, DemicPackageWriter.MANIFEST_FILE_NAME).writeText(json.encodeToString(manifest), Charsets.UTF_8)
        rawDir.deleteRecursively()
        return manifest
    }
}
