package io.github.gap19.demic

import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.core.content.IntentCompat
import androidx.core.view.WindowCompat
import io.github.gap19.demic.data.ArticleEntity
import io.github.gap19.demic.data.ImportFailure
import io.github.gap19.demic.data.LibraryRepository
import io.github.gap19.demic.data.ReaderPreferencesRepository
import io.github.gap19.demic.data.ReadingFlowMode
import io.github.gap19.demic.locale.AppLocaleManager
import io.github.gap19.demic.ui.library.ImportProgressState
import io.github.gap19.demic.ui.library.LibraryScreen
import io.github.gap19.demic.ui.reader.ReaderScreen
import io.github.gap19.demic.ui.settings.AboutScreen
import io.github.gap19.demic.ui.settings.SettingsScreen
import io.github.gap19.demic.ui.theme.DemicTheme
import io.github.gap19.demic.ui.theme.blendedPaperSurfaceArgb
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

private object RouteNames {
    const val LIBRARY = "library"
    const val READER = "reader"
    const val SETTINGS = "settings"
    const val ABOUT = "about"
}

class MainActivity : AppCompatActivity() {

    private lateinit var prefsRepo: ReaderPreferencesRepository
    private lateinit var libraryRepo: LibraryRepository

    /** Document shared with or opened by Demic that still awaits import. */
    private val pendingUri = MutableStateFlow<Uri?>(null)
    private val volumeTurnFlow = MutableSharedFlow<Int>(extraBufferCapacity = 8)

    @Volatile
    private var currentlyInReader: Boolean = false

