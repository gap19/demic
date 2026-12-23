package io.github.gap19.demic.cli

import io.github.gap19.demic.core.dictionary.DemicDictionaryArchive
import io.github.gap19.demic.core.dictionary.DictionaryLanguage
import io.github.gap19.demic.core.dictionary.OfflineDictionaryEngine
import io.github.gap19.demic.core.epub.DemicPackageWriter
import io.github.gap19.demic.core.model.ReflowProfile
import io.github.gap19.demic.core.pipeline.AcademicReflowEngine
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

@Serializable
data class AuditEntry(
    val fileName: String,
    val title: String,
    val authors: String,
    val language: String,
    val documentProfile: String = "article",
    val pageCount: Int,
    val detectedColumns: Int,
    val chapterCount: Int,
    val headings: Int,
    val paragraphs: Int,
    val figures: Int,
    val tables: Int,
    val equations: Int,
    val references: Int,
    val linkedCitations: Int,
    val strippedBoilerplateLines: Int,
    val elapsedMs: Long,
    val error: String? = null
)

fun main(args: Array<String>) {
    if (args.isEmpty()) {
        printUsage()
        return
    }

    val engine = AcademicReflowEngine()
    val writer = DemicPackageWriter()
    val requestedProfile = parseProfileOption(args)

    when (args[0]) {
        "convert" -> {
            val outIdx = args.indexOf("--out")
            if (args.size < 4 || outIdx < 2 || outIdx + 1 >= args.size) {
                printUsage()
                return
            }
            val input = File(args[1])
            val outPath = File(args[outIdx + 1])
            if (input.isFile) {
                convertSingle(engine, writer, input, outPath, requestedProfile)
            } else if (input.isDirectory) {
                outPath.mkdirs()
                val pdfs = input.walkTopDown().filter { it.isFile && it.extension.equals("pdf", true) }.toList()
                for (pdf in pdfs) {
                    val dest = File(outPath, "${pdf.nameWithoutExtension}.demic.epub")
                    convertSingle(engine, writer, pdf, dest, requestedProfile)
                }
            } else {
                System.err.println("Input not found: ${input.absolutePath}")
            }
        }

        "audit" -> {
            val outIdx = args.indexOf("--out")
            if (args.size < 4 || outIdx < 2 || outIdx + 1 >= args.size) {
                printUsage()
                return
            }
            val input = File(args[1])
            val outDir = File(args[outIdx + 1]).apply { mkdirs() }
            val pdfs = if (input.isFile) {
                listOf(input)
            } else {
                input.walkTopDown().filter { it.isFile && it.extension.equals("pdf", true) }.sortedBy { it.path }.toList()
            }

            val entries = mutableListOf<AuditEntry>()
            for ((idx, pdf) in pdfs.withIndex()) {
                val workDir = File(outDir, "doc_${idx + 1}")
                try {
                    JvmPdfDocumentProbe(pdf).use { probe ->
                        val res = engine.processToCacheDir(
                            probe = probe,
                            documentId = "audit_${idx + 1}",
                            fallbackFileName = pdf.name,
                            outputDir = workDir,
                            profile = requestedProfile
                        )
                        val d = res.diagnostics
                        entries.add(
                            AuditEntry(
                                fileName = pdf.name,
                                title = d.title,
                                authors = d.authors,
                                language = d.language,
                                documentProfile = d.documentProfile,
                                pageCount = d.pageCount,
                                detectedColumns = d.detectedColumnsMode,
                                chapterCount = d.chapterCount,
                                headings = d.headingCount,
                                paragraphs = d.paragraphCount,
                                figures = d.figureCount,
                                tables = d.tableCount,
                                equations = d.equationCount,
                                references = d.referenceCount,
                                linkedCitations = d.linkedCitationCount,
                                strippedBoilerplateLines = d.strippedBoilerplateLines,
                                elapsedMs = d.elapsedMs
                            )
                        )
                        println(
                            "[OK] ${pdf.name} | profile=${d.documentProfile} | cols=${d.detectedColumnsMode} | pages=${d.pageCount} | " +
                                "lang=${d.language} | ch=${d.chapterCount} | h=${d.headingCount} | p=${d.paragraphCount} | " +
                                "fig=${d.figureCount} | tbl=${d.tableCount} | eq=${d.equationCount} | " +
                                "refs=${d.referenceCount} | cites=${d.linkedCitationCount} | ${d.elapsedMs}ms | title='${d.title.take(65)}'"
                        )
                    }
                } catch (e: Exception) {
                    entries.add(
                        AuditEntry(
                            fileName = pdf.name,
                            title = "",
                            authors = "",
                            language = "",
                            pageCount = 0,
                            detectedColumns = 0,
                            chapterCount = 0,
                            headings = 0,
                            paragraphs = 0,
                            figures = 0,
                            tables = 0,
                            equations = 0,
                            references = 0,
                            linkedCitations = 0,
                            strippedBoilerplateLines = 0,
                            elapsedMs = 0,
                            error = e.message ?: e::class.java.simpleName
                        )
                    )
                    System.err.println("[ERR] ${pdf.name}: ${e.message}")
                }
            }

            val json = Json { prettyPrint = true }
            File(outDir, "audit_report.json").writeText(json.encodeToString(entries), Charsets.UTF_8)
            println("Audit written to ${File(outDir, "audit_report.json").absolutePath} (${entries.size} files)")
        }

        "define" -> {
            if (args.size < 2) {
                printUsage()
                return
            }
            val term = args[1]
            val langIdx = args.indexOf("--lang")
            val prefLang = if (langIdx >= 0 && langIdx + 1 < args.size) {
                DictionaryLanguage.fromCode(args[langIdx + 1]) ?: DictionaryLanguage.PORTUGUESE
            } else {
                DictionaryLanguage.PORTUGUESE
            }
            val dictDir = listOf(
                File("app/src/main/assets/dictionaries"),
                File("../app/src/main/assets/dictionaries")
            ).firstOrNull { it.isDirectory }
            if (dictDir == null) {
                System.err.println("Dictionary directory not found under app/src/main/assets/dictionaries")
                return
            }
            OfflineDictionaryEngine { lang ->
                val f = File(dictDir, "${lang.code}.demicdict")
                if (f.isFile) DemicDictionaryArchive.openFile(f, lang) else null
            }.use { dict ->
                val res = dict.lookup(term, prefLang)
                if (!res.hasAnyResult) {
                    println("No entry found for '$term'")
                } else {
                    for ((lang, entry) in res.entriesByLanguage) {
                        println("=== [${lang.displayLabel}] ${entry.headword} ===")
                        if (entry.resolvedFromInflection) println("  (inflected form of ${entry.headword})")
                        if (lang != DictionaryLanguage.PORTUGUESE && entry.portugueseTranslations.isNotEmpty()) {
                            println("  PT: ${entry.portugueseTranslations.joinToString(", ")}")
                        }
                        entry.senses.forEachIndexed { i, s ->
                            val pos = if (s.partOfSpeech.isNotBlank()) "${s.partOfSpeech} " else ""
                            println("  ${i + 1}. $pos${s.definition}")
                        }
                    }
                }
            }
        }

        "generate-sample" -> {
            val outFile = if (args.size >= 3 && args[1] == "--out") File(args[2]) else File("app/src/main/assets/sample/demic_sample_paper.pdf")
            SamplePaperGenerator.generate(outFile)
            println("Generated clean-room sample paper at ${outFile.absolutePath}")
        }

        else -> printUsage()
    }
}

