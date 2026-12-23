package io.github.gap19.demic.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import io.github.gap19.demic.R
import io.github.gap19.demic.core.epub.DemicPackageWriter
import io.github.gap19.demic.core.epub.EpubImporter
import io.github.gap19.demic.core.epub.EpubLimitExceededException
import io.github.gap19.demic.core.model.DemicManifest
import io.github.gap19.demic.core.model.ReflowProfile
import io.github.gap19.demic.core.pipeline.AcademicReflowEngine
import io.github.gap19.demic.pdf.AndroidPdfDocumentProbe
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.jsoup.Jsoup
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.coroutineContext

/** Import failure with a reason that the interface can translate for the reader. */
class ImportFailure(val reason: Reason, cause: Throwable? = null) : Exception(reason.name, cause) {
    enum class Reason { ENCRYPTED, ACCESS_DENIED, UNREADABLE, TOO_LARGE, GENERIC }
}

/** The document was removed from the library before a queued operation on it could run. */
class ArticleRemovedException(articleId: String) : Exception("Article $articleId was removed")

class LibraryRepository(context: Context) {

    private val appContext = context.applicationContext
    private val dao = DemicDatabase.getInstance(appContext).demicDao()
    private val reflowEngine = AcademicReflowEngine()
    private val packageWriter = DemicPackageWriter()
    private val epubImporter = EpubImporter()

    val libraryRootDir: File
        get() = File(appContext.filesDir, "library").apply { mkdirs() }

    fun observeArticles(): Flow<List<ArticleEntity>> = dao.observeArticles()

    fun observeAnnotations(articleId: String): Flow<List<AnnotationEntity>> = dao.observeAnnotations(articleId)

    suspend fun getArticle(id: String): ArticleEntity? = withContext(Dispatchers.IO) { dao.getArticle(id) }

    suspend fun loadManifest(article: ArticleEntity): DemicManifest = withContext(Dispatchers.IO) {
        packageWriter.readManifest(File(article.cacheDirPath))
    }

    suspend fun loadChapterHtml(article: ArticleEntity, htmlFileName: String): String = withContext(Dispatchers.IO) {
        val file = File(article.cacheDirPath, htmlFileName)
        if (file.isFile) file.readText(Charsets.UTF_8) else ""
    }

    /**
     * Lowercased text of every top-level anchored block, per chapter. Matches the block
     * segmentation used by the reader search so global hit counts stay consistent.
     */
    suspend fun loadSearchIndex(article: ArticleEntity, manifest: DemicManifest): List<List<String>> =
        withContext(Dispatchers.Default) {
            manifest.chapters.map { ch ->
                val file = File(article.cacheDirPath, ch.htmlFile)
                if (!file.isFile) return@map emptyList()
                val doc = Jsoup.parse(file.readText(Charsets.UTF_8))
                doc.select("[data-anchor]")
                    .filter { el -> el.parents().none { it.hasAttr("data-anchor") } }
                    .map { it.wholeText().lowercase(Locale.ROOT) }
            }
        }

    suspend fun importFromUri(
        uri: Uri,
        profile: ReflowProfile = ReflowProfile.AUTO,
        onProgress: (current: Int, total: Int) -> Unit
    ): ArticleEntity {
        val displayName = withContext(Dispatchers.IO) { resolveDisplayName(uri) }
        val mime = appContext.contentResolver.getType(uri).orEmpty().lowercase()
        val isEpub = mime.contains("epub") || displayName.lowercase().endsWith(".epub")

        val docId = UUID.randomUUID().toString().replace("-", "").take(16)
        val docDir = File(libraryRootDir, docId)
        return guardedImport(docDir) {
            val cacheDir = File(docDir, "cache").apply { mkdirs() }
            val localSource = File(docDir, if (isEpub) "source.epub" else "source.pdf")
            withContext(Dispatchers.IO) {
                appContext.contentResolver.openInputStream(uri)?.use { input ->
                    FileOutputStream(localSource).use { output -> input.copyTo(output) }
                } ?: throw ImportFailure(ImportFailure.Reason.UNREADABLE)
            }
            processLocalFile(docId, localSource, cacheDir, cacheDir, docDir, File(docDir, "cover.png"), null, displayName, isEpub, null, profile, onProgress).second
        }
    }

