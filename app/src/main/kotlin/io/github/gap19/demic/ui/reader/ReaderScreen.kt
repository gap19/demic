package io.github.gap19.demic.ui.reader

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import android.os.Build
import android.view.ActionMode
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.FormatSize
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.toArgb
import androidx.webkit.WebViewAssetLoader
import io.github.gap19.demic.R
import io.github.gap19.demic.core.dictionary.DictionaryLanguage
import io.github.gap19.demic.core.dictionary.DictionaryLookupResult
import io.github.gap19.demic.ui.theme.blendedPaperSurfaceArgb
import io.github.gap19.demic.core.model.DemicManifest
import io.github.gap19.demic.core.model.ReferenceEntry
import io.github.gap19.demic.core.model.ReflowProfile
import io.github.gap19.demic.data.AnnotationEntity
import io.github.gap19.demic.data.ArticleEntity
import io.github.gap19.demic.data.LibraryRepository
import io.github.gap19.demic.data.PaperTheme
import io.github.gap19.demic.data.ReaderFontFamily
import io.github.gap19.demic.data.ReaderPreferences
import io.github.gap19.demic.data.ReadingFlowMode
import io.github.gap19.demic.dictionary.AndroidDictionaryRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale
import kotlin.math.roundToInt

private data class PassageSelectionRequest(
    val anchorId: String,
    val pdfPage: Int,
    val text: String,
    val startOffset: Int,
    val endOffset: Int
)

private data class ZoomAssetRequest(
    val relPath: String,
    val caption: String
)

private sealed class ManifestState {
    data object Loading : ManifestState()
    data class Ready(val manifest: DemicManifest) : ManifestState()
    data object Failed : ManifestState()
}

private const val ASSET_ORIGIN = "https://appassets.androidplatform.net"

/** Documents whose automatic cache upgrade failed in this process; they keep their previous conversion. */
private val failedConversionUpgrades: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

