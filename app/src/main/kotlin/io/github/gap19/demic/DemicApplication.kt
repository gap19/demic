package io.github.gap19.demic

import android.app.Application
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import io.github.gap19.demic.data.ReaderPreferencesRepository
import io.github.gap19.demic.locale.AppLocaleManager

class DemicApplication : Application() {

    override fun onCreate() {
        super.onCreate()
        PDFBoxResourceLoader.init(applicationContext)
        AppLocaleManager.apply(ReaderPreferencesRepository.getInstance(this).load().languagePreference)
    }
}
