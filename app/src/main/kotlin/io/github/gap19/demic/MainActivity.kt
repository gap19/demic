package io.github.gap19.demic

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.core.view.WindowCompat
import io.github.gap19.demic.data.ArticleEntity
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
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch

private sealed class DemicRoute {
    data object Library : DemicRoute()
    data class Reader(val article: ArticleEntity) : DemicRoute()
    data object Settings : DemicRoute()
    data object About : DemicRoute()
}

class MainActivity : AppCompatActivity() {

    private lateinit var prefsRepo: ReaderPreferencesRepository
    private lateinit var libraryRepo: LibraryRepository

    private val incomingUriFlow = MutableSharedFlow<Uri>(extraBufferCapacity = 4)
    private val volumeTurnFlow = MutableSharedFlow<Int>(extraBufferCapacity = 8)
    private var currentlyInReader: Boolean = false

    override fun onCreate(savedInstanceState: Bundle?) {
        prefsRepo = ReaderPreferencesRepository(applicationContext)
        libraryRepo = LibraryRepository(applicationContext)
        AppLocaleManager.apply(prefsRepo.load().languagePreference)

        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        handleIncomingIntent(intent)

        setContent {
            val prefs by prefsRepo.state.collectAsState()
            val articles by libraryRepo.observeArticles().collectAsState(initial = emptyList())
            val scope = rememberCoroutineScope()

            var route by remember { mutableStateOf<DemicRoute>(DemicRoute.Library) }
            var importProgress by remember { mutableStateOf<ImportProgressState?>(null) }
            var importError by remember { mutableStateOf<String?>(null) }

            val activeReader = route is DemicRoute.Reader
            currentlyInReader = activeReader

            // Synchronize system bars, window brightness, and keep-screen-on state
            LaunchedEffect(prefs.paperTheme, prefs.customBrightness, prefs.keepScreenOn, activeReader) {
                val controller = WindowCompat.getInsetsController(window, window.decorView)
                controller.isAppearanceLightStatusBars = !prefs.paperTheme.isDark
                controller.isAppearanceLightNavigationBars = !prefs.paperTheme.isDark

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

            fun triggerUriImport(uri: Uri) {
                scope.launch {
                    importProgress = ImportProgressState(1, 2)
                    try {
                        val imported = libraryRepo.importFromUri(uri) { cur, tot ->
                            importProgress = ImportProgressState(cur, tot)
                        }
                        importProgress = null
                        route = DemicRoute.Reader(imported)
                    } catch (e: Exception) {
                        importProgress = null
                        importError = getString(R.string.library_import_error, e.message ?: e::class.java.simpleName)
                    }
                }
            }

            LaunchedEffect(Unit) {
                incomingUriFlow.collect { uri ->
                    triggerUriImport(uri)
                }
            }

            val filePickerLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.OpenDocument()
            ) { uri ->
                if (uri != null) {
                    triggerUriImport(uri)
                }
            }

            DemicTheme(paperTheme = prefs.paperTheme) {
                when (val current = route) {
                    DemicRoute.Library -> {
                        LibraryScreen(
                            articles = articles,
                            importProgress = importProgress,
                            errorMessage = importError,
                            onDismissError = { importError = null },
                            onImportClick = {
                                filePickerLauncher.launch(arrayOf("application/pdf", "application/epub+zip"))
                            },
                            onLoadSampleClick = {
                                scope.launch {
                                    importProgress = ImportProgressState(1, 2)
                                    try {
                                        val sample = libraryRepo.importBuiltInSample { cur, tot ->
                                            importProgress = ImportProgressState(cur, tot)
                                        }
                                        importProgress = null
                                        route = DemicRoute.Reader(sample)
                                    } catch (e: Exception) {
                                        importProgress = null
                                        importError = getString(R.string.library_import_error, e.message ?: "Error")
                                    }
                                }
                            },
                            onOpenArticle = { article ->
                                route = DemicRoute.Reader(article)
                            },
                            onUpdateStatus = { article, status ->
                                scope.launch { libraryRepo.updateStatus(article.id, status) }
                            },
                            onDeleteArticle = { article ->
                                scope.launch { libraryRepo.deleteArticle(article) }
                            },
                            onOpenSettings = { route = DemicRoute.Settings },
                            onOpenAbout = { route = DemicRoute.About }
                        )
                    }

                    is DemicRoute.Reader -> {
                        val latestArticle = articles.firstOrNull { it.id == current.article.id } ?: current.article
                        ReaderScreen(
                            article = latestArticle,
                            repository = libraryRepo,
                            preferences = prefs,
                            volumePageTurnEvents = volumeTurnFlow,
                            onUpdatePreferences = { transform -> prefsRepo.update(transform) },
                            onBack = { route = DemicRoute.Library }
                        )
                    }

                    DemicRoute.Settings -> {
                        SettingsScreen(
                            preferences = prefs,
                            onLanguageSelected = { langPref ->
                                prefsRepo.update { it.copy(languagePreference = langPref) }
                                AppLocaleManager.apply(langPref)
                            },
                            onUpdatePreferences = { transform -> prefsRepo.update(transform) },
                            onBack = { route = DemicRoute.Library }
                        )
                    }

                    DemicRoute.About -> {
                        AboutScreen(
                            onBack = { route = DemicRoute.Library }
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

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent?.action == Intent.ACTION_VIEW) {
            intent.data?.let { uri ->
                incomingUriFlow.tryEmit(uri)
            }
        }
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