@OptIn(ExperimentalMaterial3Api::class)
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun ReaderScreen(
    article: ArticleEntity,
    repository: LibraryRepository,
    preferences: ReaderPreferences,
    volumePageTurnEvents: SharedFlow<Int>,
    onUpdatePreferences: ((ReaderPreferences) -> ReaderPreferences) -> Unit,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var manifestState by remember(article.id) { mutableStateOf<ManifestState>(ManifestState.Loading) }
    var manifestReloadKey by remember(article.id) { mutableIntStateOf(0) }
    var reprocessing by remember(article.id) { mutableStateOf(false) }
    var conversionProgress by remember(article.id) { mutableStateOf<Float?>(null) }
    val manifest = (manifestState as? ManifestState.Ready)?.manifest
    // Long-lived callbacks (JavaScript bridge, volume key collector) must read the latest values,
    // not the ones captured during the first composition.
    val latestManifest by rememberUpdatedState(manifest)
    val latestPreferences by rememberUpdatedState(preferences)

    var currentChapterIndex by remember(article.id) { mutableIntStateOf(article.currentChapterIndex.coerceAtLeast(0)) }
    var pendingAnchor by remember(article.id) { mutableStateOf(article.currentAnchorId) }
    var pendingCharOffset by remember(article.id) { mutableIntStateOf(article.currentCharOffset) }
    var pendingProgress by remember(article.id) { mutableFloatStateOf(0f) }

    var chromeVisible by remember { mutableStateOf(false) }
    var showAppearanceSheet by remember { mutableStateOf(false) }
    var showNavigationSheet by remember { mutableStateOf(false) }
    var showSearchBar by remember { mutableStateOf(false) }
    var showOriginalPdf by remember { mutableStateOf(false) }
    var originalPdfTargetPage by remember { mutableIntStateOf(article.currentPdfPage) }
    var textlessAutoOpened by remember(article.id) { mutableStateOf(false) }

    var activeCitations by remember { mutableStateOf<List<ReferenceEntry>>(emptyList()) }
    var activeSelection by remember { mutableStateOf<PassageSelectionRequest?>(null) }
    var activeZoomAsset by remember { mutableStateOf<ZoomAssetRequest?>(null) }

    val dictionaryRepo = remember(context) { AndroidDictionaryRepository.getInstance(context) }
    var peekLookupJob by remember { mutableStateOf<Job?>(null) }
    var activeDictionaryPeek by remember { mutableStateOf<Pair<PassageSelectionRequest, DictionaryLookupResult>?>(null) }
    var lastDictionaryPeek by remember { mutableStateOf<Pair<PassageSelectionRequest, DictionaryLookupResult>?>(null) }
    var peekLanguage by remember { mutableStateOf(DictionaryLanguage.PORTUGUESE) }
    var peekDockAtTop by remember { mutableStateOf(false) }
    var peekWindowRect by remember { mutableStateOf<Rect?>(null) }
    var activeDictionaryModal by remember { mutableStateOf<Pair<String, PassageSelectionRequest?>?>(null) }

    var visiblePdfPage by remember(article.id) { mutableIntStateOf(article.currentPdfPage) }
    var visibleProgress by remember(article.id) { mutableFloatStateOf(0f) }
    var remainingMinutes by remember { mutableIntStateOf(1) }

    var searchQuery by remember { mutableStateOf("") }
    var searchIndex by remember(article.id) { mutableStateOf<List<List<String>>?>(null) }
    var searchCounts by remember { mutableStateOf<List<Int>>(emptyList()) }
    var localHit by remember { mutableIntStateOf(0) }
    var localTotal by remember { mutableIntStateOf(0) }
    var pendingSearchFocus by remember { mutableStateOf<String?>(null) }

    var webViewRef by remember { mutableStateOf<ReaderWebView?>(null) }
    var pageLoaded by remember { mutableStateOf(false) }
    var initialChapterDispatched by remember(article.id) { mutableStateOf(false) }
    var lastSavedSignature by remember(article.id) { mutableStateOf("") }

    // Remember the Flow itself: a new Flow per recomposition would re-query Room on every page turn
    val annotationsFlow = remember(article.id) { repository.observeAnnotations(article.id) }
    val annotations by annotationsFlow.collectAsState(initial = emptyList())

    val isPdf = article.sourceFormat == "pdf"
    val isTextlessPdf = manifest != null && isPdf &&
        manifest.chapters.sumOf { it.wordCount } < maxOf(25, manifest.pageCount * 15)

    fun runJs(script: String) {
        webViewRef?.evaluateJavascript(script, null)
    }

    fun navigateToChapter(index: Int, anchor: String = "", charOffset: Int = 0, progress: Float = 0f) {
        pendingAnchor = anchor
        pendingCharOffset = charOffset
        pendingProgress = progress
        currentChapterIndex = index
    }

    fun jumpToAnchor(chapterIndex: Int, anchorId: String) {
        if (chapterIndex != currentChapterIndex) {
            navigateToChapter(chapterIndex, anchorId)
        } else {
            runJs("window.DemicReader && window.DemicReader.jumpToAnchor(${JSONObject.quote(anchorId)});")
        }
    }

    fun nextChapterWithHits(counts: List<Int>, from: Int, direction: Int): Int? {
        val n = counts.size
        if (n == 0) return null
        for (k in 1..n) {
            val idx = ((from + direction * k) % n + n) % n
            if (counts[idx] > 0) return idx
        }
        return null
    }

    BackHandler(enabled = !showOriginalPdf && activeZoomAsset == null) {
        when {
            activeDictionaryPeek != null -> {
                activeDictionaryPeek = null
                runJs("window.DemicReader && window.DemicReader.clearSelection();")
            }
            showSearchBar -> {
                showSearchBar = false
                searchQuery = ""
            }
            chromeVisible -> chromeVisible = false
            else -> onBack()
        }
    }

    fun triggerReprocess(targetProfile: ReflowProfile) {
        if (reprocessing) return
        reprocessing = true
        showAppearanceSheet = false
        peekLookupJob?.cancel()
        activeDictionaryPeek = null
        val savedPdfPage = visiblePdfPage
        scope.launch {
            try {
                manifestState = ManifestState.Loading
                conversionProgress = 0f
                val refreshed = repository.reprocessArticle(article, targetProfile) { cur, tot ->
                    conversionProgress = if (tot > 0) cur.toFloat() / tot else 0f
                }
                searchIndex = null
                initialChapterDispatched = false
                val refreshedManifest = repository.loadManifest(refreshed)
                val targetAnchor = refreshedManifest.paragraphAnchors.firstOrNull { it.sourcePage >= savedPdfPage }
                if (targetAnchor != null) {
                    navigateToChapter(targetAnchor.chapterIndex, targetAnchor.anchorId, 0)
                } else {
                    navigateToChapter(refreshed.currentChapterIndex, refreshed.currentAnchorId, refreshed.currentCharOffset)
                }
                manifestReloadKey++
            } catch (_: Exception) {
                manifestState = ManifestState.Failed
            } finally {
                reprocessing = false
                conversionProgress = null
            }
        }
    }

    LaunchedEffect(article.id, manifestReloadKey) {
        manifestState = ManifestState.Loading
        manifestState = try {
            val loaded = repository.loadManifest(article)
            val needsUpgrade = isPdf &&
                loaded.version < DemicManifest.CURRENT_VERSION &&
                article.id !in failedConversionUpgrades &&
                File(article.localSourcePath).isFile
            if (needsUpgrade) {
                // Caches built by older converters (e.g. before the scaled-CTM font fix) are rebuilt once, in place
                val savedPdfPage = visiblePdfPage
                try {
                    conversionProgress = 0f
                    val refreshed = repository.reprocessArticle(article, ReflowProfile.fromKey(loaded.documentProfile)) { cur, tot ->
                        conversionProgress = if (tot > 0) cur.toFloat() / tot else 0f
                    }
                    val upgraded = repository.loadManifest(refreshed)
                    val targetAnchor = upgraded.paragraphAnchors.firstOrNull { it.sourcePage >= savedPdfPage }
                    if (targetAnchor != null) {
                        navigateToChapter(targetAnchor.chapterIndex, targetAnchor.anchorId, 0)
                    } else {
                        navigateToChapter(refreshed.currentChapterIndex, refreshed.currentAnchorId, refreshed.currentCharOffset)
                    }
                    ManifestState.Ready(upgraded)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Exception) {
                    // Keep the previous (readable) conversion instead of blocking the document
                    failedConversionUpgrades.add(article.id)
                    ManifestState.Ready(loaded)
                } finally {
                    conversionProgress = null
                }
            } else {
                ManifestState.Ready(loaded)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            ManifestState.Failed
        }
    }

    // Image-only PDFs: open the original pages directly instead of an empty reflow
    LaunchedEffect(isTextlessPdf) {
        if (isTextlessPdf && !textlessAutoOpened) {
            textlessAutoOpened = true
            originalPdfTargetPage = article.currentPdfPage
            showOriginalPdf = true
        }
    }

    val paperBg = Color(preferences.paperTheme.bgHex)
    val paperFg = Color(preferences.paperTheme.fgHex)
    val paperMuted = Color(preferences.paperTheme.mutedHex)
    val paperAccent = Color(preferences.paperTheme.accentHex)

    LaunchedEffect(volumePageTurnEvents) {
        volumePageTurnEvents.collect { dir ->
            if (!showOriginalPdf && activeZoomAsset == null && latestPreferences.flowMode == ReadingFlowMode.PAGINATED) {
                runJs(if (dir > 0) "window.DemicReader && window.DemicReader.nextPage();" else "window.DemicReader && window.DemicReader.prevPage();")
            }
        }
    }

    // Screen readers must not reach the reflowed text hidden beneath full-screen overlays.
    LaunchedEffect(showOriginalPdf, activeZoomAsset, webViewRef) {
        webViewRef?.importantForAccessibility = if (showOriginalPdf || activeZoomAsset != null) {
            View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        } else {
            View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
        }
    }

    LaunchedEffect(preferences, pageLoaded, initialChapterDispatched) {
        if (!pageLoaded || !initialChapterDispatched) return@LaunchedEffect
        runJs("window.DemicReader && window.DemicReader.applyPreferences(${buildPrefsJson(preferences)});")
    }

    // Load the chapter atomically together with preferences, highlights and pending search
    LaunchedEffect(manifest, currentChapterIndex, pageLoaded) {
        val m = manifest ?: return@LaunchedEffect
        if (!pageLoaded) return@LaunchedEffect
        val chapter = m.chapters.getOrNull(currentChapterIndex) ?: m.chapters.firstOrNull() ?: return@LaunchedEffect
        val rawHtml = repository.loadChapterHtml(article, chapter.htmlFile)
        val rewrittenHtml = rawHtml
            .replace("src=\"assets/", "src=\"$ASSET_ORIGIN/article/assets/")
            .replace("data-zoom-src=\"assets/", "data-zoom-src=\"$ASSET_ORIGIN/article/assets/")
        val highlights = buildHighlightsJson(annotations.filter { it.chapterIndex == currentChapterIndex })
        val activeQuery = if (showSearchBar && searchQuery.trim().length >= 2) searchQuery.trim() else ""
        val focus = pendingSearchFocus ?: "none"
        pendingSearchFocus = null
        val effectiveProgress = if (!initialChapterDispatched && pendingProgress == 0f && article.currentProgressRatio > 0f) {
            (article.currentProgressRatio * m.chapters.size - currentChapterIndex).coerceIn(0f, 1f)
        } else {
            pendingProgress
        }

        webViewRef?.evaluateJavascript(
            "window.DemicReader && window.DemicReader.loadChapter(" +
                "${JSONObject.quote(rewrittenHtml)}, ${chapter.wordCount}, $effectiveProgress, " +
                "${JSONObject.quote(pendingAnchor)}, $pendingCharOffset, ${JSONObject.quote(highlights)}, " +
                "${buildPrefsJson(preferences)}, ${JSONObject.quote(activeQuery)}, ${JSONObject.quote(focus)});",
            null
        ) ?: return@LaunchedEffect
        initialChapterDispatched = true
        pendingAnchor = ""
        pendingCharOffset = 0
        pendingProgress = 0f
    }

    LaunchedEffect(annotations, pageLoaded, currentChapterIndex, initialChapterDispatched) {
        if (!pageLoaded || !initialChapterDispatched) return@LaunchedEffect
        val hl = buildHighlightsJson(annotations.filter { it.chapterIndex == currentChapterIndex })
        runJs("window.DemicReader && window.DemicReader.applyHighlights(${JSONObject.quote(hl)});")
    }

    // Document-wide search with typing debounce
    LaunchedEffect(searchQuery, showSearchBar, manifest) {
        val m = manifest ?: return@LaunchedEffect
        val q = searchQuery.trim().lowercase(Locale.ROOT)
        if (!showSearchBar || q.length < 2) {
            searchCounts = emptyList()
            localHit = 0
            localTotal = 0
            runJs("window.DemicReader && window.DemicReader.clearSearch();")
            return@LaunchedEffect
        }
        delay(250)
        val index = searchIndex ?: repository.loadSearchIndex(article, m).also { searchIndex = it }
        val counts = withContext(Dispatchers.Default) { index.map { blocks -> blocks.sumOf { countOccurrences(it, q) } } }
        searchCounts = counts
        if (counts.getOrElse(currentChapterIndex) { 0 } > 0) {
            runJs("window.DemicReader && window.DemicReader.search(${JSONObject.quote(q)}, 'first');")
        } else {
            val target = nextChapterWithHits(counts, currentChapterIndex, 1)
            if (target != null && target != currentChapterIndex) {
                pendingSearchFocus = "first"
                navigateToChapter(target)
            } else {
                runJs("window.DemicReader && window.DemicReader.search(${JSONObject.quote(q)}, 'none');")
            }
        }
    }

    val assetLoader = remember(article.cacheDirPath) {
        WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(context))
            .addPathHandler("/article/", WebViewAssetLoader.InternalStoragePathHandler(context, File(article.cacheDirPath)))
            .build()
    }

    val jsBridge = remember(article.id) {
        object {
            @JavascriptInterface
            fun onViewportState(pageIdx: Int, totalPages: Int, ratio: Float, anchorId: String, pdfPage: Int, charOffset: Int, remMin: Int) {
                scope.launch {
                    visibleProgress = ratio.coerceIn(0f, 1f)
                    visiblePdfPage = pdfPage.coerceAtLeast(0)
                    remainingMinutes = remMin.coerceAtLeast(1)
                    val totalChapters = latestManifest?.chapters?.size ?: 1
                    val signature = "$currentChapterIndex|$anchorId|$charOffset|$pdfPage|${(ratio * 100f).roundToInt()}"
                    if (signature != lastSavedSignature) {
                        lastSavedSignature = signature
                        repository.saveReadingPosition(article.id, currentChapterIndex, ratio, anchorId, charOffset, pdfPage, totalChapters)
                    }
                }
            }

            @JavascriptInterface
            fun onBoundaryReached(direction: Int) {
                scope.launch {
                    val m = latestManifest ?: return@launch
                    val next = currentChapterIndex + direction
                    if (next in m.chapters.indices) navigateToChapter(next, progress = if (direction < 0) 1f else 0f)
                }
            }

            @JavascriptInterface
            fun onToggleChrome() {
                scope.launch { chromeVisible = !chromeVisible }
            }

            @JavascriptInterface
            fun onPinchFontSize(deltaSp: Int) {
                scope.launch { onUpdatePreferences { it.copy(fontSizeSp = (it.fontSizeSp + deltaSp).coerceIn(13, 30)) } }
            }

            @JavascriptInterface
            fun onCitationTap(refIdsCsv: String) {
                scope.launch {
                    val m = latestManifest ?: return@launch
                    val list = refIdsCsv.split(',').mapNotNull { m.references[it.trim()] }
                    if (list.isNotEmpty()) activeCitations = list
                }
            }

            @JavascriptInterface
            fun onAssetRefTap(assetId: String) {
                scope.launch {
                    val m = latestManifest ?: return@launch
                    m.figures.firstOrNull { it.id == assetId }?.let {
                        activeZoomAsset = ZoomAssetRequest(it.imageFile, it.caption)
                        return@launch
                    }
                    m.tables.firstOrNull { it.id == assetId }?.let { activeZoomAsset = ZoomAssetRequest(it.imageFile, it.caption) }
                }
            }

            @JavascriptInterface
            fun onAssetZoom(srcUrl: String, caption: String) {
                scope.launch {
                    val rel = srcUrl.substringAfter("/article/", "")
                    if (rel.isNotEmpty() && resolveInside(File(article.cacheDirPath), rel) != null) {
                        activeZoomAsset = ZoomAssetRequest(rel, caption)
                    }
                }
            }

            @JavascriptInterface
            fun onSelectionAction(kind: String, anchorId: String, pdfPage: Int, text: String, start: Int, end: Int) {
                scope.launch {
                    val req = PassageSelectionRequest(anchorId, pdfPage, text, start, end)
                    peekLookupJob?.cancel()
                    activeDictionaryPeek = null
                    when {
                        kind == "define" -> {
                            activeDictionaryModal = text to req
                        }
                        kind == "original" && isPdf -> {
                            originalPdfTargetPage = pdfPage
                            showOriginalPdf = true
                        }
                        kind == "highlight" -> {
                            activeSelection = req
                        }
                    }
                }
            }

            @JavascriptInterface
            fun onWordSelectedForDictionary(
                anchorId: String,
                pdfPage: Int,
                text: String,
                start: Int,
                end: Int,
                topRatio: Float,
                bottomRatio: Float
            ) {
                scope.launch {
                    if (!latestPreferences.instantDictionaryOnSelect) return@launch
                    peekLookupJob?.cancel()
                    val docLang = latestManifest?.language ?: article.language
                    val centerRatio = (topRatio + bottomRatio) * 0.5f
                    val shouldDockTop = bottomRatio > 0.52f || centerRatio > 0.48f
                    peekLookupJob = scope.launch {
                        val result = dictionaryRepo.lookup(text, docLang)
                        peekLanguage = result.primaryLanguage
                        peekDockAtTop = shouldDockTop
                        chromeVisible = false
                        val pair = PassageSelectionRequest(anchorId, pdfPage, text, start, end) to result
                        lastDictionaryPeek = pair
                        activeDictionaryPeek = pair
                    }
                }
            }

            @JavascriptInterface
            fun onWordSelectionCleared() {
                scope.launch {
                    peekLookupJob?.cancel()
                    activeDictionaryPeek = null
                }
            }

            @JavascriptInterface
            fun onSearchResults(currentIdx: Int, totalCount: Int) {
                scope.launch {
                    localHit = currentIdx
                    localTotal = totalCount
                }
            }

            @JavascriptInterface
            fun onSearchBoundary(direction: Int) {
                scope.launch {
                    val target = nextChapterWithHits(searchCounts, currentChapterIndex, direction) ?: return@launch
                    if (target == currentChapterIndex) {
                        runJs("window.DemicReader && window.DemicReader.focusSearchEdge('${if (direction > 0) "first" else "last"}');")
                    } else {
                        pendingSearchFocus = if (direction > 0) "first" else "last"
                        navigateToChapter(target)
                    }
                }
            }
        }
    }

    val defineLabel = stringResource(R.string.action_define)
    val highlightLabel = stringResource(R.string.action_highlight)
    val originalLabel = stringResource(R.string.reader_original_pdf)
    val totalChapters = manifest?.chapters?.size ?: 1
    val overallPct = (((currentChapterIndex + visibleProgress) / totalChapters.coerceAtLeast(1)) * 100f).roundToInt().coerceIn(0, 100)

    Box(modifier = Modifier.fillMaxSize()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(paperBg)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding()
            ) {
                AndroidView(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    factory = { ctx ->
                        ReaderWebView(ctx).apply {
                            // Without explicit MATCH_PARENT, AndroidView measures the WebView as WRAP_CONTENT,
                            // which collapses the CSS viewport height (100vh) to zero and breaks pagination.
                            layoutParams = ViewGroup.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.MATCH_PARENT
                            )
                            setBackgroundColor(android.graphics.Color.TRANSPARENT)
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = false
                            settings.blockNetworkLoads = true
                            // blockNetworkImage is deliberately left off: it also suppresses images served by
                            // WebViewAssetLoader from the local https://appassets.androidplatform.net origin.
                            settings.allowFileAccess = false
                            settings.allowContentAccess = false
                            settings.cacheMode = WebSettings.LOAD_NO_CACHE
                            settings.builtInZoomControls = false
                            settings.displayZoomControls = false
                            selectionLabels = Triple(defineLabel, highlightLabel, if (isPdf) originalLabel else null)
                            addJavascriptInterface(jsBridge, "DemicBridge")
                            webViewClient = object : WebViewClient() {
                                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse =
                                    assetLoader.shouldInterceptRequest(request.url)
                                        ?: WebResourceResponse("text/plain", "utf-8", 403, "Blocked", emptyMap(), java.io.ByteArrayInputStream(ByteArray(0)))

                                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean = true

                                override fun onPageFinished(view: WebView, url: String) {
                                    pageLoaded = true
                                }
                            }
                            val query = "theme=${preferences.paperTheme.cssKey}&font=${preferences.fontFamily.cssKey}&mode=${preferences.flowMode.cssKey}"
                            loadUrl("$ASSET_ORIGIN/assets/reader/reader.html?$query")
                            webViewRef = this
                        }
                    },
                    update = { view ->
                        view.selectionLabels = Triple(defineLabel, highlightLabel, if (isPdf) originalLabel else null)
                    }
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 18.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = if (isPdf) {
                            stringResource(R.string.reader_footer_page_format, visiblePdfPage + 1, article.pageCount.coerceAtLeast(1))
                        } else {
                            stringResource(R.string.reader_footer_section_format, currentChapterIndex + 1, totalChapters)
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = paperMuted.copy(alpha = 0.85f)
                    )
                    Text(
                        text = "$overallPct%  |  ${stringResource(R.string.reader_footer_minutes_format, remainingMinutes)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = paperMuted.copy(alpha = 0.85f)
                    )
                }
            }

            DisposableEffect(Unit) {
                onDispose {
                    webViewRef?.destroy()
                    webViewRef = null
                }
            }

            PaperLightOverlay(warmthLevel = preferences.warmthLevel, paperGrainLevel = preferences.paperGrainLevel)

            when (manifestState) {
                ManifestState.Loading -> Column(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(horizontal = 32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    CircularProgressIndicator(color = paperFg, strokeWidth = 1.5.dp)
                    conversionProgress?.let { frac ->
                        Spacer(modifier = Modifier.height(14.dp))
                        Text(
                            text = stringResource(R.string.reader_conversion_progress, (frac * 100f).roundToInt().coerceIn(0, 100)),
                            style = MaterialTheme.typography.bodySmall,
                            color = paperMuted
                        )
                    }
                }
                ManifestState.Failed -> ReaderErrorPanel(
                    paperBg = paperBg,
                    paperFg = paperFg,
                    reprocessing = reprocessing,
                    onBack = onBack,
                    onReprocess = {
                        val activeProf = ReflowProfile.fromKey(manifest?.documentProfile ?: article.documentProfile)
                        triggerReprocess(activeProf)
                    }
                )
                is ManifestState.Ready -> Unit
            }

            AnimatedVisibility(
                visible = chromeVisible || showSearchBar,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier.align(Alignment.TopCenter)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(paperBg.copy(alpha = 0.97f))
                        .statusBarsPadding()
                ) {
                    if (showSearchBar) {
                        val globalTotal = if (searchCounts.isNotEmpty()) searchCounts.sum() else localTotal
                        val globalCurrent = if (localHit > 0 && searchCounts.isNotEmpty()) {
                            searchCounts.take(currentChapterIndex).sum() + localHit
                        } else {
                            localHit
                        }
                        val searchFocus = remember { FocusRequester() }
                        LaunchedEffect(Unit) { searchFocus.requestFocus() }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 8.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            IconButton(onClick = {
                                showSearchBar = false
                                searchQuery = ""
                            }) {
                                Icon(Icons.Default.Close, contentDescription = stringResource(R.string.action_close), tint = paperFg)
                            }
                            BasicTextField(
                                value = searchQuery,
                                onValueChange = { searchQuery = it },
                                singleLine = true,
                                textStyle = MaterialTheme.typography.bodyMedium.copy(color = paperFg),
                                cursorBrush = SolidColor(paperFg),
                                modifier = Modifier
                                    .weight(1f)
                                    .focusRequester(searchFocus),
                                decorationBox = { inner ->
                                    Box {
                                        if (searchQuery.isEmpty()) {
                                            Text(stringResource(R.string.reader_search_hint), style = MaterialTheme.typography.bodyMedium, color = paperMuted)
                                        }
                                        inner()
                                    }
                                }
                            )
                            if (searchQuery.trim().length >= 2) {
                                Text(
                                    text = if (globalTotal > 0) {
                                        stringResource(R.string.reader_search_matches, globalCurrent, globalTotal)
                                    } else {
                                        stringResource(R.string.reader_search_no_matches)
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = paperMuted
                                )
                                IconButton(onClick = { runJs("window.DemicReader && window.DemicReader.prevSearchHit();") }) {
                                    Icon(Icons.Default.KeyboardArrowUp, contentDescription = stringResource(R.string.reader_search_prev), tint = paperFg)
                                }
                                IconButton(onClick = { runJs("window.DemicReader && window.DemicReader.nextSearchHit();") }) {
                                    Icon(Icons.Default.KeyboardArrowDown, contentDescription = stringResource(R.string.reader_search_next), tint = paperFg)
                                }
                            }
                        }
                    } else {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 6.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            IconButton(
                                onClick = onBack,
                                modifier = Modifier.size(width = 40.dp, height = 48.dp)
                            ) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.action_back), tint = paperFg)
                            }
                            Text(
                                text = manifest?.title?.takeIf { it.isNotBlank() } ?: article.title,
                                style = MaterialTheme.typography.titleSmall,
                                color = paperFg,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            IconButton(
                                onClick = { showSearchBar = true },
                                modifier = Modifier.size(width = 40.dp, height = 48.dp)
                            ) {
                                Icon(Icons.Default.Search, contentDescription = stringResource(R.string.action_search), tint = paperFg)
                            }
                            IconButton(
                                onClick = {
                                    peekLookupJob?.cancel()
                                    activeDictionaryPeek = null
                                    activeDictionaryModal = "" to null
                                },
                                modifier = Modifier.size(width = 40.dp, height = 48.dp)
                            ) {
                                Icon(Icons.AutoMirrored.Filled.MenuBook, contentDescription = stringResource(R.string.action_define), tint = paperFg)
                            }
                            if (isPdf) {
                                IconButton(
                                    onClick = {
                                        originalPdfTargetPage = visiblePdfPage
                                        showOriginalPdf = true
                                    },
                                    modifier = Modifier.size(width = 40.dp, height = 48.dp)
                                ) {
                                    Icon(Icons.Default.Description, contentDescription = stringResource(R.string.reader_original_pdf), tint = paperFg)
                                }
                            }
                            IconButton(
                                onClick = { showNavigationSheet = true },
                                enabled = manifest != null,
                                modifier = Modifier.size(width = 40.dp, height = 48.dp)
                            ) {
                                Icon(Icons.AutoMirrored.Filled.List, contentDescription = stringResource(R.string.reader_contents), tint = paperFg)
                            }
                            IconButton(
                                onClick = { showAppearanceSheet = true },
                                modifier = Modifier.size(width = 40.dp, height = 48.dp)
                            ) {
                                Icon(Icons.Default.FormatSize, contentDescription = stringResource(R.string.reader_typography), tint = paperFg)
                            }
                        }
                    }
                    HorizontalDivider(thickness = 0.5.dp, color = paperFg.copy(alpha = 0.14f))
                }
            }

            AnimatedVisibility(
                visible = chromeVisible && !showSearchBar,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier.align(Alignment.BottomCenter)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(paperBg.copy(alpha = 0.97f))
                        .navigationBarsPadding()
                ) {
                    HorizontalDivider(thickness = 0.5.dp, color = paperFg.copy(alpha = 0.14f))
                    Column(modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp)) {
                        Slider(
                            value = visibleProgress,
                            onValueChange = { visibleProgress = it },
                            onValueChangeFinished = {
                                runJs("window.DemicReader && window.DemicReader.jumpToProgress($visibleProgress);")
                            },
                            colors = SliderDefaults.colors(
                                thumbColor = paperAccent,
                                activeTrackColor = paperAccent,
                                inactiveTrackColor = paperFg.copy(alpha = 0.16f)
                            )
                        )
                        if (totalChapters > 1) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                TextButton(
                                    onClick = { if (currentChapterIndex > 0) navigateToChapter(currentChapterIndex - 1) },
                                    enabled = currentChapterIndex > 0
                                ) {
                                    Text(stringResource(R.string.reader_chapter_prev), color = paperFg)
                                }
                                Text("${currentChapterIndex + 1} / $totalChapters", style = MaterialTheme.typography.bodySmall, color = paperMuted)
                                TextButton(
                                    onClick = { if (currentChapterIndex + 1 < totalChapters) navigateToChapter(currentChapterIndex + 1) },
                                    enabled = currentChapterIndex + 1 < totalChapters
                                ) {
                                    Text(stringResource(R.string.reader_chapter_next), color = paperFg)
                                }
                            }
                        }
                    }
                }
            }
            val peekState = activeDictionaryPeek
            val showPeek = peekState != null &&
                activeDictionaryModal == null &&
                activeSelection == null &&
                !showAppearanceSheet &&
                !showNavigationSheet &&
                activeCitations.isEmpty() &&
                !showOriginalPdf &&
                activeZoomAsset == null

            LaunchedEffect(showPeek, peekWindowRect, peekDockAtTop, webViewRef) {
                if (!showPeek) peekWindowRect = null
                webViewRef?.updateForbiddenOverlayRect(if (showPeek) peekWindowRect else null, peekDockAtTop)
            }

            AnimatedVisibility(
                visible = showPeek,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier
                    .align(if (peekDockAtTop) Alignment.TopCenter else Alignment.BottomCenter)
                    // Keep the find-in-article bar usable when the card docks at the top
                    .padding(top = if (peekDockAtTop && showSearchBar) 60.dp else 0.dp)
            ) {
                val renderedPeek = peekState ?: lastDictionaryPeek ?: return@AnimatedVisibility
                val (selReq, dictRes) = renderedPeek
                val peekSurface = remember(preferences.paperTheme, preferences.warmthLevel) {
                    Color(blendedPaperSurfaceArgb(preferences.paperTheme, preferences.warmthLevel))
                }
                KindleDictionaryPeekCard(
                    result = dictRes,
                    selectedLanguage = peekLanguage,
                    surfaceColor = peekSurface,
                    fgColor = paperFg,
                    mutedColor = paperMuted,
                    accentColor = paperAccent,
                    dockAtTop = peekDockAtTop,
                    modifier = Modifier.onGloballyPositioned { coords ->
                        // The card keeps reporting layout while fading out; only an active card blocks the toolbar
                        if (!showPeek) return@onGloballyPositioned
                        val pos = coords.positionInWindow()
                        val nextRect = Rect(
                            pos.x.roundToInt(),
                            pos.y.roundToInt(),
                            (pos.x + coords.size.width).roundToInt(),
                            (pos.y + coords.size.height).roundToInt()
                        )
                        if (nextRect != peekWindowRect) {
                            peekWindowRect = nextRect
                            webViewRef?.updateForbiddenOverlayRect(nextRect, peekDockAtTop)
                        }
                    },
                    onSelectLanguage = { chosen -> peekLanguage = chosen },
                    onExpand = {
                        peekLookupJob?.cancel()
                        activeDictionaryPeek = null
                        runJs("window.DemicReader && window.DemicReader.clearSelection();")
                        activeDictionaryModal = dictRes.rawSelection to selReq
                    },
                    onHighlight = {
                        peekLookupJob?.cancel()
                        activeDictionaryPeek = null
                        runJs("window.DemicReader && window.DemicReader.clearSelection();")
                        activeSelection = selReq
                    },
                    onDismiss = {
                        peekLookupJob?.cancel()
                        activeDictionaryPeek = null
                        runJs("window.DemicReader && window.DemicReader.clearSelection();")
                    }
                )
            }
        }

        // The original PDF mirror is an overlay, so the reader WebView keeps its state underneath
        if (showOriginalPdf && isPdf) {
            OriginalPdfMirrorView(
                pdfFile = File(article.localSourcePath),
                initialPageIndex = originalPdfTargetPage,
                pageCount = article.pageCount,
                preferences = preferences,
                volumePageTurnEvents = volumePageTurnEvents,
                notice = if (isTextlessPdf) stringResource(R.string.reader_scanned_notice) else null,
                showReflowAction = !isTextlessPdf,
                onCloseToReflow = { chosenPage ->
                    showOriginalPdf = false
                    if (isTextlessPdf) {
                        onBack()
                        return@OriginalPdfMirrorView
                    }
                    val m = manifest ?: return@OriginalPdfMirrorView
                    val anchor = m.paragraphAnchors.firstOrNull { it.sourcePage >= chosenPage } ?: m.paragraphAnchors.lastOrNull()
                    if (anchor != null && chosenPage != visiblePdfPage) jumpToAnchor(anchor.chapterIndex, anchor.anchorId)
                }
            )
        }

        activeZoomAsset?.let { asset ->
            val file = resolveInside(File(article.cacheDirPath), asset.relPath)
            if (file != null) {
                ZoomableAssetOverlay(imageFile = file, caption = asset.caption, preferences = preferences, onDismiss = { activeZoomAsset = null })
            } else {
                activeZoomAsset = null
            }
        }
    }

    val sheetContainerColor = remember(preferences.paperTheme, preferences.warmthLevel) {
        Color(blendedPaperSurfaceArgb(preferences.paperTheme, preferences.warmthLevel))
    }

    if (showAppearanceSheet) {
        val currentDocProfile = manifest?.documentProfile ?: article.documentProfile
        ModalBottomSheet(onDismissRequest = { showAppearanceSheet = false }, containerColor = sheetContainerColor) {
            SyncDialogNavigationBar(isDark = preferences.paperTheme.isDark, surfaceColor = sheetContainerColor)
            AppearanceBottomSheetContent(
                preferences = preferences,
                isPdf = isPdf,
                activeDocumentProfile = currentDocProfile,
                reprocessing = reprocessing,
                onReprocessWithProfile = { targetProfile -> triggerReprocess(targetProfile) },
                onUpdate = onUpdatePreferences
            )
        }
    }

    if (showNavigationSheet && manifest != null) {
        ModalBottomSheet(onDismissRequest = { showNavigationSheet = false }, containerColor = sheetContainerColor) {
            SyncDialogNavigationBar(isDark = preferences.paperTheme.isDark, surfaceColor = sheetContainerColor)
            NavigationBottomSheetContent(
                manifest = manifest,
                annotations = annotations,
                onJumpToAnchor = { chIdx, anchorId ->
                    showNavigationSheet = false
                    chromeVisible = false
                    jumpToAnchor(chIdx, anchorId)
                },
                onOpenAsset = { relPath, caption ->
                    showNavigationSheet = false
                    activeZoomAsset = ZoomAssetRequest(relPath, caption)
                },
                onDeleteAnnotation = { annId -> scope.launch { repository.deleteAnnotation(annId) } },
                onExportMarkdown = {
                    scope.launch {
                        val md = repository.exportNotesMarkdown(article)
                        val sendIntent = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_SUBJECT, article.title)
                            putExtra(Intent.EXTRA_TEXT, md)
                        }
                        context.startActivity(Intent.createChooser(sendIntent, null))
                    }
                }
            )
        }
    }

    if (activeCitations.isNotEmpty()) {
        ModalBottomSheet(onDismissRequest = { activeCitations = emptyList() }, containerColor = sheetContainerColor) {
            SyncDialogNavigationBar(isDark = preferences.paperTheme.isDark, surfaceColor = sheetContainerColor)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 8.dp)
                    .navigationBarsPadding()
            ) {
                Text(stringResource(R.string.citation_sheet_title), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
                Spacer(modifier = Modifier.height(10.dp))
                HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.14f))
                Spacer(modifier = Modifier.height(10.dp))
                for (ref in activeCitations) {
                    Text(ref.rawText, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            stringResource(R.string.panel_page_tag, ref.sourcePage + 1),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        TextButton(onClick = {
                            val chIdx = manifest?.paragraphAnchors?.firstOrNull { it.anchorId == ref.anchorId }?.chapterIndex
                                ?: (manifest?.chapters?.lastIndex ?: 0)
                            activeCitations = emptyList()
                            jumpToAnchor(chIdx, ref.anchorId)
                        }) {
                            Text(stringResource(R.string.citation_jump_references), color = MaterialTheme.colorScheme.secondary)
                        }
                    }
                    HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.10f))
                    Spacer(modifier = Modifier.height(8.dp))
                }
            }
        }
    }

    activeSelection?.let { sel ->
        ModalBottomSheet(onDismissRequest = { activeSelection = null }, containerColor = sheetContainerColor) {
            SyncDialogNavigationBar(isDark = preferences.paperTheme.isDark, surfaceColor = sheetContainerColor)
            PassageActionSheetContent(
                selection = sel,
                canOpenOriginalPdf = isPdf,
                onSaveHighlight = { colorKey, note ->
                    scope.launch {
                        repository.addAnnotation(
                            articleId = article.id,
                            chapterIndex = currentChapterIndex,
                            paragraphId = sel.anchorId,
                            pdfPage = sel.pdfPage,
                            selectedText = sel.text,
                            noteText = note,
                            colorKey = colorKey,
                            startOffset = sel.startOffset,
                            endOffset = sel.endOffset
                        )
                    }
                    activeSelection = null
                },
                onCopy = {
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("Demic", sel.text))
                    activeSelection = null
                },
                onLookupDictionary = {
                    activeSelection = null
                    activeDictionaryModal = sel.text to sel
                },
                onOpenOriginalPdf = {
                    originalPdfTargetPage = sel.pdfPage
                    activeSelection = null
                    showOriginalPdf = true
                }
            )
        }
    }

    activeDictionaryModal?.let { (initialWord, passageReq) ->
        ModalBottomSheet(onDismissRequest = { activeDictionaryModal = null }, containerColor = sheetContainerColor) {
            SyncDialogNavigationBar(isDark = preferences.paperTheme.isDark, surfaceColor = sheetContainerColor)
            DictionaryModalSheetContent(
                initialQuery = initialWord,
                documentLanguage = manifest?.language ?: article.language,
                dictionaryRepository = dictionaryRepo,
                hasPassageActions = passageReq != null,
                canOpenOriginalPdf = isPdf && passageReq != null,
                onHighlightPassage = {
                    val req = passageReq
                    activeDictionaryModal = null
                    if (req != null) activeSelection = req
                },
                onCopyWord = { word ->
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("Demic", word))
                    activeDictionaryModal = null
                },
                onOpenOriginalPdf = {
                    val req = passageReq
                    activeDictionaryModal = null
                    if (req != null && isPdf) {
                        originalPdfTargetPage = req.pdfPage
                        showOriginalPdf = true
                    }
                }
            )
        }
    }
}

