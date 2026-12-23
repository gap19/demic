package io.github.gap19.demic.dictionary

import android.content.Context
import io.github.gap19.demic.core.dictionary.DemicDictionaryArchive
import io.github.gap19.demic.core.dictionary.DictionaryEntry
import io.github.gap19.demic.core.dictionary.DictionaryLanguage
import io.github.gap19.demic.core.dictionary.DictionaryLookupResult
import io.github.gap19.demic.core.dictionary.OfflineDictionaryEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/**
 * Process-wide singleton providing zero-copy access to the bundled offline
 * Portuguese, English, and Spanish `.demicdict` archives inside `assets/dictionaries/`.
 */
class AndroidDictionaryRepository private constructor(context: Context) {

    private val appContext = context.applicationContext

    private val engine = OfflineDictionaryEngine { lang ->
        openBundledArchive(lang)
    }

    suspend fun lookup(
        rawSelection: String,
        documentLanguage: String?
    ): DictionaryLookupResult = withContext(Dispatchers.IO) {
        val preferred = DictionaryLanguage.fromDocumentLanguage(documentLanguage)
        engine.lookup(rawSelection, preferred)
    }

    suspend fun lookupInLanguage(
        rawQuery: String,
        language: DictionaryLanguage
    ): DictionaryEntry? = withContext(Dispatchers.IO) {
        engine.lookupInLanguage(rawQuery, language)
    }

    private fun openBundledArchive(language: DictionaryLanguage): DemicDictionaryArchive? {
        val assetPath = "dictionaries/${language.code}.demicdict"
        // Fast path: zero-copy memory-mapped slice directly from the uncompressed APK asset
        try {
            appContext.assets.openFd(assetPath).use { afd ->
                FileInputStream(afd.fileDescriptor).use { fis ->
                    val mapped = fis.channel.map(
                        FileChannel.MapMode.READ_ONLY,
                        afd.startOffset,
                        afd.length
                    )
                    return DemicDictionaryArchive.fromByteBuffer(mapped, language)
                }
            }
        } catch (_: Exception) {
            // Fallback if APK packaging compressed the asset
        }
        return try {
            val bytes = appContext.assets.open(assetPath).use { it.readBytes() }
            DemicDictionaryArchive.fromByteBuffer(ByteBuffer.wrap(bytes), language)
        } catch (_: Exception) {
            null
        }
    }

    companion object {
        @Volatile
        private var instance: AndroidDictionaryRepository? = null

        fun getInstance(context: Context): AndroidDictionaryRepository {
            return instance ?: synchronized(this) {
                instance ?: AndroidDictionaryRepository(context.applicationContext).also { instance = it }
            }
        }
    }
}
