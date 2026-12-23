package io.github.gap19.demic.core

import io.github.gap19.demic.core.dictionary.DemicDictionaryArchive
import io.github.gap19.demic.core.dictionary.DictionaryLanguage
import io.github.gap19.demic.core.dictionary.OfflineDictionaryEngine
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import java.io.File

class OfflineDictionaryEngineTest {

    companion object {
        private lateinit var engine: OfflineDictionaryEngine

        @JvmStatic
        @BeforeClass
        fun setUpClass() {
            val dictDir = listOf(
                File("../app/src/main/assets/dictionaries"),
                File("app/src/main/assets/dictionaries")
            ).firstOrNull { it.isDirectory }
                ?: error("Bundled dictionary directory app/src/main/assets/dictionaries not found")

            engine = OfflineDictionaryEngine { lang ->
                val f = File(dictDir, "${lang.code}.demicdict")
                require(f.isFile) { "Missing dictionary archive: ${f.absolutePath}" }
                DemicDictionaryArchive.openFile(f, lang)
            }
        }

        @JvmStatic
        @AfterClass
        fun tearDownClass() {
            engine.close()
        }
    }

    @Test
    fun portugueseHeadwordsInflectionsEncliticsAndAccentlessFallbacksResolve() {
        val exact = engine.lookup("epistemologia", DictionaryLanguage.PORTUGUESE)
        assertTrue("Expected Portuguese definition for epistemologia", exact.hasAnyResult)
        assertEquals(DictionaryLanguage.PORTUGUESE, exact.primaryLanguage)
        assertTrue(exact.bestEntry!!.senses.first().definition.isNotBlank())

        // Irregular conjugated verb: "propuseram" -> "propor"
        val verb = engine.lookup("«propuseram»,", DictionaryLanguage.PORTUGUESE)
        val verbEntry = verb.entriesByLanguage[DictionaryLanguage.PORTUGUESE]
        assertNotNull("Conjugated verb 'propuseram' must resolve in PT", verbEntry)
        assertEquals("propor", verbEntry!!.lookupKey)
        assertTrue(verbEntry.resolvedFromInflection)

        // Enclitic pronouns: "observa-se" -> "observar", "analisá-lo" -> "analisar"
        val enclitic1 = engine.lookupInLanguage("observa-se", DictionaryLanguage.PORTUGUESE)
        assertNotNull("Enclitic 'observa-se' must resolve", enclitic1)
        assertEquals("observar", enclitic1!!.lookupKey)

        val enclitic2 = engine.lookupInLanguage("analisá-lo", DictionaryLanguage.PORTUGUESE)
        assertNotNull("Assimilated enclitic 'analisá-lo' must resolve", enclitic2)
        assertEquals("analisar", enclitic2!!.lookupKey)

        // Accent-damaged PDF fallback: "hipotese" -> "hipótese"
        val accentless = engine.lookupInLanguage("hipotese", DictionaryLanguage.PORTUGUESE)
        assertNotNull("Accentless 'hipotese' must recover 'hipótese'", accentless)
        assertEquals("hipótese", accentless!!.headword.lowercase())

        // Pre-2009 Orthographic Agreement hyphenated compounds -> fused modern lemmas
        val autoReg = engine.lookupInLanguage("auto-regulação", DictionaryLanguage.PORTUGUESE)
        assertNotNull("Pre-2009 'auto-regulação' must resolve", autoReg)
        assertEquals("autorregulação", autoReg!!.lookupKey)

        val infra = engine.lookupInLanguage("infra-estrutura", DictionaryLanguage.PORTUGUESE)
        assertNotNull("Pre-2009 'infra-estrutura' must resolve", infra)
        assertTrue(infra!!.lookupKey in setOf("infraestrutura", "infra-estrutura"))

        val antiSocial = engine.lookupInLanguage("anti-social", DictionaryLanguage.PORTUGUESE)
        assertNotNull("Pre-2009 'anti-social' must resolve", antiSocial)
        assertTrue(antiSocial!!.lookupKey in setOf("antissocial", "anti-social"))
    }