/** Resolves a relative asset path and rejects anything that escapes the article cache. */
private fun resolveInside(root: File, relPath: String): File? {
    return try {
        val base = root.canonicalFile
        val candidate = File(base, relPath).canonicalFile
        if (candidate.path.startsWith(base.path + File.separator) && candidate.isFile) candidate else null
    } catch (_: Exception) {
        null
    }
}

private fun countOccurrences(text: String, query: String): Int {
    if (query.isEmpty()) return 0
    var count = 0
    var idx = text.indexOf(query)
    while (idx >= 0) {
        count++
        idx = text.indexOf(query, idx + query.length)
    }
    return count
}

/**
 * WebView that adds "Dictionary", "Highlight", and "Original PDF" actions to the native
 * text selection toolbar without interfering with standard Android selection handles.
 */
private class ReaderWebView(context: Context) : WebView(context) {
    var selectionLabels: Triple<String, String, String?> = Triple("", "", null)
    private var currentActionMode: ActionMode? = null
    private var forbiddenWindowRect: Rect? = null
    private var forbiddenDockedTop: Boolean = false
    private val windowLocationBuf = IntArray(2)

    fun updateForbiddenOverlayRect(windowRect: Rect?, dockedTop: Boolean) {
        val copy = windowRect?.let { Rect(it) }
        if (copy == forbiddenWindowRect && dockedTop == forbiddenDockedTop) return
        forbiddenWindowRect = copy
        forbiddenDockedTop = dockedTop
        currentActionMode?.invalidateContentRect()
    }

