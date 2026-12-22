package io.github.gap19.demic.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import io.github.gap19.demic.core.epub.DemicPackageWriter
import io.github.gap19.demic.core.epub.EpubImporter
import io.github.gap19.demic.core.model.DemicManifest
import io.github.gap19.demic.core.pipeline.AcademicReflowEngine
import io.github.gap19.demic.pdf.AndroidPdfDocumentProbe
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

class LibraryRepository(private val context: Context) {

    private val appContext = context.applicationContext
    private val dao = DemicDatabase.getInstance(appContext).demicDao()
    private val reflowEngine = AcademicReflowEngine()
    private val packageWriter = DemicPackageWriter()
    private val epubImporter = EpubImporter()

    val libraryRootDir: File
        get() = File(appContext.filesDir, "library").apply { mkdirs() }

    fun observeArticles(): Flow<List<ArticleEntity>> = dao.observeArticles()

    fun observeAnnotations(articleId: String): Flow<List<AnnotationEntity>> = dao.observeAnnotations(articleId)

    suspend fun getArticle(id: String): ArticleEntity? = withContext(Dispatchers.IO) {
        dao.getArticle(id)
    }

    suspend fun loadManifest(article: ArticleEntity): DemicManifest = withContext(Dispatchers.IO) {
        packageWriter.readManifest(File(article.cacheDirPath))
    }

    suspend fun loadChapterHtml(article: ArticleEntity, htmlFileName: String): String = withContext(Dispatchers.IO) {
        val file = File(article.cacheDirPath, htmlFileName)
        if (file.isFile) file.readText(Charsets.UTF_8) else ""
    }

