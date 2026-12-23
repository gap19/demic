package io.github.gap19.demic

import io.github.gap19.demic.core.model.ReflowProfile
import io.github.gap19.demic.data.PaperTheme
import io.github.gap19.demic.data.ReaderFontFamily
import io.github.gap19.demic.data.ReaderPreferences
import io.github.gap19.demic.data.ReadingFlowMode
import io.github.gap19.demic.locale.AppLocaleManager
import io.github.gap19.demic.locale.LanguagePreference
import org.junit.Assert.assertEquals
import org.junit.Test

class AppLocaleAndPreferencesTest {

    @Test
    fun manualLanguagePreferencesResolveToExactTags() {
        assertEquals("pt-BR", AppLocaleManager.resolveLanguageTag(LanguagePreference.PT_BR))
        assertEquals("en", AppLocaleManager.resolveLanguageTag(LanguagePreference.EN))
    }

    @Test
    fun storageKeyRoundTripsWorkWithSafeFallbacks() {
        assertEquals(LanguagePreference.FOLLOW_DEVICE, LanguagePreference.fromKey(null))
        assertEquals(LanguagePreference.PT_BR, LanguagePreference.fromKey("pt-BR"))
        assertEquals(LanguagePreference.EN, LanguagePreference.fromKey("en"))
        assertEquals(PaperTheme.CREAM, PaperTheme.fromKey("unknown"))
        assertEquals(ReaderFontFamily.LITERATA, ReaderFontFamily.fromKey("unknown"))
        assertEquals(ReadingFlowMode.PAGINATED, ReadingFlowMode.fromKey("unknown"))
        assertEquals(ReflowProfile.AUTO, ReflowProfile.fromKey(null))
        assertEquals(ReflowProfile.ARTICLE, ReflowProfile.fromKey("article"))
        assertEquals(ReflowProfile.DISSERTATION, ReflowProfile.fromKey("dissertation"))
        assertEquals(true, ReaderPreferences().instantDictionaryOnSelect)
    }
}