    override fun startActionMode(callback: ActionMode.Callback?, type: Int): ActionMode? =
        super.startActionMode(callback?.let { wrap(it) }, type).also { currentActionMode = it }

    override fun startActionMode(callback: ActionMode.Callback?): ActionMode? =
        super.startActionMode(callback?.let { wrap(it) }).also { currentActionMode = it }

    private fun wrap(delegate: ActionMode.Callback): ActionMode.Callback = object : ActionMode.Callback2() {
        override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
            currentActionMode = mode
            val created = delegate.onCreateActionMode(mode, menu)
            if (selectionLabels.first.isNotEmpty()) menu.add(Menu.NONE, ID_DEFINE, 0, selectionLabels.first)
            if (selectionLabels.second.isNotEmpty()) menu.add(Menu.NONE, ID_HIGHLIGHT, 1, selectionLabels.second)
            selectionLabels.third?.let { menu.add(Menu.NONE, ID_ORIGINAL, 2, it) }
            return created
        }

        override fun onPrepareActionMode(mode: ActionMode, menu: Menu): Boolean = delegate.onPrepareActionMode(mode, menu)

        override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean = when (item.itemId) {
            ID_DEFINE -> {
                evaluateJavascript("window.DemicReader && window.DemicReader.captureSelection('define');") { mode.finish() }
                true
            }
            ID_HIGHLIGHT -> {
                evaluateJavascript("window.DemicReader && window.DemicReader.captureSelection('highlight');") { mode.finish() }
                true
            }
            ID_ORIGINAL -> {
                evaluateJavascript("window.DemicReader && window.DemicReader.captureSelection('original');") { mode.finish() }
                true
            }
            else -> delegate.onActionItemClicked(mode, item)
        }

