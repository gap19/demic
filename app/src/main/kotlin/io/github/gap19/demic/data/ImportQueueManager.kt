package io.github.gap19.demic.data

import android.content.Context
import android.net.Uri
import androidx.annotation.MainThread
import io.github.gap19.demic.core.model.ReflowProfile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlin.coroutines.coroutineContext

/** Progress of the conversion currently running in the import queue. */
data class ImportProgressState(
    val current: Int,
    val total: Int,
    val queuePosition: Int = 1,
    val queueTotal: Int = 1,
    val currentFileName: String = ""
)

/** Summary of the conversions that failed in a finished queue batch. */
data class ImportQueueFailureReport(
    val failedCount: Int,
    val firstLabel: String,
    val firstError: Throwable,
    val batchTotal: Int
)

/**
 * Process-wide sequential conversion queue for imports and reprocessing.
 *
 * Lives outside the activity so that a long batch (for example several 80-page PDFs) keeps
 * converting across activity recreation (language change) and while the reader is open. All
 * queue mutations happen on the main thread; conversion work itself runs on background
 * dispatchers inside [LibraryRepository].
 */
class ImportQueueManager private constructor(appContext: Context) {

    private class Task(
        val fallbackLabel: String,
        val resolveLabel: (suspend () -> String)?,
        val execute: suspend (repository: LibraryRepository, onProgress: (Int, Int) -> Unit) -> ArticleEntity
    )

    private val repository = LibraryRepository(appContext)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val queue = ArrayDeque<Task>()
    private var worker: Job? = null
    private var batchProcessed = 0

    @Volatile
    private var batchTotal = 0
    private var batchAutoOpen = false

    private val _progress = MutableStateFlow<ImportProgressState?>(null)
    val progress: StateFlow<ImportProgressState?> = _progress.asStateFlow()

    private val _failure = MutableStateFlow<ImportQueueFailureReport?>(null)
    val failure: StateFlow<ImportQueueFailureReport?> = _failure.asStateFlow()

    private val _openRequest = MutableStateFlow<ArticleEntity?>(null)

    /** Set when a lone import requested by the reader finishes and should be opened. */
    val openRequest: StateFlow<ArticleEntity?> = _openRequest.asStateFlow()

    @MainThread
    fun consumeFailure() {
        _failure.value = null
    }

    @MainThread
    fun consumeOpenRequest() {
        _openRequest.value = null
    }

    @MainThread
    fun enqueueUris(uris: List<Uri>, profile: ReflowProfile, openIfSingle: Boolean) {
        val distinct = uris.distinct()
        if (distinct.isEmpty()) return
        enqueue(
            distinct.map { uri ->
                Task(
                    fallbackLabel = uri.lastPathSegment?.substringAfterLast('/').orEmpty(),
                    resolveLabel = { repository.resolveUriDisplayName(uri) },
                    execute = { repo, progress -> repo.importFromUri(uri, profile, progress) }
                )
            },
            openIfSingle = openIfSingle
        )
    }

    @MainThread
    fun enqueueSample() {
        enqueue(
            listOf(
                Task(
                    fallbackLabel = "demic_sample_paper.pdf",
                    resolveLabel = null,
                    execute = { repo, progress -> repo.importBuiltInSample(progress) }
                )
            ),
            openIfSingle = true
        )
    }

    @MainThread
    fun enqueueReprocess(article: ArticleEntity, profile: ReflowProfile) {
        enqueue(
            listOf(
                Task(
                    fallbackLabel = article.title,
                    resolveLabel = null,
                    execute = { repo, progress -> repo.reprocessArticle(article, profile, progress) }
                )
            ),
            openIfSingle = false
        )
    }

    @MainThread
    fun cancelAll() {
        queue.clear()
        worker?.cancel()
        worker = null
        resetBatch()
    }

    private fun enqueue(tasks: List<Task>, openIfSingle: Boolean) {
        if (tasks.isEmpty()) return
        if (worker?.isActive == true) {
            queue.addAll(tasks)
            batchTotal += tasks.size
            batchAutoOpen = false
            _progress.value = _progress.value?.copy(queueTotal = batchTotal)
            return
        }

        queue.clear()
        queue.addAll(tasks)
        batchProcessed = 0
        batchTotal = tasks.size
        batchAutoOpen = openIfSingle && tasks.size == 1
        _progress.value = ImportProgressState(0, 1, 1, batchTotal, tasks.first().fallbackLabel)
        worker = scope.launch { runBatch() }
    }

    private suspend fun runBatch() {
        val self = coroutineContext[Job]
        var failedCount = 0
        var firstLabel = ""
        var firstError: Throwable? = null
        try {
            while (queue.isNotEmpty()) {
                val task = queue.removeFirst()
                val position = batchProcessed + 1
                val label = try {
                    task.resolveLabel?.invoke()?.takeIf { it.isNotBlank() } ?: task.fallbackLabel
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Exception) {
                    task.fallbackLabel
                }
                _progress.value = ImportProgressState(0, 1, position, batchTotal, label)

                try {
                    val result = task.execute(repository) { cur, tot ->
                        _progress.value = ImportProgressState(cur, tot, position, batchTotal, label)
                    }
                    batchProcessed = position
                    if (batchAutoOpen && batchTotal == 1 && queue.isEmpty()) {
                        _openRequest.value = result
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: ArticleRemovedException) {
                    // The document was deleted while its reprocessing waited in the queue
                    batchProcessed = position
                } catch (e: Exception) {
                    batchProcessed = position
                    failedCount++
                    if (firstError == null) {
                        firstError = e
                        firstLabel = label
                    }
                }
            }
            val error = firstError
            if (failedCount > 0 && error != null) {
                _failure.value = ImportQueueFailureReport(failedCount, firstLabel, error, batchTotal)
            }
        } finally {
            // A cancelled batch may finish after a new batch already started; never reset someone else's state
            if (worker === self) {
                worker = null
                resetBatch()
            }
        }
    }

    private fun resetBatch() {
        batchProcessed = 0
        batchTotal = 0
        batchAutoOpen = false
        _progress.value = null
    }

    companion object {
        @Volatile
        private var instance: ImportQueueManager? = null

        fun getInstance(context: Context): ImportQueueManager =
            instance ?: synchronized(this) {
                instance ?: ImportQueueManager(context.applicationContext).also { instance = it }
            }
    }
}