    suspend fun importBuiltInSample(onProgress: (current: Int, total: Int) -> Unit): ArticleEntity {
        val docId = "sample_${UUID.randomUUID().toString().take(8)}"
        val docDir = File(libraryRootDir, docId)
        return guardedImport(docDir) {
            val cacheDir = File(docDir, "cache").apply { mkdirs() }
            val localSource = File(docDir, "source.pdf")
            withContext(Dispatchers.IO) {
                appContext.assets.open("sample/demic_sample_paper.pdf").use { input ->
                    FileOutputStream(localSource).use { output -> input.copyTo(output) }
                }
            }
            processLocalFile(docId, localSource, cacheDir, cacheDir, docDir, File(docDir, "cover.png"), null, "demic_sample_paper.pdf", false, null, ReflowProfile.ARTICLE, onProgress).second
        }
    }

    /**
     * Rebuilds the reflow cache of an existing document into a staging directory,
     * swaps it into place only after conversion completes, and re-anchors saved
     * highlights and notes onto the new paragraphs.
     */
    suspend fun reprocessArticle(
        article: ArticleEntity,
        profile: ReflowProfile = ReflowProfile.fromKey(article.documentProfile),
        onProgress: (current: Int, total: Int) -> Unit
    ): ArticleEntity = lockFor(article.id).withLock {
        // Use the latest persisted state: reading progress may have advanced since the caller captured `article`
        val current = withContext(Dispatchers.IO) { dao.getArticle(article.id) } ?: throw ArticleRemovedException(article.id)
        reprocessLocked(current, profile, onProgress)
    }

    private suspend fun reprocessLocked(
        article: ArticleEntity,
        profile: ReflowProfile,
        onProgress: (current: Int, total: Int) -> Unit
    ): ArticleEntity {
        val source = File(article.localSourcePath)
        if (!source.isFile) throw ImportFailure(ImportFailure.Reason.UNREADABLE)
        val docDir = source.parentFile ?: throw ImportFailure(ImportFailure.Reason.UNREADABLE)
        val cacheDir = File(article.cacheDirPath)
        val stagingDir = File(docDir, "cache_staging")
        val backupDir = File(docDir, "cache_backup")
        val stagingCover = File(docDir, "cover_staging.png")
        val finalCover = File(docDir, "cover.png")

        withContext(Dispatchers.IO) {
            stagingDir.deleteRecursively()
            stagingDir.mkdirs()
            stagingCover.delete()
        }

        return try {
            val (manifest, updatedEntity) = processLocalFile(
                docId = article.id,
                localSource = source,
                workingCacheDir = stagingDir,
                finalCacheDir = cacheDir,
                docDir = docDir,
                coverDest = stagingCover,
                finalCoverPath = if (stagingCover.isFile) finalCover.absolutePath else article.coverThumbPath,
                displayName = source.name,
                isEpub = source.extension.equals("epub", true),
                existing = article,
                profile = profile,
                onProgress = onProgress,
                persistToDb = false
            )

            withContext(Dispatchers.IO + kotlinx.coroutines.NonCancellable) {
                swapCacheDirectories(stagingDir, cacheDir, backupDir)
                if (stagingCover.isFile) {
                    if (finalCover.exists()) finalCover.delete()
                    if (!stagingCover.renameTo(finalCover)) {
                        stagingCover.copyTo(finalCover, overwrite = true)
                        stagingCover.delete()
                    }
                }
                // Paragraph anchors are regenerated, so re-target the saved position by PDF page
                val pageAnchor = manifest.paragraphAnchors.firstOrNull { it.sourcePage >= article.currentPdfPage }
                    ?: manifest.paragraphAnchors.lastOrNull()
                val finalEntity = updatedEntity.copy(
                    coverThumbPath = finalCover.takeIf { it.isFile }?.absolutePath,
                    currentChapterIndex = pageAnchor?.chapterIndex ?: updatedEntity.currentChapterIndex,
                    currentAnchorId = pageAnchor?.anchorId ?: "",
                    currentCharOffset = 0
                )
                dao.upsertArticle(finalEntity)
                reanchorAnnotations(article.id, cacheDir, manifest)
                finalEntity
            }
        } catch (t: Throwable) {
            withContext(Dispatchers.IO + kotlinx.coroutines.NonCancellable) {
                stagingDir.deleteRecursively()
                stagingCover.delete()
                if (!cacheDir.exists() && backupDir.exists()) {
                    backupDir.renameTo(cacheDir)
                }
            }
            throw mapFailure(t)
        }
    }

