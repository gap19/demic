package io.github.gap19.demic.cli

import io.github.gap19.demic.core.epub.DemicPackageWriter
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

    when (args[0]) {
        "convert" -> {
            if (args.size < 4 || args[2] != "--out") {
                printUsage()
                return
            }
            val input = File(args[1])
            val outPath = File(args[3])
            if (input.isFile) {
                convertSingle(engine, writer, input, outPath)
            } else if (input.isDirectory) {
                outPath.mkdirs()
                val pdfs = input.walkTopDown().filter { it.isFile && it.extension.equals("pdf", true) }.toList()
                for (pdf in pdfs) {
                    val dest = File(outPath, "${pdf.nameWithoutExtension}.demic.epub")
                    convertSingle(engine, writer, pdf, dest)
                }
            } else {
                System.err.println("Input not found: ${input.absolutePath}")
            }
        }

        "audit" -> {
            if (args.size < 4 || args[2] != "--out") {
                printUsage()
                return
            }
            val input = File(args[1])
            val outDir = File(args[3]).apply { mkdirs() }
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
                            outputDir = workDir
                        )
                        val d = res.diagnostics
                        entries.add(
                            AuditEntry(
                                fileName = pdf.name,
                                title = d.title,
                                authors = d.authors,
                                language = d.language,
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
                            "[OK] ${pdf.name} | cols=${d.detectedColumnsMode} | pages=${d.pageCount} | " +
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

        "generate-sample" -> {
            val outFile = if (args.size >= 3 && args[1] == "--out") File(args[2]) else File("app/src/main/assets/sample/demic_sample_paper.pdf")
            SamplePaperGenerator.generate(outFile)
            println("Generated clean-room sample paper at ${outFile.absolutePath}")
        }

        else -> printUsage()
    }
}

private fun convertSingle(
    engine: AcademicReflowEngine,
    writer: DemicPackageWriter,
    pdf: File,
    destinationEpub: File
) {
    val tempCache = File(System.getProperty("java.io.tmpdir"), "demic_conv_${UUID.randomUUID()}")
    try {
        JvmPdfDocumentProbe(pdf).use { probe ->
            val res = engine.processToCacheDir(
                probe = probe,
                documentId = UUID.randomUUID().toString(),
                fallbackFileName = pdf.name,
                outputDir = tempCache
            )
            writer.exportDemicEpub(tempCache, res.manifest, destinationEpub)
            println("Converted ${pdf.name} -> ${destinationEpub.absolutePath} (${res.diagnostics.elapsedMs} ms)")
        }
    } finally {
        tempCache.deleteRecursively()
    }
}

private fun printUsage() {
    println("Demic Offline CLI")
    println("Usage:")
    println("  convert <input.pdf|dir> --out <output.demic.epub|dir>")
    println("  audit <input.pdf|dir> --out <temp-report-dir>")
    println("  generate-sample --out <sample.pdf>")
}