    suspend fun importFromUri(
        uri: Uri,
        onProgress: (current: Int, total: Int) -> Unit
    ): ArticleEntity = withContext(Dispatchers.IO) {
        val displayName = resolveDisplayName(uri)
        val mime = appContext.contentResolver.getType(uri).orEmpty().lowercase()
        val isEpub = mime.contains("epub") || displayName.lowercase().endsWith(".epub")

        val docId = UUID.randomUUID().toString().replace("-", "").take(16)
        val docDir = File(libraryRootDir, docId).apply { mkdirs() }
        val cacheDir = File(docDir, "cache").apply { mkdirs() }
        val ext = if (isEpub) "epub" else "pdf"
        val localSource = File(docDir, "source.$ext")

        try {
            appContext.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(localSource).use { output -> input.copyTo(output) }
            } ?: error("Cannot open selected file")

            return@withContext processLocalFile(
                docId = docId,
                localSource = localSource,
                cacheDir = cacheDir,
                docDir = docDir,
                displayName = displayName,
                isEpub = isEpub,
                onProgress = onProgress
            )
        } catch (t: Throwable) {
            docDir.deleteRecursively()
            throw t
        }
    }

    suspend fun importBuiltInSample(
        onProgress: (current: Int, total: Int) -> Unit
    ): ArticleEntity = withContext(Dispatchers.IO) {
        val docId = "sample_${UUID.randomUUID().toString().take(8)}"
        val docDir = File(libraryRootDir, docId).apply { mkdirs() }
        val cacheDir = File(docDir, "cache").apply { mkdirs() }
        val localSource = File(docDir, "source.pdf")

        try {
            appContext.assets.open("sample/demic_sample_paper.pdf").use { input ->
                FileOutputStream(localSource).use { output -> input.copyTo(output) }
            }

            return@withContext processLocalFile(
                docId = docId,
                localSource = localSource,
                cacheDir = cacheDir,
                docDir = docDir,
                displayName = "demic_sample_paper.pdf",
                isEpub = false,
                onProgress = onProgress
            )
        } catch (t: Throwable) {
            docDir.deleteRecursively()
            throw t
        }
    }

    private suspend fun processLocalFile(
        docId: String,
        localSource: File,
        cacheDir: File,
        docDir: File,
        displayName: String,
        isEpub: Boolean,
        onProgress: (current: Int, total: Int) -> Unit
    ): ArticleEntity {
        val now = System.currentTimeMillis()
        val coverThumb = File(docDir, "cover.png")

        val manifest: DemicManifest = if (isEpub) {
            onProgress(1, 2)
            localSource.inputStream().use { stream ->
                epubImporter.importToCacheDir(
                    epubStream = stream,
                    documentId = docId,
                    fallbackTitle = displayName.substringBeforeLast('.'),
                    outputDir = cacheDir
                )
            }.also { onProgress(2, 2) }
        } else {
            AndroidPdfDocumentProbe(localSource).use { probe ->
                probe.renderCoverThumbnail(coverThumb)
                reflowEngine.processToCacheDir(
                    probe = probe,
                    documentId = docId,
                    fallbackFileName = displayName,
                    outputDir = cacheDir,
                    onProgress = onProgress
                ).manifest
            }
        }

        val entity = ArticleEntity(
            id = docId,
            title = manifest.title,
            authors = manifest.authors,
            sourceFormat = manifest.sourceFormat,
            localSourcePath = localSource.absolutePath,
            cacheDirPath = cacheDir.absolutePath,
            coverThumbPath = coverThumb.takeIf { it.isFile }?.absolutePath,
            pageCount = manifest.pageCount,
            detectedColumns = manifest.detectedColumnsMode,
            language = manifest.language,
            readingStatus = ArticleEntity.STATUS_UNREAD,
            currentChapterIndex = 0,
            currentProgressRatio = 0f,
            currentAnchorId = "",
            currentPdfPage = 0,
            addedAtEpochMs = now,
            lastReadAtEpochMs = now
        )
        dao.upsertArticle(entity)
        return entity
    }

    suspend fun saveReadingPosition(
        articleId: String,
        chapterIndex: Int,
        progressRatio: Float,
        anchorId: String,
        pdfPage: Int,
        totalChapters: Int
    ) = withContext(Dispatchers.IO) {
        val overallProgress = ((chapterIndex + progressRatio.coerceIn(0f, 1f)) / totalChapters.coerceAtLeast(1)).coerceIn(0f, 1f)
        val status = when {
            overallProgress >= 0.96f -> ArticleEntity.STATUS_COMPLETED
            overallProgress > 0.02f || chapterIndex > 0 -> ArticleEntity.STATUS_READING
            else -> ArticleEntity.STATUS_UNREAD
        }
        dao.updateReadingPosition(
            id = articleId,
            chapterIndex = chapterIndex,
            progressRatio = overallProgress,
            anchorId = anchorId,
            pdfPage = pdfPage,
            status = status,
            lastReadMs = System.currentTimeMillis()
        )
    }

    suspend fun updateStatus(articleId: String, status: String) = withContext(Dispatchers.IO) {
        dao.updateStatus(articleId, status)
    }

    suspend fun deleteArticle(article: ArticleEntity) = withContext(Dispatchers.IO) {
        dao.deleteArticle(article.id)
        File(article.localSourcePath).parentFile?.deleteRecursively()
    }

    suspend fun addAnnotation(
        articleId: String,
        chapterIndex: Int,
        paragraphId: String,
        pdfPage: Int,
        selectedText: String,
        noteText: String,
        colorKey: String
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
                createdAtEpochMs = System.currentTimeMillis()
            )
        )
    }

    suspend fun deleteAnnotation(annotationId: Long) = withContext(Dispatchers.IO) {
        dao.deleteAnnotation(annotationId)
    }

    suspend fun exportNotesMarkdown(article: ArticleEntity): String = withContext(Dispatchers.IO) {
        val notes = dao.getAnnotations(article.id)
        val authorsLabel = appContext.getString(io.github.gap19.demic.R.string.markdown_authors_label)
        buildString {
            append("# ").append(article.title).append("\n\n")
            if (article.authors.isNotBlank()) {
                append("**").append(authorsLabel).append(":** ").append(article.authors).append("\n\n")
            }
            for (item in notes) {
                val pageTag = appContext.getString(io.github.gap19.demic.R.string.markdown_page_format, item.pdfPage + 1)
                append("> ").append(item.selectedText.replace("\n", " ")).append("\n")
                append("> (").append(pageTag).append(")\n\n")
                if (item.noteText.isNotBlank()) {
                    append(item.noteText).append("\n\n")
                }
            }
        }
    }

    private fun resolveDisplayName(uri: Uri): String {
        appContext.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) {
                    val name = cursor.getString(idx)
                    if (!name.isNullOrBlank()) return name
                }
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/')?.ifBlank { "document.pdf" } ?: "document.pdf"
    }
}