        override fun onDestroyActionMode(mode: ActionMode) {
            if (currentActionMode === mode) currentActionMode = null
            delegate.onDestroyActionMode(mode)
        }

        override fun onGetContentRect(mode: ActionMode, view: View, outRect: Rect) {
            if (delegate is ActionMode.Callback2) delegate.onGetContentRect(mode, view, outRect) else super.onGetContentRect(mode, view, outRect)
            val forbidden = forbiddenWindowRect ?: return
            if (forbidden.isEmpty || view.height <= 0) return

            view.getLocationInWindow(windowLocationBuf)
            val localTop = forbidden.top - windowLocationBuf[1]
            val localBottom = forbidden.bottom - windowLocationBuf[1]
            val density = view.resources.displayMetrics.density
            val toolbarClearancePx = (78f * density).roundToInt()
            val padPx = (8f * density).roundToInt()

            if (!forbiddenDockedTop) {
                // Dictionary card is docked at the bottom: prevent FloatingToolbar from placing below outRect into the card
                val safeMaxTop = (localTop - padPx).coerceAtLeast(0)
                if (outRect.top > safeMaxTop) outRect.top = safeMaxTop
                if (outRect.bottom + toolbarClearancePx > localTop) {
                    outRect.bottom = maxOf(outRect.bottom, view.height)
                }
            } else {
                // Dictionary card is docked at the top: prevent FloatingToolbar from placing above outRect into the card
                val safeMinBottom = (localBottom + padPx).coerceAtMost(view.height)
                if (outRect.bottom < safeMinBottom) outRect.bottom = safeMinBottom
                if (outRect.top - toolbarClearancePx < localBottom) {
                    outRect.top = minOf(outRect.top, 0)
                }
            }
        }
    }

    companion object {
        private const val ID_DEFINE = Menu.FIRST + 4099
        private const val ID_HIGHLIGHT = Menu.FIRST + 4100
        private const val ID_ORIGINAL = Menu.FIRST + 4101
    }
}