    @Test
    fun englishDefinitionsInflectionsAndPortugueseTranslationsResolve() {
        val alg = engine.lookup("algorithm", DictionaryLanguage.ENGLISH)
        val enEntry = alg.entriesByLanguage[DictionaryLanguage.ENGLISH]
        assertNotNull("Expected English entry for 'algorithm'", enEntry)
        assertTrue(enEntry!!.senses.isNotEmpty())
        assertTrue("Expected Portuguese translation for 'algorithm'", enEntry.portugueseTranslations.isNotEmpty())

        // Academic Greek plural "hypotheses" -> "hypothesis"
        val hyp = engine.lookupInLanguage("hypotheses", DictionaryLanguage.ENGLISH)
        assertNotNull("Plural 'hypotheses' must resolve to 'hypothesis'", hyp)
        assertEquals("hypothesis", hyp!!.lookupKey)

        // Doubled-consonant past participle "underpinned" -> "underpin"
        val part = engine.lookupInLanguage("underpinned", DictionaryLanguage.ENGLISH)
        assertNotNull("Inflected 'underpinned' must resolve to 'underpin'", part)
        assertEquals("underpin", part!!.lookupKey)

        // Cross-lingual fallback: English term selected inside a Portuguese dissertation
        val cross = engine.lookup("throughput", DictionaryLanguage.PORTUGUESE)
        assertTrue("English term inside PT document must fall back to EN dictionary", cross.hasAnyResult)
        val tpEntry = cross.entriesByLanguage[DictionaryLanguage.ENGLISH]
        assertNotNull(tpEntry)
        assertTrue(
            "Expected CILI-bridged Portuguese translations for 'throughput', got: ${tpEntry!!.portugueseTranslations}",
            tpEntry.portugueseTranslations.isNotEmpty()
        )

        val threshold = engine.lookupInLanguage("threshold", DictionaryLanguage.ENGLISH)
        assertNotNull("Expected English entry for 'threshold'", threshold)
        assertTrue(
            "Expected CILI-bridged Portuguese translations for 'threshold', got: ${threshold!!.portugueseTranslations}",
            threshold.portugueseTranslations.isNotEmpty()
        )
    }

    @Test
    fun spanishDefinitionsInflectionsEncliticsAndPortugueseTranslationsResolve() {
        val inv = engine.lookup("investigación", DictionaryLanguage.SPANISH)
        val esEntry = inv.entriesByLanguage[DictionaryLanguage.SPANISH]
        assertNotNull("Expected Spanish entry for 'investigación'", esEntry)
        assertTrue(esEntry!!.senses.isNotEmpty())
        assertTrue("Expected Portuguese translation for 'investigación'", esEntry.portugueseTranslations.isNotEmpty())

        // Plural losing acute accent: "investigaciones" -> "investigación"
        val plural = engine.lookupInLanguage("investigaciones", DictionaryLanguage.SPANISH)
        assertNotNull("Plural 'investigaciones' must resolve to 'investigación'", plural)
        assertEquals("investigación", plural!!.lookupKey)

        // Fused Spanish enclitic gerunds: "encontrándose" -> pronominal "encontrarse", "analizándolo" -> "analizar"
        val clitic = engine.lookupInLanguage("encontrándose", DictionaryLanguage.SPANISH)
        assertNotNull("Spanish enclitic 'encontrándose' must resolve", clitic)
        assertTrue(clitic!!.lookupKey in setOf("encontrarse", "encontrar"))

        val objClitic = engine.lookupInLanguage("analizándolo", DictionaryLanguage.SPANISH)
        assertNotNull("Spanish object enclitic 'analizándolo' must resolve to 'analizar'", objClitic)
        assertEquals("analizar", objClitic!!.lookupKey)
    }
}