    private fun swapCacheDirectories(stagingDir: File, cacheDir: File, backupDir: File) {
        if (backupDir.exists()) backupDir.deleteRecursively()
        val hadExisting = cacheDir.exists()
        if (hadExisting && !cacheDir.renameTo(backupDir)) {
            cacheDir.copyRecursively(backupDir, overwrite = true)
            cacheDir.deleteRecursively()
        }
        if (!stagingDir.renameTo(cacheDir)) {
            try {
                cacheDir.mkdirs()
                stagingDir.copyRecursively(cacheDir, overwrite = true)
                stagingDir.deleteRecursively()
            } catch (t: Throwable) {
                cacheDir.deleteRecursively()
                if (hadExisting && backupDir.exists()) backupDir.renameTo(cacheDir)
                throw t
            }
        }
        if (backupDir.exists()) backupDir.deleteRecursively()
    }

    private data class AnchoredBlockText(
        val chapterIndex: Int,
        val anchorId: String,
        val pdfPage: Int,
        val rawText: String,
        val normalizedText: String,
        val normToRaw: IntArray
    )

    private suspend fun reanchorAnnotations(
        articleId: String,
        cacheDir: File,
        manifest: DemicManifest
    ) {
        val existingNotes = dao.getAnnotations(articleId)
        if (existingNotes.isEmpty()) return

        val blocks = withContext(Dispatchers.Default) {
            val collected = ArrayList<AnchoredBlockText>()
            for (ch in manifest.chapters) {
                val file = File(cacheDir, ch.htmlFile)
                if (!file.isFile) continue
                val doc = Jsoup.parse(file.readText(Charsets.UTF_8))
                val topBlocks = doc.select("[data-anchor]")
                    .filter { el -> el.parents().none { it.hasAttr("data-anchor") } }
                for (el in topBlocks) {
                    val anchorId = el.attr("data-anchor")
                    if (anchorId.isEmpty()) continue
                    val pdfPage = el.attr("data-pdf-page").toIntOrNull() ?: ch.startPdfPage
                    val raw = el.wholeText()
                    if (raw.isEmpty()) continue
                    val (norm, map) = normalizeWithRawMap(raw)
                    collected.add(AnchoredBlockText(ch.index, anchorId, pdfPage, raw, norm, map))
                }
            }
            collected
        }
        if (blocks.isEmpty()) return

        for (ann in existingNotes) {
            val query = ann.selectedText
            if (query.isBlank()) continue
            val normQuery = collapseWhitespace(query)

            val candidateGroups = sequenceOf(
                blocks.filter { it.pdfPage == ann.pdfPage },
                blocks.filter { kotlin.math.abs(it.pdfPage - ann.pdfPage) == 1 },
                blocks
            )
            var matched: Triple<AnchoredBlockText, Int, Int>? = null
            for (group in candidateGroups) {
                for (blk in group) {
                    val exact = blk.rawText.indexOf(query)
                    if (exact >= 0) {
                        matched = Triple(blk, exact, exact + query.length)
                        break
                    }
                    if (normQuery.isNotEmpty()) {
                        val nIdx = blk.normalizedText.indexOf(normQuery)
                        if (nIdx >= 0) {
                            val rawStart = blk.normToRaw[nIdx]
                            val rawEnd = blk.normToRaw[nIdx + normQuery.length - 1] + 1
                            matched = Triple(blk, rawStart, rawEnd)
                            break
                        }
                    }
                }
                if (matched != null) break
            }
            if (matched != null) {
                val (blk, newStart, newEnd) = matched
                if (blk.chapterIndex != ann.chapterIndex ||
                    blk.anchorId != ann.paragraphId ||
                    blk.pdfPage != ann.pdfPage ||
                    newStart != ann.startOffset ||
                    newEnd != ann.endOffset
                ) {
                    dao.insertAnnotation(
                        ann.copy(
                            chapterIndex = blk.chapterIndex,
                            paragraphId = blk.anchorId,
                            pdfPage = blk.pdfPage,
                            startOffset = newStart,
                            endOffset = newEnd
                        )
                    )
                }
            }
        }
    }