@Composable
private fun ReaderErrorPanel(
    paperBg: Color,
    paperFg: Color,
    reprocessing: Boolean,
    onBack: () -> Unit,
    onReprocess: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(paperBg)
            .blockUnderlyingTouches()
            .padding(horizontal = 28.dp),
        verticalArrangement = Arrangement.Center
    ) {
        Text(stringResource(R.string.reader_load_error), style = MaterialTheme.typography.titleMedium, color = paperFg)
        Spacer(modifier = Modifier.height(18.dp))
        if (reprocessing) {
            CircularProgressIndicator(color = paperFg, strokeWidth = 1.5.dp)
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(onClick = onReprocess, shape = RoundedCornerShape(4.dp)) { Text(stringResource(R.string.reader_reprocess)) }
                OutlinedButton(onClick = onBack, shape = RoundedCornerShape(4.dp)) { Text(stringResource(R.string.action_back), color = paperFg) }
            }
        }
    }
}

@Composable
private fun AppearanceBottomSheetContent(
    preferences: ReaderPreferences,
    isPdf: Boolean,
    activeDocumentProfile: String,
    reprocessing: Boolean,
    onReprocessWithProfile: (ReflowProfile) -> Unit,
    onUpdate: ((ReaderPreferences) -> ReaderPreferences) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 8.dp)
            .navigationBarsPadding()
    ) {
        Text(stringResource(R.string.appearance_paper_theme), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(modifier = Modifier.height(10.dp))

        val labels = mapOf(
            PaperTheme.CREAM to stringResource(R.string.theme_cream),
            PaperTheme.SEPIA to stringResource(R.string.theme_sepia),
            PaperTheme.EINK to stringResource(R.string.theme_eink),
            PaperTheme.NIGHT to stringResource(R.string.theme_night),
            PaperTheme.WHITE to stringResource(R.string.theme_white)
        )
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PaperTheme.entries.forEach { theme ->
                val selected = preferences.paperTheme == theme
                val label = labels[theme].orEmpty()
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .selectable(selected = selected, role = Role.RadioButton) { onUpdate { it.copy(paperTheme = theme) } }
                        .semantics { contentDescription = label },
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(34.dp)
                            .clip(RoundedCornerShape(3.dp))
                            .background(Color(theme.bgHex)),
                        contentAlignment = Alignment.Center
                    ) {
                        Text("Aa", style = MaterialTheme.typography.labelMedium, color = Color(theme.fgHex), fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal)
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(if (selected) 0.7f else 0f)
                            .height(2.dp)
                            .background(MaterialTheme.colorScheme.secondary)
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = label.substringBefore(' '),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(16.dp))
        HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f))
        Spacer(modifier = Modifier.height(14.dp))

        LabeledSlider(
            label = "${stringResource(R.string.appearance_warmth)} (${(preferences.warmthLevel * 100).roundToInt()}%)",
            value = preferences.warmthLevel,
            range = 0f..1f,
            onChange = { v -> onUpdate { it.copy(warmthLevel = v) } }
        )
        LabeledSlider(
            label = "${stringResource(R.string.appearance_paper_grain)} (${((preferences.paperGrainLevel / 0.08f) * 100).roundToInt()}%)",
            value = preferences.paperGrainLevel,
            range = 0f..0.08f,
            onChange = { v -> onUpdate { it.copy(paperGrainLevel = v) } }
        )

        val brightLabel = if (preferences.customBrightness < 0f) {
            "${stringResource(R.string.appearance_brightness)} (${stringResource(R.string.appearance_brightness_system)})"
        } else {
            "${stringResource(R.string.appearance_brightness)} (${(preferences.customBrightness * 100).roundToInt()}%)"
        }
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            Text(brightLabel, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (preferences.customBrightness >= 0f) {
                TextButton(onClick = { onUpdate { it.copy(customBrightness = -1f) } }) {
                    Text(stringResource(R.string.appearance_brightness_system), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        Slider(
            value = if (preferences.customBrightness < 0f) 0.5f else preferences.customBrightness,
            onValueChange = { v -> onUpdate { it.copy(customBrightness = v.coerceIn(0.05f, 1f)) } },
            valueRange = 0.05f..1f
        )

        Spacer(modifier = Modifier.height(8.dp))
        HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f))
        Spacer(modifier = Modifier.height(14.dp))

        Text(stringResource(R.string.appearance_font_family), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(modifier = Modifier.height(8.dp))
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            ReaderFontFamily.entries.forEach { family ->
                val sel = preferences.fontFamily == family
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .selectable(selected = sel, role = Role.RadioButton) { onUpdate { it.copy(fontFamily = family) } },
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = family.displayLabel,
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Normal),
                        color = if (sel) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (sel) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(RoundedCornerShape(3.dp))
                                .background(MaterialTheme.colorScheme.secondary)
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))
        LabeledSlider(
            label = "${stringResource(R.string.appearance_font_size)} (${preferences.fontSizeSp} pt)",
            value = preferences.fontSizeSp.toFloat(),
            range = 13f..30f,
            onChange = { v -> onUpdate { it.copy(fontSizeSp = v.roundToInt()) } }
        )
        LabeledSlider(
            label = "${stringResource(R.string.appearance_line_spacing)} (${String.format(Locale.getDefault(), "%.2f", preferences.lineHeight)})",
            value = preferences.lineHeight,
            range = 1.32f..1.95f,
            onChange = { v -> onUpdate { it.copy(lineHeight = v) } }
        )
        LabeledSlider(
            label = "${stringResource(R.string.appearance_margins)} (${preferences.horizontalMarginDp} dp)",
            value = preferences.horizontalMarginDp.toFloat(),
            range = 10f..36f,
            onChange = { v -> onUpdate { it.copy(horizontalMarginDp = v.roundToInt()) } }
        )

        Spacer(modifier = Modifier.height(8.dp))
        Text(stringResource(R.string.appearance_reading_mode), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(modifier = Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            val isPag = preferences.flowMode == ReadingFlowMode.PAGINATED
            OutlinedButton(
                onClick = { onUpdate { it.copy(flowMode = ReadingFlowMode.PAGINATED) } },
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(4.dp)
            ) {
                Text(
                    stringResource(R.string.appearance_mode_paginated),
                    fontWeight = if (isPag) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (isPag) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            OutlinedButton(
                onClick = { onUpdate { it.copy(flowMode = ReadingFlowMode.SCROLL) } },
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(4.dp)
            ) {
                Text(
                    stringResource(R.string.appearance_mode_scroll),
                    fontWeight = if (!isPag) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (!isPag) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        Spacer(modifier = Modifier.height(10.dp))
        ToggleOptionRow(stringResource(R.string.appearance_justify), preferences.justifyWithHyphens) { c -> onUpdate { it.copy(justifyWithHyphens = c) } }
        ToggleOptionRow(stringResource(R.string.appearance_harmonize_figures), preferences.harmonizeFigures) { c -> onUpdate { it.copy(harmonizeFigures = c) } }
        ToggleOptionRow(stringResource(R.string.appearance_instant_dictionary), preferences.instantDictionaryOnSelect) { c -> onUpdate { it.copy(instantDictionaryOnSelect = c) } }

        if (isPdf) {
            Spacer(modifier = Modifier.height(12.dp))
            HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f))
            Spacer(modifier = Modifier.height(12.dp))
            Text(
                text = stringResource(R.string.appearance_conversion_profile),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = stringResource(R.string.appearance_conversion_profile_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(8.dp))
            val isDiss = activeDocumentProfile.equals("dissertation", ignoreCase = true)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(
                    onClick = { if (isDiss) onReprocessWithProfile(ReflowProfile.ARTICLE) },
                    enabled = !reprocessing,
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(4.dp)
                ) {
                    Text(
                        text = stringResource(R.string.profile_article_short),
                        fontWeight = if (!isDiss) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (!isDiss) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                OutlinedButton(
                    onClick = { if (!isDiss) onReprocessWithProfile(ReflowProfile.DISSERTATION) },
                    enabled = !reprocessing,
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(4.dp)
                ) {
                    Text(
                        text = stringResource(R.string.profile_dissertation_short),
                        fontWeight = if (isDiss) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (isDiss) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
        Spacer(modifier = Modifier.height(12.dp))
    }
}

@Composable
private fun LabeledSlider(label: String, value: Float, range: ClosedFloatingPointRange<Float>, onChange: (Float) -> Unit) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Slider(value = value.coerceIn(range.start, range.endInclusive), onValueChange = onChange, valueRange = range)
    }
}

@Composable
private fun ToggleOptionRow(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun NavigationBottomSheetContent(
    manifest: DemicManifest,
    annotations: List<AnnotationEntity>,
    onJumpToAnchor: (chapterIndex: Int, anchorId: String) -> Unit,
    onOpenAsset: (relPath: String, caption: String) -> Unit,
    onDeleteAnnotation: (Long) -> Unit,
    onExportMarkdown: () -> Unit
) {
    var selectedTab by remember { mutableIntStateOf(0) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .height(480.dp)
            .padding(horizontal = 20.dp)
            .navigationBarsPadding()
    ) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            val tabs = listOf(
                stringResource(R.string.panel_tab_toc),
                stringResource(R.string.panel_tab_assets),
                stringResource(R.string.panel_tab_notes)
            )
            tabs.forEachIndexed { idx, label ->
                Column(
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .selectable(selected = selectedTab == idx, role = Role.Tab) { selectedTab = idx },
                    verticalArrangement = Arrangement.Center
                ) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = if (selectedTab == idx) FontWeight.SemiBold else FontWeight.Normal),
                        color = if (selectedTab == idx) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(3.dp))
                    Box(
                        modifier = Modifier
                            .width(if (selectedTab == idx) 26.dp else 0.dp)
                            .height(1.5.dp)
                            .background(MaterialTheme.colorScheme.secondary)
                    )
                }
            }
        }
        HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.14f))
        Spacer(modifier = Modifier.height(8.dp))

        when (selectedTab) {
            0 -> if (manifest.toc.isEmpty()) {
                EmptyPanelText(stringResource(R.string.panel_toc_empty))
            } else {
                LazyColumn(modifier = Modifier.fillMaxSize()) {
                    items(manifest.toc, key = { it.id }) { entry ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onJumpToAnchor(entry.chapterIndex, entry.anchorId) }
                                .padding(start = ((entry.level - 1).coerceAtLeast(0) * 14).dp, top = 12.dp, bottom = 12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                entry.title,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.weight(1f),
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(stringResource(R.string.panel_page_tag, entry.sourcePage + 1), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f))
                    }
                }
            }

            1 -> {
                val combined = manifest.figures.map { Triple(it.label, it.caption, it.imageFile to it.sourcePage) } +
                    manifest.tables.map { Triple(it.label, it.caption, it.imageFile to it.sourcePage) }
                if (combined.isEmpty()) {
                    EmptyPanelText(stringResource(R.string.panel_assets_empty))
                } else {
                    LazyColumn(modifier = Modifier.fillMaxSize()) {
                        items(combined) { (label, caption, imgAndPage) ->
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onOpenAsset(imgAndPage.first, caption.ifBlank { label }) }
                                    .padding(vertical = 12.dp)
                            ) {
                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text(label, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
                                    Text(stringResource(R.string.panel_page_tag, imgAndPage.second + 1), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                if (caption.isNotBlank()) {
                                    Spacer(modifier = Modifier.height(3.dp))
                                    Text(caption, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                }
                            }
                            HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f))
                        }
                    }
                }
            }

            else -> if (annotations.isEmpty()) {
                EmptyPanelText(stringResource(R.string.panel_notes_empty))
            } else {
                Column(modifier = Modifier.fillMaxSize()) {
                    Row(modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 8.dp), horizontalArrangement = Arrangement.End) {
                        OutlinedButton(onClick = onExportMarkdown, shape = RoundedCornerShape(4.dp)) {
                            Text(stringResource(R.string.panel_export_markdown), color = MaterialTheme.colorScheme.onSurface)
                        }
                    }
                    LazyColumn(modifier = Modifier.weight(1f)) {
                        items(annotations, key = { it.id }) { ann ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onJumpToAnchor(ann.chapterIndex, ann.paragraphId) }
                                    .padding(vertical = 10.dp),
                                verticalAlignment = Alignment.Top
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("\"${ann.selectedText}\"", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface, maxLines = 3, overflow = TextOverflow.Ellipsis)
                                    if (ann.noteText.isNotBlank()) {
                                        Spacer(modifier = Modifier.height(4.dp))
                                        Text(ann.noteText, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                    Spacer(modifier = Modifier.height(3.dp))
                                    Text(stringResource(R.string.panel_page_tag, ann.pdfPage + 1), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                IconButton(onClick = { onDeleteAnnotation(ann.id) }) {
                                    Icon(Icons.Default.Delete, contentDescription = stringResource(R.string.action_delete), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                            HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EmptyPanelText(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 16.dp))
}

@Composable
private fun PassageActionSheetContent(
    selection: PassageSelectionRequest,
    canOpenOriginalPdf: Boolean,
    onSaveHighlight: (colorKey: String, note: String) -> Unit,
    onCopy: () -> Unit,
    onLookupDictionary: () -> Unit,
    onOpenOriginalPdf: () -> Unit
) {
    var chosenColor by remember { mutableStateOf("OCHRE") }
    var noteText by remember { mutableStateOf("") }
    val colorChoices = listOf(
        Triple("OCHRE", stringResource(R.string.color_ochre), Color(0xFFD0A556)),
        Triple("SAGE", stringResource(R.string.color_sage), Color(0xFF7A9E7E)),
        Triple("SLATE", stringResource(R.string.color_slate), Color(0xFF728AA2)),
        Triple("TERRACOTTA", stringResource(R.string.color_terracotta), Color(0xFFBA725C))
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 8.dp)
            .navigationBarsPadding()
    ) {
        Text(stringResource(R.string.selection_sheet_title), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
        Spacer(modifier = Modifier.height(6.dp))
        Text("\"${selection.text}\"", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 3, overflow = TextOverflow.Ellipsis)
        Spacer(modifier = Modifier.height(14.dp))
        Text(stringResource(R.string.selection_highlight_label), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(modifier = Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            colorChoices.forEach { (key, label, swatch) ->
                val selected = chosenColor == key
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .selectable(selected = selected, role = Role.RadioButton) { chosenColor = key },
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(22.dp)
                            .clip(RoundedCornerShape(3.dp))
                            .background(swatch.copy(alpha = if (selected) 0.85f else 0.40f))
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(label, style = MaterialTheme.typography.bodySmall, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        Spacer(modifier = Modifier.height(12.dp))
        OutlinedTextField(
            value = noteText,
            onValueChange = { noteText = it },
            placeholder = { Text(stringResource(R.string.selection_note_hint)) },
            modifier = Modifier.fillMaxWidth(),
            maxLines = 3
        )
        Spacer(modifier = Modifier.height(12.dp))
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = { onSaveHighlight(chosenColor, noteText) },
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(4.dp),
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary, contentColor = MaterialTheme.colorScheme.onPrimary)
            ) {
                Text(stringResource(R.string.selection_save_highlight))
            }
            OutlinedButton(onClick = onCopy, shape = RoundedCornerShape(4.dp)) {
                Text(stringResource(R.string.action_copy), color = MaterialTheme.colorScheme.onSurface)
            }
        }
        Spacer(modifier = Modifier.height(6.dp))
        TextButton(onClick = onLookupDictionary, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.selection_lookup_dictionary), color = MaterialTheme.colorScheme.secondary)
        }
        if (canOpenOriginalPdf) {
            TextButton(onClick = onOpenOriginalPdf, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.selection_open_original), color = MaterialTheme.colorScheme.secondary)
            }
        }
        Spacer(modifier = Modifier.height(8.dp))
    }
}

@Composable
private fun ZoomableAssetOverlay(
    imageFile: File,
    caption: String,
    preferences: ReaderPreferences,
    onDismiss: () -> Unit
) {
    val maxDimension = with(LocalDensity.current) { (LocalConfiguration.current.screenWidthDp.dp.roundToPx() * 2).coerceIn(1200, 2600) }
    var bitmap by remember(imageFile.absolutePath) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(imageFile.absolutePath, maxDimension) {
        bitmap = withContext(Dispatchers.IO) { decodeSampled(imageFile, maxDimension) }
    }
    val zoom = rememberZoomPanState(imageFile.absolutePath)
    val paperBg = Color(preferences.paperTheme.bgHex)
    val paperFg = Color(preferences.paperTheme.fgHex)
    val matrix = remember(preferences.paperTheme, preferences.harmonizeFigures) {
        if (preferences.harmonizeFigures) ColorMatrix(buildPdfPaperColorMatrix(preferences.paperTheme).array) else ColorMatrix()
    }

    BackHandler { onDismiss() }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(paperBg)
            .blockUnderlyingTouches()
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
        ) {
            Row(modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp), horizontalArrangement = Arrangement.End) {
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Default.Close, contentDescription = stringResource(R.string.action_close), tint = paperFg)
                }
            }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .zoomPan(zoom),
                contentAlignment = Alignment.Center
            ) {
                val bmp = bitmap
                if (bmp == null) {
                    CircularProgressIndicator(color = paperFg, strokeWidth = 1.5.dp)
                } else {
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = caption,
                        contentScale = ContentScale.Fit,
                        colorFilter = ColorFilter.colorMatrix(matrix),
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(12.dp)
                            .graphicsLayer {
                                scaleX = zoom.scale
                                scaleY = zoom.scale
                                translationX = zoom.offset.x
                                translationY = zoom.offset.y
                            }
                    )
                }
            }
            if (caption.isNotBlank()) {
                HorizontalDivider(thickness = 0.5.dp, color = paperFg.copy(alpha = 0.14f))
                Text(caption, style = MaterialTheme.typography.bodySmall, color = paperFg.copy(alpha = 0.85f), modifier = Modifier.padding(horizontal = 18.dp, vertical = 12.dp))
            }
        }
        PaperLightOverlay(warmthLevel = preferences.warmthLevel, paperGrainLevel = preferences.paperGrainLevel)
    }
}

