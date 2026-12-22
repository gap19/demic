package io.github.gap19.demic.ui.reader

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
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
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.FormatSize
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.webkit.WebViewAssetLoader
import io.github.gap19.demic.R
import io.github.gap19.demic.core.model.DemicManifest
import io.github.gap19.demic.core.model.ReferenceEntry
import io.github.gap19.demic.data.AnnotationEntity
import io.github.gap19.demic.data.ArticleEntity
import io.github.gap19.demic.data.LibraryRepository
import io.github.gap19.demic.data.PaperTheme
import io.github.gap19.demic.data.ReaderFontFamily
import io.github.gap19.demic.data.ReaderPreferences
import io.github.gap19.demic.data.ReadingFlowMode
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.roundToInt

private data class PassageSelectionRequest(
    val anchorId: String,
    val pdfPage: Int,
    val text: String
)

private data class ZoomAssetRequest(
    val relPath: String,
    val caption: String
)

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

    var manifest by remember(article.id) { mutableStateOf<DemicManifest?>(null) }
    var currentChapterIndex by remember(article.id) { mutableIntStateOf(article.currentChapterIndex.coerceAtLeast(0)) }
    var pendingAnchor by remember(article.id) { mutableStateOf(article.currentAnchorId) }
    var pendingProgress by remember(article.id) { mutableFloatStateOf(article.currentProgressRatio) }

    var chromeVisible by remember { mutableStateOf(false) }
    var showAppearanceSheet by remember { mutableStateOf(false) }
    var showNavigationSheet by remember { mutableStateOf(false) }
    var showSearchBar by remember { mutableStateOf(false) }
    var showOriginalPdf by remember { mutableStateOf(false) }
    var originalPdfTargetPage by remember { mutableIntStateOf(article.currentPdfPage) }

    var activeCitations by remember { mutableStateOf<List<ReferenceEntry>>(emptyList()) }
    var activeSelection by remember { mutableStateOf<PassageSelectionRequest?>(null) }
    var activeZoomAsset by remember { mutableStateOf<ZoomAssetRequest?>(null) }

    var visiblePdfPage by remember(article.id) { mutableIntStateOf(article.currentPdfPage) }
    var visibleProgress by remember(article.id) { mutableFloatStateOf(article.currentProgressRatio) }
    var visibleAnchorId by remember(article.id) { mutableStateOf(article.currentAnchorId) }
    var remainingMinutes by remember { mutableIntStateOf(1) }

    var searchQuery by remember { mutableStateOf("") }
    var searchCurrent by remember { mutableIntStateOf(0) }
    var searchTotal by remember { mutableIntStateOf(0) }

    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var pageLoaded by remember { mutableStateOf(false) }
    var initialChapterDispatched by remember(article.id) { mutableStateOf(false) }
    var lastSavedSignature by remember(article.id) { mutableStateOf("") }

    val annotations by repository.observeAnnotations(article.id).collectAsState(initial = emptyList())

    BackHandler(enabled = !showOriginalPdf && activeZoomAsset == null) {
        when {
            showSearchBar -> {
                showSearchBar = false
                searchQuery = ""
                webViewRef?.evaluateJavascript("window.DemicReader && window.DemicReader.clearSearch();", null)
            }
            chromeVisible -> {
                chromeVisible = false
            }
            else -> onBack()
        }
    }

    LaunchedEffect(article.id) {
        manifest = repository.loadManifest(article)
    }

    val paperBg = Color(preferences.paperTheme.bgHex)
    val paperFg = Color(preferences.paperTheme.fgHex)
    val paperMuted = Color(preferences.paperTheme.mutedHex)
    val paperAccent = Color(preferences.paperTheme.accentHex)

    // Listen to physical volume button page turn events
    LaunchedEffect(volumePageTurnEvents, preferences.flowMode, showOriginalPdf) {
        volumePageTurnEvents.collect { dir ->
            if (!showOriginalPdf && preferences.flowMode == ReadingFlowMode.PAGINATED) {
                val js = if (dir > 0) "window.DemicReader && window.DemicReader.nextPage();" else "window.DemicReader && window.DemicReader.prevPage();"
                webViewRef?.evaluateJavascript(js, null)
            }
        }
    }

    // Push live preferences to WebView only after initial chapter load completes
    LaunchedEffect(preferences, pageLoaded, initialChapterDispatched) {
        if (!pageLoaded || !initialChapterDispatched) return@LaunchedEffect
        val wv = webViewRef ?: return@LaunchedEffect
        val prefsJson = buildPrefsJson(preferences)
        wv.evaluateJavascript("window.DemicReader && window.DemicReader.applyPreferences($prefsJson);", null)
    }

    // Load chapter HTML atomically with initial preferences to prevent layout race conditions
    LaunchedEffect(manifest, currentChapterIndex, pageLoaded) {
        val m = manifest ?: return@LaunchedEffect
        if (!pageLoaded) return@LaunchedEffect
        val wv = webViewRef ?: return@LaunchedEffect
        val chapter = m.chapters.getOrNull(currentChapterIndex) ?: m.chapters.firstOrNull() ?: return@LaunchedEffect
        val rawHtml = repository.loadChapterHtml(article, chapter.htmlFile)
        val rewrittenHtml = rawHtml
            .replace("src=\"assets/", "src=\"https://appassets.androidplatform.net/article/assets/")
            .replace("data-zoom-src=\"assets/", "data-zoom-src=\"https://appassets.androidplatform.net/article/assets/")

        val chHighlights = buildHighlightsJson(annotations.filter { it.chapterIndex == currentChapterIndex })
        val prefsJson = buildPrefsJson(preferences)
        val escapedHtml = JSONObject.quote(rewrittenHtml)
        val escapedAnchor = JSONObject.quote(pendingAnchor)
        val escapedHl = JSONObject.quote(chHighlights)

        wv.evaluateJavascript(
            "window.DemicReader && window.DemicReader.loadChapter($escapedHtml, ${chapter.wordCount}, $pendingProgress, $escapedAnchor, $escapedHl, $prefsJson);",
            null
        )
        initialChapterDispatched = true
        pendingAnchor = ""
        pendingProgress = 0f
    }

    // Re-apply highlights when user adds or deletes an annotation in the current chapter
    LaunchedEffect(annotations, pageLoaded, currentChapterIndex) {
        if (!pageLoaded) return@LaunchedEffect
        val wv = webViewRef ?: return@LaunchedEffect
        val chHighlights = buildHighlightsJson(annotations.filter { it.chapterIndex == currentChapterIndex })
        val escapedHl = JSONObject.quote(chHighlights)
        wv.evaluateJavascript("window.DemicReader && window.DemicReader.applyHighlights($escapedHl);", null)
    }

    if (showOriginalPdf && article.sourceFormat == "pdf") {
        OriginalPdfMirrorView(
            pdfFile = File(article.localSourcePath),
            initialPageIndex = originalPdfTargetPage,
            pageCount = article.pageCount,
            preferences = preferences,
            onCloseToReflow = { chosenPage ->
                showOriginalPdf = false
                val m = manifest
                if (m != null) {
                    val anchor = m.paragraphAnchors.firstOrNull { it.sourcePage >= chosenPage }
                        ?: m.paragraphAnchors.lastOrNull()
                    if (anchor != null) {
                        if (anchor.chapterIndex != currentChapterIndex) {
                            pendingAnchor = anchor.anchorId
                            currentChapterIndex = anchor.chapterIndex
                        } else {
                            webViewRef?.evaluateJavascript(
                                "window.DemicReader && window.DemicReader.jumpToAnchor(${JSONObject.quote(anchor.anchorId)});",
                                null
                            )
                        }
                    }
                }
            }
        )
        return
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
            fun onViewportState(
                pageIdx: Int,
                totalPages: Int,
                ratio: Float,
                anchorId: String,
                pdfPage: Int,
                remMin: Int
            ) {
                scope.launch {
                    visibleProgress = ratio.coerceIn(0f, 1f)
                    visibleAnchorId = anchorId
                    visiblePdfPage = pdfPage.coerceAtLeast(0)
                    remainingMinutes = remMin.coerceAtLeast(1)
                    val totalCh = manifest?.chapters?.size ?: 1
                    val pctBucket = (ratio.coerceIn(0f, 1f) * 100f).roundToInt()
                    val sig = "$currentChapterIndex|$anchorId|$pdfPage|$pctBucket"
                    if (sig != lastSavedSignature) {
                        lastSavedSignature = sig
                        repository.saveReadingPosition(
                            articleId = article.id,
                            chapterIndex = currentChapterIndex,
                            progressRatio = ratio,
                            anchorId = anchorId,
                            pdfPage = pdfPage,
                            totalChapters = totalCh
                        )
                    }
                }
            }

            @JavascriptInterface
            fun onBoundaryReached(direction: Int) {
                scope.launch {
                    val m = manifest ?: return@launch
                    val next = currentChapterIndex + direction
                    if (next in m.chapters.indices) {
                        pendingAnchor = ""
                        pendingProgress = if (direction < 0) 1f else 0f
                        currentChapterIndex = next
                    }
                }
            }

            @JavascriptInterface
            fun onToggleChrome() {
                scope.launch {
                    chromeVisible = !chromeVisible
                }
            }

            @JavascriptInterface
            fun onPinchFontSize(deltaSp: Int) {
                scope.launch {
                    onUpdatePreferences { cur ->
                        cur.copy(fontSizeSp = (cur.fontSizeSp + deltaSp).coerceIn(13, 30))
                    }
                }
            }

            @JavascriptInterface
            fun onCitationTap(refIdsCsv: String) {
                scope.launch {
                    val m = manifest ?: return@launch
                    val list = refIdsCsv.split(',')
                        .mapNotNull { id -> m.references[id.trim()] }
                    if (list.isNotEmpty()) {
                        activeCitations = list
                    }
                }
            }

            @JavascriptInterface
            fun onAssetRefTap(assetId: String) {
                scope.launch {
                    val m = manifest ?: return@launch
                    val fig = m.figures.firstOrNull { it.id == assetId }
                    if (fig != null) {
                        activeZoomAsset = ZoomAssetRequest(fig.imageFile, fig.caption)
                        return@launch
                    }
                    val tbl = m.tables.firstOrNull { it.id == assetId }
                    if (tbl != null) {
                        activeZoomAsset = ZoomAssetRequest(tbl.imageFile, tbl.caption)
                    }
                }
            }

            @JavascriptInterface
            fun onAssetZoom(srcUrl: String, caption: String) {
                scope.launch {
                    val rel = srcUrl.substringAfter("/article/", srcUrl)
                    activeZoomAsset = ZoomAssetRequest(rel, caption)
                }
            }

            @JavascriptInterface
            fun onPassageAction(anchorId: String, pdfPage: Int, selectedText: String) {
                scope.launch {
                    activeSelection = PassageSelectionRequest(anchorId, pdfPage, selectedText)
                }
            }

            @JavascriptInterface
            fun onSearchResults(currentIdx: Int, totalCount: Int) {
                scope.launch {
                    searchCurrent = currentIdx
                    searchTotal = totalCount
                }
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(paperBg)
    ) {
        val totalChapters = manifest?.chapters?.size ?: 1
        val overallPct = (((currentChapterIndex + visibleProgress) / totalChapters.coerceAtLeast(1)) * 100f)
            .roundToInt()
            .coerceIn(0, 100)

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
                    WebView(ctx).apply {
                        setBackgroundColor(android.graphics.Color.TRANSPARENT)
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = false
                        settings.blockNetworkLoads = true
                        settings.blockNetworkImage = true
                        settings.allowFileAccess = false
                        settings.allowContentAccess = false
                        settings.cacheMode = WebSettings.LOAD_NO_CACHE
                        settings.builtInZoomControls = false
                        settings.displayZoomControls = false

                        addJavascriptInterface(jsBridge, "DemicBridge")
                        webViewClient = object : WebViewClient() {
                            override fun shouldInterceptRequest(
                                view: WebView,
                                request: WebResourceRequest
                            ): WebResourceResponse? {
                                return assetLoader.shouldInterceptRequest(request.url)
                            }

                            override fun shouldOverrideUrlLoading(
                                view: WebView,
                                request: WebResourceRequest
                            ): Boolean = true

                            override fun onPageFinished(view: WebView, url: String) {
                                pageLoaded = true
                            }
                        }
                        loadUrl("https://appassets.androidplatform.net/assets/reader/reader.html")
                        webViewRef = this
                    }
                }
            )

            // Dedicated minimal Kindle-style footer that never overlaps body text
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.reader_footer_page_format, visiblePdfPage + 1, article.pageCount.coerceAtLeast(1)),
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

        // PaperLight grain + warm amber layer (non-intercepting)
        PaperLightOverlay(
            warmthLevel = preferences.warmthLevel,
            paperGrainLevel = preferences.paperGrainLevel
        )

        // Minimal editorial top chrome shown on center tap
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
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(onClick = {
                            showSearchBar = false
                            searchQuery = ""
                            webViewRef?.evaluateJavascript("window.DemicReader && window.DemicReader.clearSearch();", null)
                        }) {
                            Icon(Icons.Default.Close, contentDescription = stringResource(R.string.action_close), tint = paperFg)
                        }
                        BasicTextField(
                            value = searchQuery,
                            onValueChange = { q ->
                                searchQuery = q
                                webViewRef?.evaluateJavascript("window.DemicReader && window.DemicReader.search(${JSONObject.quote(q)});", null)
                            },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodyMedium.copy(color = paperFg),
                            cursorBrush = SolidColor(paperFg),
                            modifier = Modifier.weight(1f),
                            decorationBox = { inner ->
                                Box {
                                    if (searchQuery.isEmpty()) {
                                        Text(
                                            text = stringResource(R.string.reader_search_hint),
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = paperMuted
                                        )
                                    }
                                    inner()
                                }
                            }
                        )
                        if (searchQuery.length >= 2) {
                            Text(
                                text = if (searchTotal > 0) {
                                    stringResource(R.string.reader_search_matches, searchCurrent, searchTotal)
                                } else {
                                    stringResource(R.string.reader_search_no_matches)
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = paperMuted
                            )
                            IconButton(onClick = {
                                webViewRef?.evaluateJavascript("window.DemicReader && window.DemicReader.prevSearchHit();", null)
                            }) {
                                Icon(Icons.Default.KeyboardArrowUp, contentDescription = null, tint = paperFg)
                            }
                            IconButton(onClick = {
                                webViewRef?.evaluateJavascript("window.DemicReader && window.DemicReader.nextSearchHit();", null)
                            }) {
                                Icon(Icons.Default.KeyboardArrowDown, contentDescription = null, tint = paperFg)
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
                        IconButton(onClick = onBack) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.action_back), tint = paperFg)
                        }
                        Text(
                            text = article.title,
                            style = MaterialTheme.typography.titleSmall,
                            color = paperFg,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(onClick = { showSearchBar = true }) {
                            Icon(Icons.Default.Search, contentDescription = stringResource(R.string.action_search), tint = paperFg)
                        }
                        if (article.sourceFormat == "pdf") {
                            IconButton(onClick = {
                                originalPdfTargetPage = visiblePdfPage
                                showOriginalPdf = true
                            }) {
                                Icon(Icons.Default.Description, contentDescription = stringResource(R.string.reader_original_pdf), tint = paperFg)
                            }
                        }
                        IconButton(onClick = { showNavigationSheet = true }) {
                            Icon(Icons.AutoMirrored.Filled.List, contentDescription = stringResource(R.string.reader_contents), tint = paperFg)
                        }
                        IconButton(onClick = { showAppearanceSheet = true }) {
                            Icon(Icons.Default.FormatSize, contentDescription = stringResource(R.string.reader_typography), tint = paperFg)
                        }
                    }
                }
                HorizontalDivider(thickness = 0.5.dp, color = paperFg.copy(alpha = 0.14f))
            }
        }

        // Bottom chapter/progress scrub bar shown when chrome is active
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
                        onValueChange = { r ->
                            visibleProgress = r
                            webViewRef?.evaluateJavascript("window.DemicReader && window.DemicReader.jumpToProgress($r);", null)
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
                                onClick = {
                                    if (currentChapterIndex > 0) {
                                        pendingAnchor = ""
                                        pendingProgress = 0f
                                        currentChapterIndex--
                                    }
                                },
                                enabled = currentChapterIndex > 0
                            ) {
                                Text(stringResource(R.string.reader_chapter_prev), color = paperFg)
                            }
                            Text(
                                text = "${currentChapterIndex + 1} / $totalChapters",
                                style = MaterialTheme.typography.bodySmall,
                                color = paperMuted
                            )
                            TextButton(
                                onClick = {
                                    if (currentChapterIndex + 1 < totalChapters) {
                                        pendingAnchor = ""
                                        pendingProgress = 0f
                                        currentChapterIndex++
                                    }
                                },
                                enabled = currentChapterIndex + 1 < totalChapters
                            ) {
                                Text(stringResource(R.string.reader_chapter_next), color = paperFg)
                            }
                        }
                    }
                }
            }
        }
    }

    // Appearance and PaperLight Bottom Sheet
    if (showAppearanceSheet) {
        ModalBottomSheet(
            onDismissRequest = { showAppearanceSheet = false },
            containerColor = MaterialTheme.colorScheme.surface
        ) {
            AppearanceBottomSheetContent(
                preferences = preferences,
                onUpdate = onUpdatePreferences
            )
        }
    }

    // Navigation Sheet (Sections, Figures & Tables, Notes + Markdown export)
    if (showNavigationSheet) {
        val m = manifest
        if (m != null) {
            ModalBottomSheet(
                onDismissRequest = { showNavigationSheet = false },
                containerColor = MaterialTheme.colorScheme.surface
            ) {
                NavigationBottomSheetContent(
                    manifest = m,
                    annotations = annotations,
                    onJumpToAnchor = { chIdx, anchorId ->
                        showNavigationSheet = false
                        chromeVisible = false
                        if (chIdx != currentChapterIndex) {
                            pendingAnchor = anchorId
                            currentChapterIndex = chIdx
                        } else {
                            webViewRef?.evaluateJavascript(
                                "window.DemicReader && window.DemicReader.jumpToAnchor(${JSONObject.quote(anchorId)});",
                                null
                            )
                        }
                    },
                    onOpenAsset = { relPath, caption ->
                        showNavigationSheet = false
                        activeZoomAsset = ZoomAssetRequest(relPath, caption)
                    },
                    onDeleteAnnotation = { annId ->
                        scope.launch { repository.deleteAnnotation(annId) }
                    },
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
    }

    // Interactive Bibliographic Citation Sheet
    if (activeCitations.isNotEmpty()) {
        ModalBottomSheet(
            onDismissRequest = { activeCitations = emptyList() },
            containerColor = MaterialTheme.colorScheme.surface
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 8.dp)
                    .navigationBarsPadding()
            ) {
                Text(
                    text = stringResource(R.string.citation_sheet_title),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(modifier = Modifier.height(10.dp))
                HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.14f))
                Spacer(modifier = Modifier.height(10.dp))
                for (ref in activeCitations) {
                    Text(
                        text = ref.rawText,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = stringResource(R.string.panel_page_tag, ref.sourcePage + 1),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        TextButton(onClick = {
                            val targetAnchor = ref.anchorId
                            val chIdx = manifest?.paragraphAnchors?.firstOrNull { it.anchorId == targetAnchor }?.chapterIndex
                                ?: (manifest?.chapters?.lastIndex ?: 0)
                            activeCitations = emptyList()
                            if (chIdx != currentChapterIndex) {
                                pendingAnchor = targetAnchor
                                currentChapterIndex = chIdx
                            } else {
                                webViewRef?.evaluateJavascript(
                                    "window.DemicReader && window.DemicReader.jumpToAnchor(${JSONObject.quote(targetAnchor)});",
                                    null
                                )
                            }
                        }) {
                            Text(
                                text = stringResource(R.string.citation_jump_references),
                                color = MaterialTheme.colorScheme.secondary
                            )
                        }
                    }
                    HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.10f))
                    Spacer(modifier = Modifier.height(8.dp))
                }
            }
        }
    }

    // Passage Highlight, Note, Copy, and Original PDF Jump Sheet
    activeSelection?.let { sel ->
        ModalBottomSheet(
            onDismissRequest = { activeSelection = null },
            containerColor = MaterialTheme.colorScheme.surface
        ) {
            PassageActionSheetContent(
                selection = sel,
                canOpenOriginalPdf = article.sourceFormat == "pdf",
                onSaveHighlight = { colorKey, note ->
                    scope.launch {
                        repository.addAnnotation(
                            articleId = article.id,
                            chapterIndex = currentChapterIndex,
                            paragraphId = sel.anchorId,
                            pdfPage = sel.pdfPage,
                            selectedText = sel.text,
                            noteText = note,
                            colorKey = colorKey
                        )
                    }
                    activeSelection = null
                },
                onCopy = {
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("Demic", sel.text))
                    activeSelection = null
                },
                onOpenOriginalPdf = {
                    originalPdfTargetPage = sel.pdfPage
                    activeSelection = null
                    showOriginalPdf = true
                }
            )
        }
    }

    // High-resolution Zoomable Figure / Equation / Table Viewer
    activeZoomAsset?.let { asset ->
        ZoomableAssetOverlay(
            imageFile = File(article.cacheDirPath, asset.relPath),
            caption = asset.caption,
            preferences = preferences,
            onDismiss = { activeZoomAsset = null }
        )
    }
}