    private fun normalizeWithRawMap(raw: String): Pair<String, IntArray> {
        val sb = StringBuilder(raw.length)
        val map = IntArray(raw.length)
        var outLen = 0
        var lastWasSpace = true
        for (i in raw.indices) {
            val ch = raw[i]
            if (ch.isWhitespace()) {
                if (!lastWasSpace) {
                    sb.append(' ')
                    map[outLen++] = i
                    lastWasSpace = true
                }
            } else {
                sb.append(ch)
                map[outLen++] = i
                lastWasSpace = false
            }
        }
        if (outLen > 0 && sb[outLen - 1] == ' ') {
            outLen--
            sb.setLength(outLen)
        }
        return sb.toString() to map.copyOf(outLen)
    }

    private fun collapseWhitespace(text: String): String =
        text.trim().replace(Regex("\\s+"), " ")

    private suspend fun guardedImport(docDir: File, block: suspend () -> ArticleEntity): ArticleEntity {
        docDir.mkdirs()
        return try {
            block()
        } catch (t: Throwable) {
            withContext(Dispatchers.IO + kotlinx.coroutines.NonCancellable) { docDir.deleteRecursively() }
            throw mapFailure(t)
        }
    }

    private fun mapFailure(t: Throwable): Throwable = when (t) {
        is CancellationException -> t
        is ImportFailure -> t
        is ArticleRemovedException -> t
        is InvalidPasswordException -> ImportFailure(ImportFailure.Reason.ENCRYPTED, t)
        is SecurityException -> ImportFailure(ImportFailure.Reason.ACCESS_DENIED, t)
        is EpubLimitExceededException -> ImportFailure(ImportFailure.Reason.TOO_LARGE, t)
        is IOException, is IllegalArgumentException, is IllegalStateException -> ImportFailure(ImportFailure.Reason.UNREADABLE, t)
        is OutOfMemoryError -> ImportFailure(ImportFailure.Reason.TOO_LARGE, t)
        else -> ImportFailure(ImportFailure.Reason.GENERIC, t)
    }