@Composable
private fun SyncDialogNavigationBar(isDark: Boolean, surfaceColor: Color) {
    val view = LocalView.current
    val argb = surfaceColor.toArgb()
    LaunchedEffect(view, isDark, argb) {
        val dialogWindow = (view.parent as? DialogWindowProvider)?.window ?: return@LaunchedEffect
        @Suppress("DEPRECATION")
        run {
            dialogWindow.navigationBarColor = argb
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            @Suppress("DEPRECATION")
            dialogWindow.navigationBarDividerColor = android.graphics.Color.TRANSPARENT
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            dialogWindow.isNavigationBarContrastEnforced = false
        }
        WindowCompat.getInsetsController(dialogWindow, view).isAppearanceLightNavigationBars = !isDark
    }
}

private fun decodeSampled(file: File, maxDimension: Int): Bitmap? {
    if (!file.isFile) return null
    return try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxDimension) sample *= 2
        BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample })
    } catch (_: Exception) {
        null
    }
}

private fun buildPrefsJson(p: ReaderPreferences): String = JSONObject().apply {
    put("theme", p.paperTheme.cssKey)
    put("font", p.fontFamily.cssKey)
    put("mode", p.flowMode.cssKey)
    put("fontSizeSp", p.fontSizeSp)
    put("lineHeight", p.lineHeight.toDouble())
    put("marginDp", p.horizontalMarginDp)
    put("justify", p.justifyWithHyphens)
    put("harmonizeFigures", p.harmonizeFigures)
    put("instantDictionary", p.instantDictionaryOnSelect)
}.toString()

private fun buildHighlightsJson(list: List<AnnotationEntity>): String {
    val arr = JSONArray()
    for (item in list) {
        arr.put(
            JSONObject().apply {
                put("id", item.id)
                put("paragraphId", item.paragraphId)
                put("selectedText", item.selectedText)
                put("colorKey", item.colorKey)
                put("start", item.startOffset)
                put("end", item.endOffset)
            }
        )
    }
    return arr.toString()
}