private fun parseProfileOption(args: Array<String>): ReflowProfile {
    val idx = args.indexOf("--profile")
    return if (idx >= 0 && idx + 1 < args.size) ReflowProfile.fromKey(args[idx + 1]) else ReflowProfile.AUTO
}

private fun convertSingle(
    engine: AcademicReflowEngine,
    writer: DemicPackageWriter,
    pdf: File,
    destinationEpub: File,
    profile: ReflowProfile
) {
    val tempCache = File(System.getProperty("java.io.tmpdir"), "demic_conv_${UUID.randomUUID()}")
    try {
        JvmPdfDocumentProbe(pdf).use { probe ->
            val res = engine.processToCacheDir(
                probe = probe,
                documentId = UUID.randomUUID().toString(),
                fallbackFileName = pdf.name,
                outputDir = tempCache,
                profile = profile
            )
            writer.exportDemicEpub(tempCache, res.manifest, destinationEpub)
            println("Converted ${pdf.name} [profile=${res.manifest.documentProfile}] -> ${destinationEpub.absolutePath} (${res.diagnostics.elapsedMs} ms)")
        }
    } finally {
        tempCache.deleteRecursively()
    }
}

private fun printUsage() {
    println("Demic Offline CLI")
    println("Usage:")
    println("  convert <input.pdf|dir> --out <output.demic.epub|dir> [--profile auto|article|dissertation]")
    println("  audit <input.pdf|dir> --out <temp-report-dir> [--profile auto|article|dissertation]")
    println("  define <word> [--lang pt|en|es]")
    println("  generate-sample --out <sample.pdf>")
}