    private suspend fun processLocalFile(
        docId: String,
        localSource: File,
        workingCacheDir: File,
        finalCacheDir: File,
        docDir: File,
        coverDest: File,
        finalCoverPath: String?,
        displayName: String,
        isEpub: Boolean,
        existing: ArticleEntity?,
        profile: ReflowProfile,
        onProgress: (current: Int, total: Int) -> Unit,
        persistToDb: Boolean = true
    ): Pair<DemicManifest, ArticleEntity> {
        val job = coroutineContext[Job]
        val cancellableProgress: (Int, Int) -> Unit = { cur, tot ->
            if (job != null && !job.isActive) throw CancellationException("Import cancelled")
            onProgress(cur, tot)
        }

        val manifest: DemicManifest = withContext(Dispatchers.Default) {
            if (isEpub) {
                cancellableProgress(1, 2)
                val m = localSource.inputStream().use { stream ->
                    epubImporter.importToCacheDir(stream, docId, displayName.substringBeforeLast('.'), workingCacheDir)
                }
                m.coverImageFile?.let { writeScaledCover(File(workingCacheDir, it), coverDest) }
                cancellableProgress(2, 2)
                m
            } else {
                AndroidPdfDocumentProbe(localSource).use { probe ->
                    probe.renderCoverThumbnail(coverDest)
                    reflowEngine.processToCacheDir(
                        probe = probe,
                        documentId = docId,
                        fallbackFileName = displayName,
                        outputDir = workingCacheDir,
                        profile = profile,
                        onProgress = cancellableProgress
                    ).manifest
                }
            }
        }

        val now = System.currentTimeMillis()
        val maxChapter = (manifest.chapters.size - 1).coerceAtLeast(0)
        val maxPage = (manifest.pageCount - 1).coerceAtLeast(0)
        val entity = ArticleEntity(
            id = docId,
            title = manifest.title,
            authors = manifest.authors,
            sourceFormat = manifest.sourceFormat,
            localSourcePath = localSource.absolutePath,
            cacheDirPath = finalCacheDir.absolutePath,
            coverThumbPath = finalCoverPath ?: coverDest.takeIf { it.isFile }?.absolutePath,
            pageCount = manifest.pageCount,
            detectedColumns = manifest.detectedColumnsMode,
            language = manifest.language,
            readingStatus = existing?.readingStatus ?: ArticleEntity.STATUS_UNREAD,
            currentChapterIndex = (existing?.currentChapterIndex ?: 0).coerceIn(0, maxChapter),
            currentProgressRatio = (existing?.currentProgressRatio ?: 0f).coerceIn(0f, 1f),
            currentAnchorId = existing?.currentAnchorId ?: "",
            currentPdfPage = (existing?.currentPdfPage ?: 0).coerceIn(0, maxPage),
            addedAtEpochMs = existing?.addedAtEpochMs ?: now,
            lastReadAtEpochMs = existing?.lastReadAtEpochMs ?: now,
            currentCharOffset = (existing?.currentCharOffset ?: 0).coerceAtLeast(0),
            documentProfile = manifest.documentProfile
        )
        if (persistToDb) {
            withContext(Dispatchers.IO) {
                dao.upsertArticle(entity)
            }
        }
        return manifest to entity
    }

    private fun writeScaledCover(source: File, destination: File, targetWidth: Int = 260) {
        if (!source.isFile) return
        try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(source.absolutePath, bounds)
            if (bounds.outWidth <= 0) return
            var sample = 1
            while (bounds.outWidth / (sample * 2) >= targetWidth) sample *= 2
            val bmp = BitmapFactory.decodeFile(source.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return
            FileOutputStream(destination).use { bmp.compress(Bitmap.CompressFormat.PNG, 90, it) }
            bmp.recycle()
        } catch (_: Exception) {
            // A missing cover is purely cosmetic
        }
    }

    suspend fun saveReadingPosition(
        articleId: String,
        chapterIndex: Int,
        progressRatio: Float,
        anchorId: String,
        charOffset: Int,
        pdfPage: Int,
        totalChapters: Int
    ) = withContext(Dispatchers.IO) {
        val current = dao.getArticle(articleId) ?: return@withContext
        val overallProgress = ((chapterIndex + progressRatio.coerceIn(0f, 1f)) / totalChapters.coerceAtLeast(1)).coerceIn(0f, 1f)
        val computed = when {
            overallProgress >= 0.96f -> ArticleEntity.STATUS_COMPLETED
            overallProgress > 0.02f || chapterIndex > 0 -> ArticleEntity.STATUS_READING
            else -> ArticleEntity.STATUS_UNREAD
        }
        dao.updateReadingPosition(
            id = articleId,
            chapterIndex = chapterIndex,
            progressRatio = overallProgress,
            anchorId = anchorId,
            charOffset = charOffset.coerceAtLeast(0),
            pdfPage = pdfPage,
            status = ArticleEntity.promote(current.readingStatus, computed),
            lastReadMs = System.currentTimeMillis()
        )
    }

