package io.github.gap19.demic.core.dictionary

enum class DictionaryLanguage(val code: String, val displayLabel: String) {
    PORTUGUESE("pt", "Português"),
    ENGLISH("en", "English"),
    SPANISH("es", "Español");

    companion object {
        fun fromDocumentLanguage(docLang: String?): DictionaryLanguage {
            val low = docLang?.lowercase().orEmpty()
            return when {
                low.startsWith("pt") -> PORTUGUESE
                low.startsWith("es") -> SPANISH
                else -> ENGLISH
            }
        }

        fun fromCode(code: String?): DictionaryLanguage? =
            entries.firstOrNull { it.code.equals(code, ignoreCase = true) }
    }
}

data class DictionarySense(
    val partOfSpeech: String,
    val definition: String
)

data class DictionaryEntry(
    val language: DictionaryLanguage,
    val lookupKey: String,
    val headword: String,
    val matchedQuery: String,
    val resolvedFromInflection: Boolean,
    val alsoFormOfLemmas: List<String>,
    val portugueseTranslations: List<String>,
    val senses: List<DictionarySense>
)

data class DictionaryLookupResult(
    val rawSelection: String,
    val normalizedQuery: String,
    val primaryLanguage: DictionaryLanguage,
    val entriesByLanguage: Map<DictionaryLanguage, DictionaryEntry>
) {
    val hasAnyResult: Boolean get() = entriesByLanguage.isNotEmpty()

    val bestEntry: DictionaryEntry?
        get() = entriesByLanguage[primaryLanguage] ?: entriesByLanguage.values.firstOrNull()
}
