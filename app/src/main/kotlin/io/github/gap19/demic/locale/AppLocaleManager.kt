package io.github.gap19.demic.locale

import android.content.res.Resources
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import java.util.Locale

enum class LanguagePreference(val storageKey: String) {
    FOLLOW_DEVICE("system"),
    PT_BR("pt-BR"),
    EN("en");

    companion object {
        fun fromKey(key: String?): LanguagePreference {
            return entries.firstOrNull { it.storageKey == key } ?: FOLLOW_DEVICE
        }
    }
}

object AppLocaleManager {

    /**
     * Resolves the active BCP-47 tag strictly following project rules:
     * Brazilian Portuguese if the Android device locale is pt-BR;
     * English for every other device language and region.
     */
    fun resolveLanguageTag(preference: LanguagePreference): String {
        return when (preference) {
            LanguagePreference.PT_BR -> "pt-BR"
            LanguagePreference.EN -> "en"
            LanguagePreference.FOLLOW_DEVICE -> {
                val sysLocale: Locale = Resources.getSystem().configuration.locales.get(0) ?: Locale.ENGLISH
                if (sysLocale.language.equals("pt", ignoreCase = true) &&
                    sysLocale.country.equals("BR", ignoreCase = true)
                ) {
                    "pt-BR"
                } else {
                    "en"
                }
            }
        }
    }

    fun apply(preference: LanguagePreference) {
        val tag = resolveLanguageTag(preference)
        val desired = LocaleListCompat.forLanguageTags(tag)
        if (AppCompatDelegate.getApplicationLocales() != desired) {
            AppCompatDelegate.setApplicationLocales(desired)
        }
    }
}
