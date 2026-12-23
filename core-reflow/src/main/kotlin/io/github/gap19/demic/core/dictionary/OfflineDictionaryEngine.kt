package io.github.gap19.demic.core.dictionary

import java.io.Closeable
import java.text.Normalizer
import java.util.Locale

/**
 * Offline trilingual dictionary lookup engine (Portuguese, English, and Spanish).
 *
 * Combines direct headword lookup, Wiktionary inflection/accent-folded redirect tables,
 * enclitic pronoun stripping, and deterministic morphological suffix analysis so readers
 * can select any inflected word in an academic text and immediately view its definition
 * (plus Portuguese equivalents when looking up English or Spanish terms).
 */
class OfflineDictionaryEngine(
    private val loader: (DictionaryLanguage) -> DemicDictionaryArchive?
) : Closeable {

    private val archives = mutableMapOf<DictionaryLanguage, DemicDictionaryArchive?>()

    @Synchronized
    private fun archiveFor(lang: DictionaryLanguage): DemicDictionaryArchive? {
        if (archives.containsKey(lang)) return archives[lang]
        val loaded = try {
            loader(lang)
        } catch (_: Exception) {
            null
        }
        archives[lang] = loaded
        return loaded
    }

    /**
     * Looks up [rawSelection] prioritizing [preferredLanguage] while also checking the
     * remaining languages so foreign terms quoted inside a dissertation or homographs across
     * PT/EN/ES are all available instantaneously.
     */
    fun lookup(
        rawSelection: String,
        preferredLanguage: DictionaryLanguage = DictionaryLanguage.PORTUGUESE
    ): DictionaryLookupResult {
        val cleaned = sanitizeSelection(rawSelection)
        if (cleaned.isEmpty()) {
            return DictionaryLookupResult(rawSelection, "", preferredLanguage, emptyMap())
        }

        val order = buildList {
            add(preferredLanguage)
            for (l in DictionaryLanguage.entries) {
                if (l != preferredLanguage) add(l)
            }
        }

        val found = LinkedHashMap<DictionaryLanguage, DictionaryEntry>()
        for (lang in order) {
            lookupInLanguage(cleaned, lang)?.let { found[lang] = it }
        }

        // If the user selected a 2-3 word phrase not found as a compound, fall back to its first lexical word
        if (found.isEmpty() && cleaned.contains(' ')) {
            val tokens = cleaned.split(' ')
                .map { sanitizeSelection(it) }
                .filter { it.length >= 2 }
            val primaryToken = tokens.firstOrNull { it.length >= 4 } ?: tokens.firstOrNull()
            if (primaryToken != null && primaryToken != cleaned) {
                for (lang in order) {
                    lookupInLanguage(primaryToken, lang)?.let { found[lang] = it }
                }
                val resolvedLang = selectBestPrimaryLanguage(preferredLanguage, found)
                return DictionaryLookupResult(rawSelection, primaryToken, resolvedLang, found)
            }
        }

        val resolvedLang = selectBestPrimaryLanguage(preferredLanguage, found)
        return DictionaryLookupResult(rawSelection, cleaned, resolvedLang, found)
    }

    fun lookupInLanguage(rawQuery: String, language: DictionaryLanguage): DictionaryEntry? {
        val query = sanitizeSelection(rawQuery)
        if (query.isEmpty()) return null
        val archive = archiveFor(language) ?: return null

        // 1. Exact headword match
        archive.findEntry(query)?.let { raw ->
            return toEntry(language, raw, query, resolvedFromInflection = false)
        }

        // 2. Explicit inflected-form or accent-folded redirect in archive
        resolveViaRedirect(archive, query)?.let { raw ->
            return toEntry(language, raw, query, resolvedFromInflection = raw.key != query)
        }

        // 3. Language-specific enclitics & morphological candidates
        val candidates = generateMorphologicalCandidates(query, language)
        for (cand in candidates) {
            if (cand == query || cand.length < 2) continue
            archive.findEntry(cand)?.let { raw ->
                return toEntry(language, raw, query, resolvedFromInflection = true)
            }
            resolveViaRedirect(archive, cand)?.let { raw ->
                return toEntry(language, raw, query, resolvedFromInflection = true)
            }
        }

        // 4. Accent-folded candidates (recovers words from PDFs with damaged diacritics)
        val foldedQuery = stripAccents(query)
        if (foldedQuery != query) {
            archive.findEntry(foldedQuery)?.let { raw ->
                return toEntry(language, raw, query, resolvedFromInflection = true)
            }
            resolveViaRedirect(archive, foldedQuery)?.let { raw ->
                return toEntry(language, raw, query, resolvedFromInflection = true)
            }
        }

        return null
    }

    private fun selectBestPrimaryLanguage(
        preferred: DictionaryLanguage,
        found: Map<DictionaryLanguage, DictionaryEntry>
    ): DictionaryLanguage {
        if (preferred in found) {
            val prefEntry = found[preferred]!!
            // Prefer exact match in another language only when preferred matched solely via deep stem guess
            if (!prefEntry.resolvedFromInflection) return preferred
            val exactOther = found.entries.firstOrNull { it.key != preferred && !it.value.resolvedFromInflection }
            if (exactOther != null && prefEntry.lookupKey.length + 3 < exactOther.value.lookupKey.length) {
                return exactOther.key
            }
            return preferred
        }
        return found.keys.firstOrNull() ?: preferred
    }

    private fun resolveViaRedirect(
        archive: DemicDictionaryArchive,
        key: String
    ): DemicDictionaryArchive.RawArchiveEntry? {
        val target = archive.findRedirectTarget(key) ?: return null
        return archive.findEntry(target)
    }

    private fun toEntry(
        language: DictionaryLanguage,
        raw: DemicDictionaryArchive.RawArchiveEntry,
        matchedQuery: String,
        resolvedFromInflection: Boolean
    ): DictionaryEntry = DictionaryEntry(
        language = language,
        lookupKey = raw.key,
        headword = raw.headword,
        matchedQuery = matchedQuery,
        resolvedFromInflection = resolvedFromInflection,
        alsoFormOfLemmas = raw.alsoFormOf,
        portugueseTranslations = raw.portugueseTranslations,
        senses = raw.senses
    )

    @Synchronized
    override fun close() {
        for (arch in archives.values) {
            try { arch?.close() } catch (_: Exception) {}
        }
        archives.clear()
    }

    companion object {
        private val EDGE_TRIM_CHARS = charArrayOf(
            ' ', '\t', '\n', '\r', '.', ',', ';', ':', '!', '?', '¡', '¿',
            '"', '\'', '“', '”', '‘', '’', '«', '»', '‹', '›',
            '(', ')', '[', ']', '{', '}', '<', '>', '/', '\\', '|',
            '*', '†', '‡', '§', '¶', '•', '—', '–', '-', '_'
        )

        private val PT_HYPHEN_CLITICS = setOf(
            "se", "me", "te", "lhe", "lhes", "nos", "vos",
            "o", "a", "os", "as", "lo", "la", "los", "las", "no", "na", "nas"
        )

        private val ES_ENCLITIC_SUFFIXES = listOf(
            "ándoselo", "ándosela", "iéndoselo", "iéndosela",
            "árselo", "ársela", "érselo", "érsela", "írselo", "írsela",
            "melo", "mela", "melos", "melas", "telo", "tela", "selo", "sela", "selos", "selas", "noslo", "nosla",
            "los", "las", "les", "nos", "me", "te", "se", "lo", "la", "le"
        )

        private val ZERO_WIDTH_REGEX = Regex("[\\u200B-\\u200D\\uFEFF]")
        private val DIGITS_REGEX = Regex("\\d+")
        private val MULTI_SPACE_REGEX = Regex("\\s+")

        fun sanitizeSelection(raw: String): String {
            if (raw.isBlank()) return ""
            var s = Normalizer.normalize(raw, Normalizer.Form.NFC)
                .replace('\u00AD', '-')
                .replace('\u00A0', ' ')
                .replace(ZERO_WIDTH_REGEX, "")
                .replace(DIGITS_REGEX, "") // strip attached footnote superscript numbers like "conceito12"
                .trim(*EDGE_TRIM_CHARS)
                .lowercase(Locale.ROOT)
                .replace(MULTI_SPACE_REGEX, " ")
            // Strip English possessive "'s" or "’s" at word tail
            if (s.endsWith("'s") || s.endsWith("’s")) {
                s = s.dropLast(2).trim(*EDGE_TRIM_CHARS)
            }
            return if (s.length <= 48) s else s.take(48).trim(*EDGE_TRIM_CHARS)
        }

        fun isSingleLookupTerm(raw: String): Boolean {
            val cleaned = sanitizeSelection(raw)
            if (cleaned.length !in 2..36) return false
            if (cleaned.none { it.isLetter() }) return false
            val spaceCount = cleaned.count { it == ' ' }
            return spaceCount == 0 || (spaceCount == 1 && cleaned.length <= 24)
        }

        internal fun stripAccents(s: String): String {
            val nfd = Normalizer.normalize(s, Normalizer.Form.NFD)
            val sb = StringBuilder(s.length)
            for (ch in nfd) {
                if (Character.getType(ch) != Character.NON_SPACING_MARK.toInt()) {
                    sb.append(ch)
                }
            }
            return Normalizer.normalize(sb.toString(), Normalizer.Form.NFC)
        }

        internal fun generateMorphologicalCandidates(word: String, language: DictionaryLanguage): List<String> {
            val out = LinkedHashSet<String>()
            when (language) {
                DictionaryLanguage.PORTUGUESE -> generatePortugueseCandidates(word, out)
                DictionaryLanguage.ENGLISH -> generateEnglishCandidates(word, out)
                DictionaryLanguage.SPANISH -> generateSpanishCandidates(word, out)
            }
            return out.toList()
        }

        private fun generatePortugueseCandidates(word: String, out: MutableSet<String>) {
            // 1. Enclitic pronouns ("observa-se", "analisá-lo", "propô-la", "constituí-los", "fê-lo")
            //    and pre-2009 Orthographic Agreement hyphenated compounds ("auto-regulação" -> "autorregulação")
            if (word.contains('-')) {
                val base = word.substringBefore('-')
                val clitic = word.substringAfter('-')
                if (base.length >= 2 && clitic in PT_HYPHEN_CLITICS) {
                    out.add(base)
                    when {
                        base == "fê" || base == "fá" || base == "far" -> out.add("fazer")
                        base == "trá" || base == "trar" -> out.add("trazer")
                        base == "di" || base == "dir" -> out.add("dizer")
                        base == "pô" -> out.add("pôr")
                        base.endsWith("á") -> out.add(base.dropLast(1) + "ar")
                        base.endsWith("ê") -> out.add(base.dropLast(1) + "er")
                        base.endsWith("í") -> out.add(base.dropLast(1) + "ir")
                        base.endsWith("ô") -> out.add(base.dropLast(1) + "or")
                        clitic.startsWith("l") -> {
                            out.add(base + "r")
                            out.add(base + "s")
                            out.add(base + "z")
                        }
                    }
                } else if (base.length >= 2 && clitic.length >= 2 && !clitic.contains('-')) {
                    out.add(base + clitic)
                    val lastLeft = base.last()
                    val firstRight = clitic.first()
                    if (lastLeft in "aeiouáéíóúâêô" && (firstRight == 'r' || firstRight == 's')) {
                        out.add(base + firstRight + clitic)
                    }
                }
            }

            // 2. Adverb "-mente"
            if (word.endsWith("mente") && word.length >= 8) {
                val stem = word.dropLast(5)
                out.add(stem)
                if (stem.endsWith("a")) out.add(stem.dropLast(1) + "o")
                if (stem.endsWith("ica")) out.add(stem.dropLast(3) + "ico")
            }

            // 3. Superlatives ("-íssimo", "-íssima", "-íssimos", "-íssimas")
            for (suf in listOf("íssimos", "íssimas", "íssimo", "íssima", "issimos", "issimas", "issimo", "issima")) {
                if (word.endsWith(suf) && word.length > suf.length + 2) {
                    val stem = word.dropLast(suf.length)
                    out.add(stem + "o")
                    out.add(stem + "a")
                    out.add(stem + "e")
                    if (stem.endsWith("qu")) out.add(stem.dropLast(2) + "co")
                    if (stem.endsWith("gu")) out.add(stem.dropLast(2) + "go")
                    if (stem.endsWith("c")) out.add(stem.dropLast(1) + "ço")
                }
            }

            // 4. Nominal plurals & gender inflections
            when {
                word.endsWith("ções") -> out.add(word.dropLast(4) + "ção")
                word.endsWith("sões") -> out.add(word.dropLast(4) + "são")
                word.endsWith("ões") && word.length >= 5 -> {
                    out.add(word.dropLast(3) + "ão")
                    out.add(word.dropLast(3) + "om")
                }
                word.endsWith("ães") && word.length >= 5 -> {
                    out.add(word.dropLast(3) + "ão")
                    out.add(word.dropLast(3) + "ãe")
                }
                word.endsWith("ais") && word.length >= 5 -> out.add(word.dropLast(3) + "al")
                word.endsWith("éis") && word.length >= 5 -> out.add(word.dropLast(3) + "el")
                word.endsWith("óis") && word.length >= 5 -> out.add(word.dropLast(3) + "ol")
                word.endsWith("uis") && word.length >= 5 -> out.add(word.dropLast(3) + "ul")
                word.endsWith("eis") && word.length >= 5 -> {
                    out.add(word.dropLast(3) + "el")
                    if (word.length >= 6) out.add(word.dropLast(4) + "ável")
                }
                word.endsWith("ns") && word.length >= 4 -> out.add(word.dropLast(2) + "m")
                word.endsWith("res") && word.length >= 5 -> out.add(word.dropLast(2))
                word.endsWith("zes") && word.length >= 5 -> out.add(word.dropLast(2))
                word.endsWith("ses") && word.length >= 5 -> {
                    out.add(word.dropLast(2))
                    out.add(word.dropLast(3) + "ês")
                }
            }
            if (word.endsWith("s") && word.length >= 4) {
                val sing = word.dropLast(1)
                out.add(sing)
                if (sing.endsWith("a") && sing.length >= 4) out.add(sing.dropLast(1) + "o")
            }
            if (word.endsWith("a") && word.length >= 4) {
                out.add(word.dropLast(1) + "o")
                if (word.endsWith("ora")) out.add(word.dropLast(1))
                if (word.endsWith("esa")) out.add(word.dropLast(3) + "ês")
            }

            // 5. Regular verb inflections (for academic coinages / neologisms)
            for ((suf, infs) in PT_VERB_SUFFIXES) {
                if (word.endsWith(suf) && word.length > suf.length + 2) {
                    val stem = word.dropLast(suf.length)
                    for (inf in infs) out.add(stem + inf)
                }
            }
        }

        private fun generateEnglishCandidates(word: String, out: MutableSet<String>) {
            // Academic Greek/Latin plurals common in scientific papers
            if (word.endsWith("ses") && word.length >= 6) out.add(word.dropLast(3) + "sis") // hypotheses -> hypothesis
            if (word.endsWith("ices") && word.length >= 6) {
                out.add(word.dropLast(4) + "ex") // indices -> index
                out.add(word.dropLast(4) + "ix") // matrices -> matrix
            }
            if (word.endsWith("ae") && word.length >= 5) out.add(word.dropLast(1)) // formulae -> formula
            if (word.endsWith("ia") && word.length >= 6) {
                out.add(word.dropLast(1) + "on") // criteria -> criterion
                out.add(word.dropLast(1) + "um") // bacteria -> bacterium
            }

            if (word.endsWith("ies") && word.length >= 5) out.add(word.dropLast(3) + "y")
            if (word.endsWith("ves") && word.length >= 5) {
                out.add(word.dropLast(3) + "f")
                out.add(word.dropLast(3) + "fe")
            }
            if (word.endsWith("es") && word.length >= 4) {
                out.add(word.dropLast(2))
                out.add(word.dropLast(1))
            }
            if (word.endsWith("s") && !word.endsWith("ss") && word.length >= 4) {
                out.add(word.dropLast(1))
            }

            if (word.endsWith("ied") && word.length >= 5) out.add(word.dropLast(3) + "y")
            if (word.endsWith("ed") && word.length >= 4) {
                val stem = word.dropLast(2)
                out.add(stem)
                out.add(word.dropLast(1)) // configured -> configure
                if (stem.length >= 3 && stem[stem.lastIndex] == stem[stem.lastIndex - 1]) {
                    out.add(stem.dropLast(1)) // underpinned -> underpin
                }
            }

            if (word.endsWith("ing") && word.length >= 5) {
                val stem = word.dropLast(3)
                out.add(stem)
                out.add(stem + "e") // acknowledging -> acknowledge
                if (stem.length >= 3 && stem[stem.lastIndex] == stem[stem.lastIndex - 1]) {
                    out.add(stem.dropLast(1)) // embedding -> embed
                }
            }

            if (word.endsWith("ally") && word.length >= 7) out.add(word.dropLast(2)) // empirically -> empirical
            if (word.endsWith("ily") && word.length >= 6) out.add(word.dropLast(3) + "y")
            if (word.endsWith("ly") && word.length >= 5) {
                out.add(word.dropLast(2))
                out.add(word.dropLast(2) + "e")
            }

            for (suf in listOf("est", "er")) {
                if (word.endsWith(suf) && word.length >= suf.length + 3) {
                    val stem = word.dropLast(suf.length)
                    out.add(stem)
                    out.add(stem + "e")
                    if (stem.endsWith("i")) out.add(stem.dropLast(1) + "y")
                    if (stem.length >= 3 && stem[stem.lastIndex] == stem[stem.lastIndex - 1]) {
                        out.add(stem.dropLast(1))
                    }
                }
            }
        }

        private fun generateSpanishCandidates(word: String, out: MutableSet<String>) {
            // 1. Fused Spanish enclitic pronouns ("encontrándose", "analizarlo", "explicárselo", "diciéndole")
            for (clitic in ES_ENCLITIC_SUFFIXES) {
                if (word.endsWith(clitic) && word.length >= clitic.length + 3) {
                    val base = word.dropLast(clitic.length)
                    out.add(base)
                    val unaccented = stripAccents(base)
                    out.add(unaccented)
                    if (unaccented.endsWith("ando")) out.add(unaccented.dropLast(4) + "ar")
                    if (unaccented.endsWith("iendo")) {
                        out.add(unaccented.dropLast(5) + "er")
                        out.add(unaccented.dropLast(5) + "ir")
                    }
                }
            }

            // 2. Adverb "-mente"
            if (word.endsWith("mente") && word.length >= 8) {
                val stem = word.dropLast(5)
                out.add(stem)
                if (stem.endsWith("a")) out.add(stem.dropLast(1) + "o")
            }

            // 3. Superlatives ("-ísimo", "-ísima")
            for (suf in listOf("ísimos", "ísimas", "ísimo", "ísima", "isimos", "isimas", "isimo", "isima")) {
                if (word.endsWith(suf) && word.length > suf.length + 2) {
                    val stem = word.dropLast(suf.length)
                    out.add(stem + "o")
                    out.add(stem + "a")
                    out.add(stem + "e")
                }
            }

            // 4. Plurals & gender
            if (word.endsWith("ces") && word.length >= 5) out.add(word.dropLast(3) + "z")
            if (word.endsWith("iones") && word.length >= 7) out.add(word.dropLast(5) + "ión")
            if (word.endsWith("es") && word.length >= 4) {
                val sing = word.dropLast(2)
                out.add(sing)
                // Restore lost acute accent on oxytone -n/-s singulars (investigaciones -> investigación)
                if (sing.endsWith("cion")) out.add(sing.dropLast(4) + "ción")
                if (sing.endsWith("sion")) out.add(sing.dropLast(4) + "sión")
            }
            if (word.endsWith("s") && word.length >= 4) {
                val sing = word.dropLast(1)
                out.add(sing)
                if (sing.endsWith("a") && sing.length >= 4) out.add(sing.dropLast(1) + "o")
            }
            if (word.endsWith("a") && word.length >= 4) out.add(word.dropLast(1) + "o")

            // 5. Regular Spanish verb endings
            for ((suf, infs) in ES_VERB_SUFFIXES) {
                if (word.endsWith(suf) && word.length > suf.length + 2) {
                    val stem = word.dropLast(suf.length)
                    for (inf in infs) out.add(stem + inf)
                }
            }
        }

        private val PT_VERB_SUFFIXES: List<Pair<String, List<String>>> = listOf(
            "ando" to listOf("ar"),
            "endo" to listOf("er"),
            "indo" to listOf("ir"),
            "aram" to listOf("ar"),
            "eram" to listOf("er"),
            "iram" to listOf("ir"),
            "avam" to listOf("ar"),
            "ava" to listOf("ar"),
            "ariam" to listOf("ar"),
            "aria" to listOf("ar"),
            "eriam" to listOf("er"),
            "eria" to listOf("er"),
            "iriam" to listOf("ir"),
            "iria" to listOf("ir"),
            "assem" to listOf("ar"),
            "asse" to listOf("ar"),
            "essem" to listOf("er"),
            "esse" to listOf("er"),
            "issem" to listOf("ir"),
            "isse" to listOf("ir"),
            "ados" to listOf("ar"),
            "adas" to listOf("ar"),
            "ado" to listOf("ar"),
            "ada" to listOf("ar"),
            "idos" to listOf("er", "ir"),
            "idas" to listOf("er", "ir"),
            "ido" to listOf("er", "ir"),
            "ida" to listOf("er", "ir")
        )

        private val ES_VERB_SUFFIXES: List<Pair<String, List<String>>> = listOf(
            "ando" to listOf("ar"),
            "iendo" to listOf("er", "ir"),
            "aron" to listOf("ar"),
            "ieron" to listOf("er", "ir"),
            "aban" to listOf("ar"),
            "aba" to listOf("ar"),
            "arían" to listOf("ar"),
            "aría" to listOf("ar"),
            "erían" to listOf("er"),
            "ería" to listOf("er"),
            "irían" to listOf("ir"),
            "iría" to listOf("ir"),
            "aran" to listOf("ar"),
            "asen" to listOf("ar"),
            "ieran" to listOf("er", "ir"),
            "iesen" to listOf("er", "ir"),
            "ados" to listOf("ar"),
            "adas" to listOf("ar"),
            "ado" to listOf("ar"),
            "ada" to listOf("ar"),
            "idos" to listOf("er", "ir"),
            "idas" to listOf("er", "ir"),
            "ido" to listOf("er", "ir"),
            "ida" to listOf("er", "ir")
        )
    }
}