@Composable
private fun AppearanceBottomSheetContent(
    preferences: ReaderPreferences,
    onUpdate: ((ReaderPreferences) -> ReaderPreferences) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 8.dp)
            .navigationBarsPadding()
    ) {
        Text(
            text = stringResource(R.string.appearance_paper_theme),
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(10.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            val labels = mapOf(
                PaperTheme.CREAM to stringResource(R.string.theme_cream),
                PaperTheme.SEPIA to stringResource(R.string.theme_sepia),
                PaperTheme.EINK to stringResource(R.string.theme_eink),
                PaperTheme.NIGHT to stringResource(R.string.theme_night),
                PaperTheme.WHITE to stringResource(R.string.theme_white)
            )
            PaperTheme.entries.forEach { theme ->
                val selected = preferences.paperTheme == theme
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clickable { onUpdate { it.copy(paperTheme = theme) } },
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
                        Text(
                            text = "Aa",
                            style = MaterialTheme.typography.labelMedium,
                            color = Color(theme.fgHex),
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal
                        )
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
                        text = labels[theme].orEmpty().substringBefore(' '),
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
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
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

        Text(
            text = stringResource(R.string.appearance_font_family),
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(8.dp))
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            ReaderFontFamily.entries.forEach { family ->
                val sel = preferences.fontFamily == family
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onUpdate { it.copy(fontFamily = family) } }
                        .padding(vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = family.displayLabel,
                        style = MaterialTheme.typography.bodyMedium.copy(
                            fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Normal
                        ),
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
            label = "${stringResource(R.string.appearance_line_spacing)} (${String.format("%.2f", preferences.lineHeight)})",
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
        Text(
            text = stringResource(R.string.appearance_reading_mode),
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            val isPag = preferences.flowMode == ReadingFlowMode.PAGINATED
            OutlinedButton(
                onClick = { onUpdate { it.copy(flowMode = ReadingFlowMode.PAGINATED) } },
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(4.dp)
            ) {
                Text(
                    text = stringResource(R.string.appearance_mode_paginated),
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
                    text = stringResource(R.string.appearance_mode_scroll),
                    fontWeight = if (!isPag) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (!isPag) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        Spacer(modifier = Modifier.height(10.dp))
        ToggleOptionRow(
            label = stringResource(R.string.appearance_justify),
            checked = preferences.justifyWithHyphens,
            onCheckedChange = { c -> onUpdate { it.copy(justifyWithHyphens = c) } }
        )
        ToggleOptionRow(
            label = stringResource(R.string.appearance_harmonize_figures),
            checked = preferences.harmonizeFigures,
            onCheckedChange = { c -> onUpdate { it.copy(harmonizeFigures = c) } }
        )
        Spacer(modifier = Modifier.height(12.dp))
    }
}

@Composable
private fun LabeledSlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onChange: (Float) -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(text = label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Slider(value = value.coerceIn(range.start, range.endInclusive), onValueChange = onChange, valueRange = range)
    }
}

@Composable
private fun ToggleOptionRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f)
        )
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
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(20.dp)
        ) {
            val tabs = listOf(
                stringResource(R.string.panel_tab_toc),
                stringResource(R.string.panel_tab_assets),
                stringResource(R.string.panel_tab_notes)
            )
            tabs.forEachIndexed { idx, label ->
                Column(
                    modifier = Modifier
                        .clickable { selectedTab = idx }
                        .padding(vertical = 6.dp)
                ) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.titleSmall.copy(
                            fontWeight = if (selectedTab == idx) FontWeight.SemiBold else FontWeight.Normal
                        ),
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
            0 -> {
                if (manifest.toc.isEmpty()) {
                    Text(
                        text = stringResource(R.string.panel_toc_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 16.dp)
                    )
                } else {
                    LazyColumn(modifier = Modifier.fillMaxSize()) {
                        items(manifest.toc, key = { it.id }) { entry ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onJumpToAnchor(entry.chapterIndex, entry.anchorId) }
                                    .padding(
                                        start = ((entry.level - 1).coerceAtLeast(0) * 14).dp,
                                        top = 10.dp,
                                        bottom = 10.dp
                                    ),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = entry.title,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.weight(1f),
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = stringResource(R.string.panel_page_tag, entry.sourcePage + 1),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f))
                        }
                    }
                }
            }

            1 -> {
                val combined = manifest.figures.map { Triple(it.label, it.caption, it.imageFile to it.sourcePage) } +
                    manifest.tables.map { Triple(it.label, it.caption, it.imageFile to it.sourcePage) }
                if (combined.isEmpty()) {
                    Text(
                        text = stringResource(R.string.panel_assets_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 16.dp)
                    )
                } else {
                    LazyColumn(modifier = Modifier.fillMaxSize()) {
                        items(combined) { (label, caption, imgAndPage) ->
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onOpenAsset(imgAndPage.first, caption.ifBlank { label }) }
                                    .padding(vertical = 10.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(label, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
                                    Text(
                                        stringResource(R.string.panel_page_tag, imgAndPage.second + 1),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                if (caption.isNotBlank()) {
                                    Spacer(modifier = Modifier.height(3.dp))
                                    Text(
                                        text = caption,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                            HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f))
                        }
                    }
                }
            }

            else -> {
                if (annotations.isEmpty()) {
                    Text(
                        text = stringResource(R.string.panel_notes_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 16.dp)
                    )
                } else {
                    Column(modifier = Modifier.fillMaxSize()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = 8.dp),
                            horizontalArrangement = Arrangement.End
                        ) {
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
                                        Text(
                                            text = "\"${ann.selectedText}\"",
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurface,
                                            maxLines = 3,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        if (ann.noteText.isNotBlank()) {
                                            Spacer(modifier = Modifier.height(4.dp))
                                            Text(
                                                text = ann.noteText,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        Spacer(modifier = Modifier.height(3.dp))
                                        Text(
                                            text = stringResource(R.string.panel_page_tag, ann.pdfPage + 1),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    IconButton(onClick = { onDeleteAnnotation(ann.id) }) {
                                        Icon(
                                            imageVector = Icons.Default.Delete,
                                            contentDescription = stringResource(R.string.action_delete),
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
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
}

@Composable
private fun PassageActionSheetContent(
    selection: PassageSelectionRequest,
    canOpenOriginalPdf: Boolean,
    onSaveHighlight: (colorKey: String, note: String) -> Unit,
    onCopy: () -> Unit,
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
        Text(
            text = stringResource(R.string.selection_sheet_title),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = "\"${selection.text}\"",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(modifier = Modifier.height(14.dp))

        Text(
            text = stringResource(R.string.selection_highlight_label),
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            colorChoices.forEach { (key, label, swatch) ->
                val selected = chosenColor == key
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clickable { chosenColor = key },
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
                    Text(
                        text = label,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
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
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                onClick = { onSaveHighlight(chosenColor, noteText) },
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(4.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary
                )
            ) {
                Text(stringResource(R.string.selection_save_highlight))
            }
            OutlinedButton(
                onClick = onCopy,
                shape = RoundedCornerShape(4.dp)
            ) {
                Text(stringResource(R.string.action_copy), color = MaterialTheme.colorScheme.onSurface)
            }
        }

        if (canOpenOriginalPdf) {
            Spacer(modifier = Modifier.height(6.dp))
            TextButton(
                onClick = onOpenOriginalPdf,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = stringResource(R.string.selection_open_original),
                    color = MaterialTheme.colorScheme.secondary
                )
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
    val bmp = remember(imageFile.absolutePath) {
        if (imageFile.isFile) BitmapFactory.decodeFile(imageFile.absolutePath)?.asImageBitmap() else null
    }
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    val paperBg = Color(preferences.paperTheme.bgHex)
    val paperFg = Color(preferences.paperTheme.fgHex)
    val matrix = remember(preferences.paperTheme, preferences.harmonizeFigures) {
        if (preferences.harmonizeFigures) {
            ColorMatrix(buildPdfPaperColorMatrix(preferences.paperTheme).array)
        } else {
            ColorMatrix()
        }
    }

    BackHandler {
        onDismiss()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(paperBg)
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.End
        ) {
            IconButton(onClick = onDismiss) {
                Icon(Icons.Default.Close, contentDescription = stringResource(R.string.action_close), tint = paperFg)
            }
        }
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .pointerInput(Unit) {
                    detectTransformGestures { _, pan, zoom, _ ->
                        val next = (scale * zoom).coerceIn(1f, 5f)
                        scale = next
                        offset = if (next <= 1.02f) Offset.Zero else offset + pan
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            if (bmp != null) {
                Image(
                    bitmap = bmp,
                    contentDescription = caption,
                    contentScale = ContentScale.Fit,
                    colorFilter = ColorFilter.colorMatrix(matrix),
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(12.dp)
                        .graphicsLayer {
                            scaleX = scale
                            scaleY = scale
                            translationX = offset.x
                            translationY = offset.y
                        }
                )
            }
        }
        if (caption.isNotBlank()) {
            HorizontalDivider(thickness = 0.5.dp, color = paperFg.copy(alpha = 0.14f))
            Text(
                text = caption,
                style = MaterialTheme.typography.bodySmall,
                color = paperFg.copy(alpha = 0.85f),
                modifier = Modifier.padding(horizontal = 18.dp, vertical = 12.dp)
            )
        }
    }
}

private fun buildPrefsJson(p: ReaderPreferences): String {
    return JSONObject().apply {
        put("theme", p.paperTheme.cssKey)
        put("font", p.fontFamily.cssKey)
        put("mode", p.flowMode.cssKey)
        put("fontSizeSp", p.fontSizeSp)
        put("lineHeight", p.lineHeight.toDouble())
        put("marginDp", p.horizontalMarginDp)
        put("justify", p.justifyWithHyphens)
        put("harmonizeFigures", p.harmonizeFigures)
    }.toString()
}

private fun buildHighlightsJson(list: List<AnnotationEntity>): String {
    val arr = JSONArray()
    for (item in list) {
        arr.put(
            JSONObject().apply {
                put("id", item.id)
                put("paragraphId", item.paragraphId)
                put("selectedText", item.selectedText)
                put("colorKey", item.colorKey)
            }
        )
    }
    return arr.toString()
}