    suspend fun updateStatus(articleId: String, status: String) = withContext(Dispatchers.IO) {
        dao.updateStatus(articleId, status)
    }

    suspend fun deleteArticle(article: ArticleEntity) = deleteArticles(listOf(article))

    suspend fun deleteArticles(articles: List<ArticleEntity>) {
        if (articles.isEmpty()) return
        for (article in articles.distinctBy { it.id }) {
            // Waits for an in-flight reprocess of the same document so it cannot resurrect the row afterwards
            lockFor(article.id).withLock {
                withContext(Dispatchers.IO + kotlinx.coroutines.NonCancellable) {
                    dao.deleteArticle(article.id)
                    File(article.localSourcePath).parentFile?.deleteRecursively()
                }
            }
        }
    }

    suspend fun resolveUriDisplayName(uri: Uri): String = withContext(Dispatchers.IO) {
        resolveDisplayName(uri)
    }

    private companion object {
        /** Process-wide: the reader, the library queue and deletions may use different repository instances. */
        private val articleLocks = ConcurrentHashMap<String, Mutex>()

        fun lockFor(articleId: String): Mutex = articleLocks.getOrPut(articleId) { Mutex() }
    }

    suspend fun addAnnotation(
        articleId: String,
        chapterIndex: Int,
        paragraphId: String,
        pdfPage: Int,
        selectedText: String,
        noteText: String,
        colorKey: String,
        startOffset: Int,
        endOffset: Int
    ): Long = withContext(Dispatchers.IO) {
        dao.insertAnnotation(
            AnnotationEntity(
                articleId = articleId,
                chapterIndex = chapterIndex,
                paragraphId = paragraphId,
                pdfPage = pdfPage,
                selectedText = selectedText.trim(),
                noteText = noteText.trim(),
                colorKey = colorKey,
                createdAtEpochMs = System.currentTimeMillis(),
                startOffset = startOffset,
                endOffset = endOffset
            )
        )
    }

    suspend fun deleteAnnotation(annotationId: Long) = withContext(Dispatchers.IO) {
        dao.deleteAnnotation(annotationId)
    }

    suspend fun exportNotesMarkdown(article: ArticleEntity): String = withContext(Dispatchers.IO) {
        val notes = dao.getAnnotations(article.id)
        val authorsLabel = appContext.getString(R.string.markdown_authors_label)
        buildString {
            append("# ").append(article.title).append("\n\n")
            if (article.authors.isNotBlank()) {
                append("**").append(authorsLabel).append(":** ").append(article.authors).append("\n\n")
            }
            for (item in notes) {
                val pageTag = appContext.getString(R.string.markdown_page_format, item.pdfPage + 1)
                append("> ").append(item.selectedText.replace("\n", " ")).append("\n")
                append("> (").append(pageTag).append(")\n\n")
                if (item.noteText.isNotBlank()) append(item.noteText).append("\n\n")
            }
        }
    }

    private fun resolveDisplayName(uri: Uri): String {
        try {
            appContext.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) {
                        val name = cursor.getString(idx)
                        if (!name.isNullOrBlank()) return name
                    }
                }
            }
        } catch (_: Exception) {
            // Some providers do not expose OpenableColumns
        }
        return uri.lastPathSegment?.substringAfterLast('/')?.ifBlank { "document.pdf" } ?: "document.pdf"
    }
}
