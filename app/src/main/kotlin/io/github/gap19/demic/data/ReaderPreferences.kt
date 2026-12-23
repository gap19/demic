package io.github.gap19.demic.data

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import io.github.gap19.demic.core.model.ReflowProfile
import io.github.gap19.demic.locale.LanguagePreference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

enum class PaperTheme(
    val cssKey: String,
    val bgHex: Long,
    val fgHex: Long,
    val mutedHex: Long,
    val accentHex: Long,
    val isDark: Boolean
) {
    CREAM("cream", 0xFFF6EFE2, 0xFF231F1C, 0xFF655C53, 0xFF6E472B, false),
    SEPIA("sepia", 0xFFEADBC2, 0xFF2A2118, 0xFF6C5A47, 0xFF6A3E20, false),
    EINK("eink", 0xFFEAEAE6, 0xFF1E1E1C, 0xFF5A5A55, 0xFF3A3A36, false),
    NIGHT("night", 0xFF11100E, 0xFFD8CFC2, 0xFF988F83, 0xFFC09A70, true),
    WHITE("white", 0xFFFAF9F6, 0xFF1A1918, 0xFF5F5C58, 0xFF5C3D28, false);

    companion object {
        fun fromKey(key: String?): PaperTheme = entries.firstOrNull { it.cssKey == key } ?: CREAM
    }
}

enum class ReaderFontFamily(val cssKey: String, val displayLabel: String) {
    LITERATA("literata", "Literata"),
    SOURCE_SERIF("source_serif", "Source Serif 4"),
    INTER("inter", "Inter"),
    ATKINSON("atkinson", "Atkinson Hyperlegible");

    companion object {
        fun fromKey(key: String?): ReaderFontFamily = entries.firstOrNull { it.cssKey == key } ?: LITERATA
    }
}

enum class ReadingFlowMode(val cssKey: String) {
    PAGINATED("paginated"),
    SCROLL("scroll");

    companion object {
        fun fromKey(key: String?): ReadingFlowMode = entries.firstOrNull { it.cssKey == key } ?: PAGINATED
    }
}

data class ReaderPreferences(
    val languagePreference: LanguagePreference = LanguagePreference.FOLLOW_DEVICE,
    val paperTheme: PaperTheme = PaperTheme.CREAM,
    val warmthLevel: Float = 0.14f,
    val paperGrainLevel: Float = 0.03f,
    val customBrightness: Float = -1f,
    val fontFamily: ReaderFontFamily = ReaderFontFamily.LITERATA,
    val fontSizeSp: Int = 18,
    val lineHeight: Float = 1.58f,
    val horizontalMarginDp: Int = 18,
    val justifyWithHyphens: Boolean = true,
    val flowMode: ReadingFlowMode = ReadingFlowMode.PAGINATED,
    val harmonizeFigures: Boolean = true,
    val volumeKeysTurnPage: Boolean = true,
    val keepScreenOn: Boolean = true,
    val defaultImportProfile: ReflowProfile = ReflowProfile.AUTO,
    val instantDictionaryOnSelect: Boolean = true
)

/**
 * Process-wide preference store. State updates are immediate; disk writes are debounced
 * so continuous slider gestures do not trigger a write per frame.
 */
class ReaderPreferencesRepository private constructor(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences("demic_reader_prefs", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(readFromDisk())
    val state: StateFlow<ReaderPreferences> = _state.asStateFlow()

    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var pendingWrite: Job? = null

    fun load(): ReaderPreferences = _state.value

    @Synchronized
    fun update(transform: (ReaderPreferences) -> ReaderPreferences): ReaderPreferences {
        val next = transform(_state.value)
        if (next == _state.value) return next
        _state.value = next
        pendingWrite?.cancel()
        pendingWrite = ioScope.launch {
            delay(WRITE_DEBOUNCE_MS)
            writeToDisk(next)
        }
        return next
    }

    /** Persists immediately (used for choices that recreate the Activity, such as language). */
    @Synchronized
    fun updateNow(transform: (ReaderPreferences) -> ReaderPreferences): ReaderPreferences {
        val next = transform(_state.value)
        _state.value = next
        pendingWrite?.cancel()
        writeToDisk(next, commit = true)
        return next
    }

    private fun readFromDisk(): ReaderPreferences = ReaderPreferences(
        languagePreference = LanguagePreference.fromKey(prefs.getString("lang", null)),
        paperTheme = PaperTheme.fromKey(prefs.getString("paper_theme", null)),
        warmthLevel = prefs.getFloat("warmth", 0.14f).coerceIn(0f, 1f),
        paperGrainLevel = prefs.getFloat("grain", 0.03f).coerceIn(0f, 0.08f),
        customBrightness = prefs.getFloat("brightness", -1f),
        fontFamily = ReaderFontFamily.fromKey(prefs.getString("font_family", null)),
        fontSizeSp = prefs.getInt("font_size", 18).coerceIn(13, 30),
        lineHeight = prefs.getFloat("line_height", 1.58f).coerceIn(1.30f, 2.0f),
        horizontalMarginDp = prefs.getInt("margin_dp", 18).coerceIn(10, 36),
        justifyWithHyphens = prefs.getBoolean("justify", true),
        flowMode = ReadingFlowMode.fromKey(prefs.getString("flow_mode", null)),
        harmonizeFigures = prefs.getBoolean("harmonize_figures", true),
        volumeKeysTurnPage = prefs.getBoolean("volume_keys", true),
        keepScreenOn = prefs.getBoolean("keep_screen_on", true),
        defaultImportProfile = ReflowProfile.fromKey(prefs.getString("default_import_profile", null)),
        instantDictionaryOnSelect = prefs.getBoolean("instant_dictionary", true)
    )

    @SuppressLint("ApplySharedPref") // updateNow() must persist before the activity is recreated.
    private fun writeToDisk(p: ReaderPreferences, commit: Boolean = false) {
        val editor = prefs.edit()
            .putString("lang", p.languagePreference.storageKey)
            .putString("paper_theme", p.paperTheme.cssKey)
            .putFloat("warmth", p.warmthLevel)
            .putFloat("grain", p.paperGrainLevel)
            .putFloat("brightness", p.customBrightness)
            .putString("font_family", p.fontFamily.cssKey)
            .putInt("font_size", p.fontSizeSp)
            .putFloat("line_height", p.lineHeight)
            .putInt("margin_dp", p.horizontalMarginDp)
            .putBoolean("justify", p.justifyWithHyphens)
            .putString("flow_mode", p.flowMode.cssKey)
            .putBoolean("harmonize_figures", p.harmonizeFigures)
            .putBoolean("volume_keys", p.volumeKeysTurnPage)
            .putBoolean("keep_screen_on", p.keepScreenOn)
            .putString("default_import_profile", p.defaultImportProfile.storageKey)
            .putBoolean("instant_dictionary", p.instantDictionaryOnSelect)
        if (commit) editor.commit() else editor.apply()
    }

    companion object {
        private const val WRITE_DEBOUNCE_MS = 350L

        @Volatile
        private var instance: ReaderPreferencesRepository? = null

        fun getInstance(context: Context): ReaderPreferencesRepository {
            return instance ?: synchronized(this) {
                instance ?: ReaderPreferencesRepository(context.applicationContext).also { instance = it }
            }
        }
    }
}
