package io.github.gap19.demic.core.epub

import io.github.gap19.demic.core.model.ChapterMeta
import io.github.gap19.demic.core.model.DemicManifest
import io.github.gap19.demic.core.model.ParagraphAnchor
import io.github.gap19.demic.core.model.TocEntry
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.zip.ZipInputStream

/** Raised when an EPUB archive exceeds the safety limits for local extraction. */
class EpubLimitExceededException(message: String) : IOException(message)

class EpubImporter(
    private val maxEntries: Int = 5_000,
    private val maxTotalBytes: Long = 300L * 1024 * 1024,
    private val maxEntryBytes: Long = 100L * 1024 * 1024
) {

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
        try {
            extractSafely(epubStream, rawDir)
            val embeddedDemicManifest = File(rawDir, "OEBPS/${DemicPackageWriter.MANIFEST_FILE_NAME}")
            return if (embeddedDemicManifest.isFile) {
                importDemicPackage(embeddedDemicManifest, documentId, outputDir)
            } else {
                importStandardEpub(rawDir, documentId, fallbackTitle, outputDir)
            }
        } finally {
            rawDir.deleteRecursively()
        }
    }

    private fun extractSafely(epubStream: InputStream, rawDir: File) {
        val rootPath = rawDir.canonicalPath + File.separator
        var entries = 0
        var totalBytes = 0L
        val buffer = ByteArray(64 * 1024)
        ZipInputStream(epubStream).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                entries++
                if (entries > maxEntries) throw EpubLimitExceededException("Too many entries")
                if (!entry.isDirectory) {
                    val dest = File(rawDir, entry.name)
                    if (!dest.canonicalPath.startsWith(rootPath)) {
                        zis.closeEntry()
                        entry = zis.nextEntry
                        continue
                    }
                    dest.parentFile?.mkdirs()
                    var entryBytes = 0L
                    dest.outputStream().use { out ->
                        while (true) {
                            val read = zis.read(buffer)
                            if (read < 0) break
                            entryBytes += read
                            totalBytes += read
                            if (entryBytes > maxEntryBytes || totalBytes > maxTotalBytes) {
                                throw EpubLimitExceededException("Archive exceeds size limits")
                            }
                            out.write(buffer, 0, read)
                        }
                    }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
    }

    private fun importDemicPackage(embeddedManifest: File, documentId: String, outputDir: File): DemicManifest {
        val existing = json.decodeFromString<DemicManifest>(embeddedManifest.readText(Charsets.UTF_8))
        val oebps = embeddedManifest.parentFile
        val assetsOut = File(outputDir, "assets").apply { mkdirs() }
        File(oebps, "assets").takeIf { it.isDirectory }?.listFiles()?.forEach { f ->
            if (f.isFile) f.copyTo(File(assetsOut, f.name), overwrite = true)
        }
        for (ch in existing.chapters) {
            val xhtml = File(oebps, "chapter_${ch.index}.xhtml")
            val bodyHtml = if (xhtml.isFile) {
                val doc = Jsoup.parse(xhtml.readText(Charsets.UTF_8))
                sanitize(doc)
                doc.body().html()
            } else ""
            File(outputDir, safeFileName(ch.htmlFile, "chapter_${ch.index}.html")).writeText(bodyHtml, Charsets.UTF_8)
        }
        val updated = existing.copy(
            documentId = documentId,
            sourceFormat = "demic-epub",
            chapters = existing.chapters.map { it.copy(htmlFile = safeFileName(it.htmlFile, "chapter_${it.index}.html")) },
            coverImageFile = null
        )
        File(outputDir, DemicPackageWriter.MANIFEST_FILE_NAME).writeText(json.encodeToString(updated), Charsets.UTF_8)
        return updated
    }

    private fun importStandardEpub(rawDir: File, documentId: String, fallbackTitle: String, outputDir: File): DemicManifest {
        val rootPath = rawDir.canonicalPath + File.separator
        val containerFile = File(rawDir, "META-INF/container.xml")
        val opfRelPath = if (containerFile.isFile) {
            Jsoup.parse(containerFile.readText(Charsets.UTF_8), "", Parser.xmlParser()).selectFirst("rootfile")?.attr("full-path")
        } else null

        val opfFile = opfRelPath?.let { File(rawDir, it) }?.takeIf { it.isFile && it.canonicalPath.startsWith(rootPath) }
            ?: rawDir.walkTopDown().firstOrNull { it.extension.equals("opf", true) }
        val opfDir = opfFile?.parentFile ?: rawDir

        var title = fallbackTitle
        var authors = ""
        var language = "en"
        var coverSource: File? = null
        val spineFiles = mutableListOf<File>()

        if (opfFile != null && opfFile.isFile) {
            val opfDoc = Jsoup.parse(opfFile.readText(Charsets.UTF_8), "", Parser.xmlParser())
            opfDoc.selectFirst("dc|title, title")?.text()?.trim()?.takeIf { it.isNotBlank() }?.let { title = it }
            opfDoc.select("dc|creator, creator").mapNotNull { it.text().trim().takeIf(String::isNotBlank) }
                .joinToString(", ").takeIf { it.isNotBlank() }?.let { authors = it }
            opfDoc.selectFirst("dc|language, language")?.text()?.trim()?.takeIf { it.isNotBlank() }?.let {
                val lowLang = it.lowercase()
                language = when {
                    lowLang.startsWith("pt") -> "pt-BR"
                    lowLang.startsWith("es") -> "es"
                    else -> "en"
                }
            }

            val idToHref = mutableMapOf<String, String>()
            for (item in opfDoc.select("manifest > item")) {
                val id = item.attr("id")
                val href = item.attr("href")
                if (id.isNotBlank() && href.isNotBlank()) idToHref[id] = href
            }

            // EPUB 3 cover-image property or EPUB 2 <meta name="cover">
            val coverHref = opfDoc.select("manifest > item").firstOrNull { it.attr("properties").split(' ').contains("cover-image") }?.attr("href")
                ?: opfDoc.selectFirst("meta[name=cover]")?.attr("content")?.let { idToHref[it] }
            coverSource = coverHref?.let { File(opfDir, decodeHref(it)) }
                ?.takeIf { it.isFile && it.canonicalPath.startsWith(rootPath) }

            for (itemref in opfDoc.select("spine > itemref")) {
                val href = idToHref[itemref.attr("idref")] ?: continue
                val file = File(opfDir, decodeHref(href))
                if (file.isFile && file.canonicalPath.startsWith(rootPath)) spineFiles.add(file)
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
            sanitize(doc)

            for (img in doc.select("img[src]")) {
                val src = decodeHref(img.attr("src").substringBefore('#').substringBefore('?'))
                val resolved = File(htmlFile.parentFile, src)
                if (resolved.isFile && resolved.canonicalPath.startsWith(rootPath)) {
                    imgCounter++
                    val outName = "epub_img_${imgCounter}.${resolved.extension.ifBlank { "png" }.lowercase()}"
                    resolved.copyTo(File(assetsDir, outName), overwrite = true)
                    img.attr("src", "assets/$outName")
                    img.attr("data-zoom-src", "assets/$outName")
                    img.addClass("figure-img")
                } else {
                    img.remove()
                }
            }

            val chTitle = doc.selectFirst("h1, h2, title")?.text()?.trim()?.takeIf { it.isNotBlank() }
                ?: "$title (${idx + 1})"

            var pIdx = 0
            fun tagAnchor(el: Element) {
                pIdx++
                val anchorId = "ep_${idx}_$pIdx"
                el.attr("id", anchorId)
                el.attr("data-anchor", anchorId)
                el.attr("data-pdf-page", idx.toString())
                anchors.add(ParagraphAnchor(anchorId, idx, idx))
                if (el.tagName() in setOf("h1", "h2", "h3")) {
                    val level = el.tagName().substring(1).toIntOrNull() ?: 1
                    val headingText = el.text().trim()
                    if (headingText.isNotEmpty()) {
                        toc.add(TocEntry("toc_${toc.size + 1}", headingText, level, idx, anchorId, idx))
                    }
                }
            }
            for (el in doc.body().select("h1, h2, h3, h4, p")) {
                if (el.parents().none { it.hasAttr("data-anchor") }) tagAnchor(el)
            }
            for (el in doc.body().select("li, blockquote")) {
                if (el.parents().none { it.hasAttr("data-anchor") } && el.selectFirst("[data-anchor]") == null) {
                    tagAnchor(el)
                }
            }
            if (pIdx == 0) {
                for (el in doc.body().select("div")) {
                    if (el.parents().none { it.hasAttr("data-anchor") } &&
                        el.select("div").size <= 1 &&
                        el.text().isNotBlank()
                    ) {
                        tagAnchor(el)
                    }
                }
            }
            if (pIdx == 0 && doc.body().text().isNotBlank()) {
                val anchorId = "ep_${idx}_1"
                anchors.add(ParagraphAnchor(anchorId, idx, idx))
                doc.body().html("<div id=\"$anchorId\" data-anchor=\"$anchorId\" data-pdf-page=\"$idx\">${doc.body().html()}</div>")
            }

            val frag = "<article class=\"demic-chapter\" lang=\"$language\" data-chapter=\"$idx\">\n${doc.body().html()}\n</article>"
            val outHtmlName = "chapter_$idx.html"
            File(outputDir, outHtmlName).writeText(frag, Charsets.UTF_8)

            val words = doc.body().text().trim().split(Regex("\\s+")).count { it.isNotBlank() }
            chapters.add(ChapterMeta(idx, "ch_$idx", chTitle, outHtmlName, idx, idx, words))
        }

        var coverName: String? = null
        coverSource?.let { src ->
            val ext = src.extension.lowercase()
            if (ext in setOf("jpg", "jpeg", "png", "webp", "gif")) {
                coverName = "cover_source.$ext"
                src.copyTo(File(outputDir, coverName!!), overwrite = true)
            }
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
            paragraphAnchors = anchors,
            coverImageFile = coverName
        )
        File(outputDir, DemicPackageWriter.MANIFEST_FILE_NAME).writeText(json.encodeToString(manifest), Charsets.UTF_8)
        return manifest
    }

    private fun decodeHref(href: String): String = try {
        java.net.URLDecoder.decode(href.replace("+", "%2B"), "UTF-8")
    } catch (_: Exception) {
        href
    }

    private fun safeFileName(name: String, fallback: String): String {
        val trimmed = name.substringAfterLast('/').substringAfterLast('\\')
        return if (trimmed.matches(Regex("^[A-Za-z0-9_.-]{1,80}$")) && !trimmed.startsWith(".")) trimmed else fallback
    }

    companion object {
        private val BLOCKED_TAGS = listOf(
            "script", "style", "link", "meta", "base", "iframe", "frame", "frameset", "object", "embed",
            "applet", "form", "input", "textarea", "select", "option", "audio", "video", "source", "track",
            "canvas", "noscript", "template", "portal"
        )

        /** Removes active content so EPUB markup cannot execute code inside the reader WebView. */
        fun sanitize(doc: Document) {
            doc.select(BLOCKED_TAGS.joinToString(", ")).remove()
            doc.select("svg script, svg foreignObject").remove()
            for (el: Element in doc.getAllElements()) {
                val toRemove = el.attributes().asList().filter { attr ->
                    val key = attr.key.lowercase()
                    val value = attr.value.trim().lowercase()
                    key.startsWith("on") ||
                        key == "srcdoc" ||
                        key == "formaction" ||
                        ((key == "href" || key == "src" || key.endsWith(":href") || key == "action") &&
                            (value.startsWith("javascript:") || value.startsWith("vbscript:") || value.startsWith("data:text")))
                }.map { it.key }
                toRemove.forEach { el.removeAttr(it) }
            }
        }
    }
}
