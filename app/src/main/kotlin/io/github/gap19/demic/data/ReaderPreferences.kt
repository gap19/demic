package io.github.gap19.demic.data

import android.content.Context
import io.github.gap19.demic.locale.LanguagePreference
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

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
    val keepScreenOn: Boolean = true
)

class ReaderPreferencesRepository(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences("demic_reader_prefs", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(load())
    val state: StateFlow<ReaderPreferences> = _state.asStateFlow()

    fun load(): ReaderPreferences {
        return ReaderPreferences(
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
            keepScreenOn = prefs.getBoolean("keep_screen_on", true)
        )
    }

    fun update(transform: (ReaderPreferences) -> ReaderPreferences): ReaderPreferences {
        val next = transform(_state.value)
        prefs.edit()
            .putString("lang", next.languagePreference.storageKey)
            .putString("paper_theme", next.paperTheme.cssKey)
            .putFloat("warmth", next.warmthLevel)
            .putFloat("grain", next.paperGrainLevel)
            .putFloat("brightness", next.customBrightness)
            .putString("font_family", next.fontFamily.cssKey)
            .putInt("font_size", next.fontSizeSp)
            .putFloat("line_height", next.lineHeight)
            .putInt("margin_dp", next.horizontalMarginDp)
            .putBoolean("justify", next.justifyWithHyphens)
            .putString("flow_mode", next.flowMode.cssKey)
            .putBoolean("harmonize_figures", next.harmonizeFigures)
            .putBoolean("volume_keys", next.volumeKeysTurnPage)
            .putBoolean("keep_screen_on", next.keepScreenOn)
            .apply()
        _state.value = next
        return next
    }
}