    override fun onCreate(savedInstanceState: Bundle?) {
        prefsRepo = ReaderPreferencesRepository.getInstance(applicationContext)
        libraryRepo = LibraryRepository(applicationContext)
        AppLocaleManager.apply(prefsRepo.load().languagePreference)

        super.onCreate(savedInstanceState)
        val initialPrefs = prefsRepo.load()
        applySystemBars(
            darkBars = initialPrefs.paperTheme.isDark,
            surfaceArgb = blendedPaperSurfaceArgb(initialPrefs.paperTheme, initialPrefs.warmthLevel)
        )

        // A recreated activity (rotation, language change) must not import the launch document again.
        if (savedInstanceState == null) handleIncomingIntent(intent)

        setContent {
            val prefs by prefsRepo.state.collectAsState()
            val articlesFlow = remember { libraryRepo.observeArticles() }
            val articlesOrNull by articlesFlow.collectAsState(initial = null)
            val articles = articlesOrNull.orEmpty()
            val incoming by pendingUri.collectAsState()
            val scope = rememberCoroutineScope()

            var routeName by rememberSaveable { mutableStateOf(RouteNames.LIBRARY) }
            var openArticleId by rememberSaveable { mutableStateOf<String?>(null) }
            var lastOpened by remember { mutableStateOf<ArticleEntity?>(null) }
            var importProgress by remember { mutableStateOf<ImportProgressState?>(null) }
            var importJob by remember { mutableStateOf<Job?>(null) }
            var importError by remember { mutableStateOf<String?>(null) }

            val activeReader = routeName == RouteNames.READER && openArticleId != null
            val systemDark = isSystemInDarkTheme()
            val darkChrome = if (activeReader) prefs.paperTheme.isDark else prefs.paperTheme.isDark || systemDark
            val windowSurfaceArgb = when {
                activeReader -> blendedPaperSurfaceArgb(prefs.paperTheme, prefs.warmthLevel)
                darkChrome && !prefs.paperTheme.isDark -> 0xFF141312.toInt()
                else -> prefs.paperTheme.bgHex.toInt()
            }

            LaunchedEffect(activeReader) { currentlyInReader = activeReader }

            BackHandler(enabled = routeName != RouteNames.LIBRARY && !activeReader) {
                routeName = RouteNames.LIBRARY
            }

            // Synchronize system bars, window surface, brightness, and keep-screen-on state.
            LaunchedEffect(darkChrome, windowSurfaceArgb, prefs.customBrightness, prefs.keepScreenOn, activeReader) {
                applySystemBars(darkBars = darkChrome, surfaceArgb = windowSurfaceArgb)

                val lp = window.attributes
                lp.screenBrightness = if (activeReader && prefs.customBrightness >= 0f) {
                    prefs.customBrightness.coerceIn(0.05f, 1f)
                } else {
                    WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                }
                window.attributes = lp

                if (activeReader && prefs.keepScreenOn) {
                    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                } else {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
            }

            fun openReader(article: ArticleEntity) {
                lastOpened = article
                openArticleId = article.id
                routeName = RouteNames.READER
            }

            fun runImport(
                openWhenDone: Boolean = true,
                block: suspend (onProgress: (Int, Int) -> Unit) -> ArticleEntity
            ) {
                importJob?.cancel()
                importProgress = ImportProgressState(0, 1)
                importJob = scope.launch {
                    try {
                        val imported = block { cur, tot -> importProgress = ImportProgressState(cur, tot) }
                        if (openWhenDone) openReader(imported)
                    } catch (e: CancellationException) {
                        // Cancelled by the reader; partial files are removed by the repository.
                    } catch (e: Exception) {
                        importError = describeImportFailure(e)
                    } finally {
                        if (importJob == coroutineContext[Job]) {
                            importProgress = null
                            importJob = null
                        }
                    }
                }
            }

            LaunchedEffect(incoming) {
                val uri = incoming ?: return@LaunchedEffect
                pendingUri.value = null
                openArticleId = null
                lastOpened = null
                routeName = RouteNames.LIBRARY
                val targetProfile = prefs.defaultImportProfile
                runImport { progress -> libraryRepo.importFromUri(uri, targetProfile, progress) }
            }

            val filePickerLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.OpenDocument()
            ) { uri ->
                if (uri != null) {
                    val targetProfile = prefs.defaultImportProfile
                    runImport { progress -> libraryRepo.importFromUri(uri, targetProfile, progress) }
                }
            }

            val targetId = openArticleId
            val resolvedArticle = targetId?.let { id ->
                articles.firstOrNull { it.id == id } ?: lastOpened?.takeIf { it.id == id }
            }

            // A saved route may point to a document removed in the meantime.
            LaunchedEffect(routeName, targetId, articlesOrNull != null, resolvedArticle == null) {
                if (routeName == RouteNames.READER && articlesOrNull != null && resolvedArticle == null) {
                    if (targetId != null) importError = getString(R.string.library_article_missing)
                    openArticleId = null
                    routeName = RouteNames.LIBRARY
                }
            }

            DemicTheme(paperTheme = prefs.paperTheme, dark = darkChrome) {
                when (routeName) {
                    RouteNames.LIBRARY -> {
                        LibraryScreen(
                            articles = articles,
                            importProgress = importProgress,
                            selectedImportProfile = prefs.defaultImportProfile,
                            onSelectImportProfile = { chosen ->
                                prefsRepo.update { it.copy(defaultImportProfile = chosen) }
                            },
                            errorMessage = importError,
                            onDismissError = { importError = null },
                            onImportClick = {
                                filePickerLauncher.launch(arrayOf("application/pdf", "application/epub+zip"))
                            },
                            onCancelImport = {
                                importJob?.cancel()
                                importJob = null
                                importProgress = null
                            },
                            onLoadSampleClick = {
                                runImport { progress -> libraryRepo.importBuiltInSample(progress) }
                            },
                            onOpenArticle = { article -> openReader(article) },
                            onUpdateStatus = { article, status ->
                                scope.launch { libraryRepo.updateStatus(article.id, status) }
                            },
                            onReprocessArticle = { article, profile ->
                                runImport(openWhenDone = false) { progress ->
                                    libraryRepo.reprocessArticle(article, profile, progress)
                                }
                            },
                            onDeleteArticle = { article ->
                                scope.launch { libraryRepo.deleteArticle(article) }
                            },
                            onOpenSettings = { routeName = RouteNames.SETTINGS },
                            onOpenAbout = { routeName = RouteNames.ABOUT }
                        )
                    }

                    RouteNames.READER -> {
                        if (targetId != null && resolvedArticle != null) {
                            key(targetId) {
                                val stableInitialArticle = remember(targetId) { resolvedArticle }
                                ReaderScreen(
                                    article = stableInitialArticle,
                                    repository = libraryRepo,
                                    preferences = prefs,
                                    volumePageTurnEvents = volumeTurnFlow,
                                    onUpdatePreferences = { transform -> prefsRepo.update(transform) },
                                    onBack = {
                                        openArticleId = null
                                        lastOpened = null
                                        routeName = RouteNames.LIBRARY
                                    }
                                )
                            }
                        }
                    }

                    RouteNames.SETTINGS -> {
                        SettingsScreen(
                            preferences = prefs,
                            onLanguageSelected = { langPref ->
                                prefsRepo.updateNow { it.copy(languagePreference = langPref) }
                                AppLocaleManager.apply(langPref)
                            },
                            onUpdatePreferences = { transform -> prefsRepo.update(transform) },
                            onBack = { routeName = RouteNames.LIBRARY }
                        )
                    }

                    RouteNames.ABOUT -> {
                        AboutScreen(
                            onBack = { routeName = RouteNames.LIBRARY }
                        )
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun applySystemBars(darkBars: Boolean, surfaceArgb: Int) {
        val statusStyle = if (darkBars) {
            SystemBarStyle.dark(Color.TRANSPARENT)
        } else {
            SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
        }
        val navStyle = if (darkBars) {
            SystemBarStyle.dark(surfaceArgb)
        } else {
            SystemBarStyle.light(surfaceArgb, surfaceArgb)
        }
        enableEdgeToEdge(statusBarStyle = statusStyle, navigationBarStyle = navStyle)
        window.setBackgroundDrawable(ColorDrawable(surfaceArgb))
        window.decorView.setBackgroundColor(surfaceArgb)
        @Suppress("DEPRECATION")
        run {
            window.statusBarColor = Color.TRANSPARENT
            window.navigationBarColor = surfaceArgb
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            @Suppress("DEPRECATION")
            window.navigationBarDividerColor = surfaceArgb
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            @Suppress("DEPRECATION")
            window.isStatusBarContrastEnforced = false
            window.isNavigationBarContrastEnforced = false
        }
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.isAppearanceLightStatusBars = !darkBars
        controller.isAppearanceLightNavigationBars = !darkBars
    }

    private fun handleIncomingIntent(intent: Intent?) {
        val uri: Uri? = when (intent?.action) {
            Intent.ACTION_VIEW -> intent.data
            Intent.ACTION_SEND -> IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
            else -> null
        }
        if (uri != null && uri.scheme == "content") pendingUri.value = uri
    }

    private fun describeImportFailure(e: Throwable): String {
        val reason = (e as? ImportFailure)?.reason
        return getString(
            when (reason) {
                ImportFailure.Reason.ENCRYPTED -> R.string.import_error_encrypted
                ImportFailure.Reason.ACCESS_DENIED -> R.string.import_error_access
                ImportFailure.Reason.UNREADABLE -> R.string.import_error_unreadable
                ImportFailure.Reason.TOO_LARGE -> R.string.import_error_too_large
                ImportFailure.Reason.GENERIC, null -> R.string.library_import_error
            }
        )
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val prefs = prefsRepo.state.value
        if (currentlyInReader &&
            prefs.volumeKeysTurnPage &&
            prefs.flowMode == ReadingFlowMode.PAGINATED
        ) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_VOLUME_DOWN -> {
                    if (event.action == KeyEvent.ACTION_DOWN) volumeTurnFlow.tryEmit(1)
                    return true
                }
                KeyEvent.KEYCODE_VOLUME_UP -> {
                    if (event.action == KeyEvent.ACTION_DOWN) volumeTurnFlow.tryEmit(-1)
                    return true
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }
}
