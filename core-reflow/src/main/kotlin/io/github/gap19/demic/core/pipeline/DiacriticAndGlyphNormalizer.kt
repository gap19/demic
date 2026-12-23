package io.github.gap19.demic.core.pipeline

import io.github.gap19.demic.core.model.GlyphPosition
import io.github.gap19.demic.core.model.ProbedPage
import java.text.Normalizer
import kotlin.math.abs

/**
 * Recovers Portuguese, Spanish, and general Latin diacritics (ç, ã, õ, á, é, í, ó, ú,
 * â, ê, ô, à, ñ, ü), ligatures, and collapsible spaces across three common PDF pathologies:
 *
 * 1. Missing or incomplete `/ToUnicode` CMaps where Type 1 / TrueType glyph names (Adobe
 *    Glyph List, `/uniXXXX`, `.sc` small caps) or single-byte WinAnsi/Latin-1 character
 *    codes carry the real identity of the glyph.
 * 2. TeX OT1 / dvips / Ghostscript composite overstrikes where accents (`´`, `˜`, `ˆ`,
 *    `` ` ``, `¨`) or cedillas (`¸`) are drawn as separate positioned glyphs above or
 *    below a base character (including dotless `ı`, U+0131) and would otherwise detach
 *    into spurious lines, superscripts, or mid-line paragraph breaks.
 * 3. Non-breaking space runs (`U+00A0` and fixed-width Unicode spaces) emitted by word
 *    processors for justification, which prevent HTML line wrapping and create wide blank
 *    rivers inside reflowed paragraphs.
 */
object DiacriticAndGlyphNormalizer {

    private enum class DiacriticKind(val isLowerMark: Boolean = false) {
        ACUTE,
        GRAVE,
        CIRCUMFLEX,
        TILDE,
        DIAERESIS,
        CEDILLA(isLowerMark = true),
        RING,
        CARON,
        MACRON,
        BREVE
    }

    /**
     * Resolves a PDF glyph to clean UTF-16 text, recovering characters when [rawUnicode]
     * is missing, equal to U+FFFD, or mapped to Private Use Area / control slots.
     */
    fun decodeGlyphText(
        rawUnicode: String?,
        glyphName: String? = null,
        rawCode: Int = -1,
        isMathFont: Boolean = false
    ): String {
        val usableRaw = rawUnicode?.takeIf { str ->
            str.isNotEmpty() && str.none { ch ->
                ch == '\uFFFD' ||
                    (ch.code < 0x20 && ch != '\t' && ch != '\n' && ch != '\r') ||
                    ch.code in 0xE000..0xF8FF
            }
        }

        if (usableRaw != null) {
            return sanitizeDecodedString(usableRaw)
        }

        if (!glyphName.isNullOrBlank() && glyphName != ".notdef") {
            resolveAdobeGlyphName(glyphName)?.let { return sanitizeDecodedString(it) }
        }

        if (!isMathFont && rawCode in 0x80..0xFF) {
            val mapped = decodeWinAnsiByte(rawCode)
            if (mapped != null) return mapped.toString()
        }

        // Keep printable portions of partially valid raw strings if all fallbacks failed
        if (!rawUnicode.isNullOrEmpty()) {
            val cleaned = buildString(rawUnicode.length) {
                for (ch in rawUnicode) {
                    if (ch != '\uFFFD' && ch.code >= 0x20 && ch.code !in 0xE000..0xF8FF) {
                        append(ch)
                    }
                }
            }
            if (cleaned.isNotEmpty()) return sanitizeDecodedString(cleaned)
        }

        return ""
    }

    /**
     * Normalizes all glyphs on [page]: fuses spatially overstruck accents and cedillas
     * onto their target base letters, folds sequential combining marks into NFC, and
     * normalizes exotic Unicode spaces.
     */
    fun normalizePage(page: ProbedPage): ProbedPage {
        if (page.glyphs.isEmpty()) return page
        val normalizedGlyphs = normalizeGlyphList(page.glyphs)
        return if (normalizedGlyphs === page.glyphs) page else page.copy(glyphs = normalizedGlyphs)
    }

    fun normalizeGlyphList(glyphs: List<GlyphPosition>): List<GlyphPosition> {
        if (glyphs.isEmpty()) return glyphs

        var needsWork = false
        for (g in glyphs) {
            val u = g.unicode
            if (u.isEmpty() || needsStringSanitization(u) || classifyStandaloneDiacritic(u) != null || u.indexOf('\u0131') >= 0) {
                needsWork = true
                break
            }
        }
        if (!needsWork) return glyphs

        val working = ArrayList<GlyphPosition>(glyphs.size)
        for (g in glyphs) {
            val cleaned = sanitizeDecodedString(g.unicode)
            if (cleaned.isEmpty()) continue
            working.add(if (cleaned == g.unicode) g else g.copy(unicode = cleaned))
        }
        if (working.isEmpty()) return emptyList()

        val consumed = BooleanArray(working.size)

        for (i in working.indices) {
            if (consumed[i]) continue
            val g = working[i]
            val (kind, strictOverlapRequired) = classifyStandaloneDiacritic(g.unicode) ?: continue
            if (abs(g.rotationDeg) >= 35f) continue

            val localStart = maxOf(0, i - LOCAL_DIACRITIC_WINDOW)
            val localEnd = minOf(working.lastIndex, i + LOCAL_DIACRITIC_WINDOW)
            var bestIdx = findBestBaseIndex(working, consumed, i, g, kind, strictOverlapRequired, localStart, localEnd)
            if (bestIdx < 0 && (localStart > 0 || localEnd < working.lastIndex)) {
                bestIdx = findBestBaseIndex(working, consumed, i, g, kind, strictOverlapRequired, 0, working.lastIndex)
            }

            if (bestIdx >= 0) {
                val base = working[bestIdx]
                val dCenterX = g.x + g.width * 0.5f
                val composed = tryCompose(base.unicode, kind, dCenterX, base)
                if (composed != null) {
                    working[bestIdx] = base.copy(unicode = composed.newText)
                    consumed[i] = true
                }
            }
        }

        val result = ArrayList<GlyphPosition>(working.size)
        for (i in working.indices) {
            if (!consumed[i]) {
                val g = working[i]
                // Convert any leftover unaccented TeX dotless-i (U+0131) to standard 'i'
                val finalUnicode = if (g.unicode.contains('\u0131')) g.unicode.replace('\u0131', 'i') else g.unicode
                result.add(if (finalUnicode == g.unicode) g else g.copy(unicode = finalUnicode))
            }
        }
        return result
    }

    private fun findBestBaseIndex(
        working: List<GlyphPosition>,
        consumed: BooleanArray,
        diacriticIndex: Int,
        g: GlyphPosition,
        kind: DiacriticKind,
        strictOverlapRequired: Boolean,
        fromIdx: Int,
        toIdx: Int
    ): Int {
        val dCenterX = g.x + g.width * 0.5f
        var bestIdx = -1
        var bestScore = Float.MAX_VALUE
        for (j in fromIdx..toIdx) {
            if (j == diacriticIndex || consumed[j]) continue
            val base = working[j]
            if (abs(base.rotationDeg - g.rotationDeg) > 12f) continue
            val baseText = base.unicode
            if (baseText.isEmpty()) continue

            val refFont = maxOf(base.fontSizePt, g.fontSizePt, 5f)
            val baseDiff = g.baselineY - base.baselineY
            val verticalOk = if (kind.isLowerMark) {
                baseDiff in (-refFont * 0.40f)..(refFont * 0.85f)
            } else {
                baseDiff in (-refFont * 0.95f)..(refFont * 0.40f)
            }
            if (!verticalOk) continue

            // Coarse horizontal proximity filter before invoking tryCompose
            if (dCenterX < base.x - refFont || dCenterX > base.xEnd + refFont) continue

            val composed = tryCompose(baseText, kind, dCenterX, base) ?: continue
            val targetCenterX = composed.targetCenterX
            val dx = abs(dCenterX - targetCenterX)
            val maxDx = if (strictOverlapRequired) {
                maxOf(composed.targetWidth * 0.58f, refFont * 0.28f)
            } else {
                maxOf(composed.targetWidth * 0.88f, refFont * 0.44f)
            }
            if (dx > maxDx) continue

            val score = dx + abs(baseDiff) * 0.35f
            if (score < bestScore) {
                bestScore = score
                bestIdx = j
            }
        }
        return bestIdx
    }

    /**
     * Repairs unmistakable UTF-8-decoded-as-ISO-8859-1 mojibake in PDF metadata strings
     * (for example `"DissertaÃ§Ã£o de Mestrado"` -> `"Dissertação de Mestrado"`).
     */
    fun repairMetadataMojibake(raw: String?): String? {
        if (raw.isNullOrEmpty()) return raw
        val cleaned = sanitizeDecodedString(raw)
        if (!MOJIBAKE_HINT_REGEX.containsMatchIn(cleaned)) return cleaned
        return try {
            val bytes = cleaned.toByteArray(Charsets.ISO_8859_1)
            val decoded = String(bytes, Charsets.UTF_8)
            if (decoded.contains('\uFFFD')) cleaned else Normalizer.normalize(decoded, Normalizer.Form.NFC)
        } catch (_: Exception) {
            cleaned
        }
    }

    private data class ComposeCandidate(
        val newText: String,
        val targetCenterX: Float,
        val targetWidth: Float
    )

    private fun tryCompose(
        baseText: String,
        kind: DiacriticKind,
        accentCenterX: Float,
        baseGlyph: GlyphPosition
    ): ComposeCandidate? {
        if (baseText.length == 1) {
            val repl = composeChar(baseText[0], kind) ?: return null
            return ComposeCandidate(
                newText = repl.toString(),
                targetCenterX = baseGlyph.x + baseGlyph.width * 0.5f,
                targetWidth = baseGlyph.width.coerceAtLeast(baseGlyph.fontSizePt * 0.35f)
            )
        }
        // Multi-character glyph run (e.g. ligature or word chunk emitted in one TextPosition)
        if (baseText.length in 2..24) {
            val charWidth = (baseGlyph.width / baseText.length).coerceAtLeast(baseGlyph.fontSizePt * 0.32f)
            var bestIdx = -1
            var bestDist = Float.MAX_VALUE
            var bestRepl = ' '
            for (k in baseText.indices) {
                val repl = composeChar(baseText[k], kind) ?: continue
                val cx = baseGlyph.x + (k + 0.5f) * charWidth
                val dist = abs(accentCenterX - cx)
                if (dist < bestDist) {
                    bestDist = dist
                    bestIdx = k
                    bestRepl = repl
                }
            }
            if (bestIdx >= 0) {
                val sb = StringBuilder(baseText)
                sb.setCharAt(bestIdx, bestRepl)
                return ComposeCandidate(
                    newText = sb.toString(),
                    targetCenterX = baseGlyph.x + (bestIdx + 0.5f) * charWidth,
                    targetWidth = charWidth
                )
            }
        }
        return null
    }

    private fun classifyStandaloneDiacritic(text: String): Pair<DiacriticKind, Boolean>? {
        if (text.length != 1) {
            val trimmed = text.trim()
            if (trimmed.length != 1) return null
            return classifySingleDiacriticChar(trimmed[0])
        }
        return classifySingleDiacriticChar(text[0])
    }

    private fun classifySingleDiacriticChar(ch: Char): Pair<DiacriticKind, Boolean>? = when (ch) {
        '\u0301', '\u00B4', '\u02CA' -> DiacriticKind.ACUTE to false
        '\u0300', '\u02CB' -> DiacriticKind.GRAVE to false
        '`' -> DiacriticKind.GRAVE to true
        '\u0302', '\u02C6' -> DiacriticKind.CIRCUMFLEX to false
        '^' -> DiacriticKind.CIRCUMFLEX to true
        '\u0303', '\u02DC' -> DiacriticKind.TILDE to false
        '~' -> DiacriticKind.TILDE to true
        '\u0308', '\u00A8' -> DiacriticKind.DIAERESIS to false
        '\u0327', '\u00B8' -> DiacriticKind.CEDILLA to false
        '\u030A', '\u02DA' -> DiacriticKind.RING to false
        '\u030C', '\u02C7' -> DiacriticKind.CARON to false
        '\u0304', '\u00AF' -> DiacriticKind.MACRON to false
        '\u0306', '\u02D8' -> DiacriticKind.BREVE to false
        else -> null
    }

    private fun composeChar(base: Char, kind: DiacriticKind): Char? {
        val normalizedBase = if (base == '\u0131') 'i' else base
        return when (kind) {
            DiacriticKind.ACUTE -> when (normalizedBase) {
                'a' -> 'á'; 'A' -> 'Á'
                'e' -> 'é'; 'E' -> 'É'
                'i' -> 'í'; 'I' -> 'Í'
                'o' -> 'ó'; 'O' -> 'Ó'
                'u' -> 'ú'; 'U' -> 'Ú'
                'y' -> 'ý'; 'Y' -> 'Ý'
                'c' -> 'ć'; 'C' -> 'Ć'
                'n' -> 'ń'; 'N' -> 'Ń'
                's' -> 'ś'; 'S' -> 'Ś'
                'z' -> 'ź'; 'Z' -> 'Ź'
                else -> null
            }
            DiacriticKind.GRAVE -> when (normalizedBase) {
                'a' -> 'à'; 'A' -> 'À'
                'e' -> 'è'; 'E' -> 'È'
                'i' -> 'ì'; 'I' -> 'Ì'
                'o' -> 'ò'; 'O' -> 'Ò'
                'u' -> 'ù'; 'U' -> 'Ù'
                else -> null
            }
            DiacriticKind.CIRCUMFLEX -> when (normalizedBase) {
                'a' -> 'â'; 'A' -> 'Â'
                'e' -> 'ê'; 'E' -> 'Ê'
                'i' -> 'î'; 'I' -> 'Î'
                'o' -> 'ô'; 'O' -> 'Ô'
                'u' -> 'û'; 'U' -> 'Û'
                else -> null
            }
            DiacriticKind.TILDE -> when (normalizedBase) {
                'a' -> 'ã'; 'A' -> 'Ã'
                'o' -> 'õ'; 'O' -> 'Õ'
                'n' -> 'ñ'; 'N' -> 'Ñ'
                'i' -> 'ĩ'; 'I' -> 'Ĩ'
                'u' -> 'ũ'; 'U' -> 'Ũ'
                else -> null
            }
            DiacriticKind.DIAERESIS -> when (normalizedBase) {
                'a' -> 'ä'; 'A' -> 'Ä'
                'e' -> 'ë'; 'E' -> 'Ë'
                'i' -> 'ï'; 'I' -> 'Ï'
                'o' -> 'ö'; 'O' -> 'Ö'
                'u' -> 'ü'; 'U' -> 'Ü'
                'y' -> 'ÿ'; 'Y' -> 'Ÿ'
                else -> null
            }
            DiacriticKind.CEDILLA -> when (normalizedBase) {
                'c' -> 'ç'; 'C' -> 'Ç'
                's' -> 'ş'; 'S' -> 'Ş'
                't' -> 'ţ'; 'T' -> 'Ţ'
                else -> null
            }
            DiacriticKind.RING -> when (normalizedBase) {
                'a' -> 'å'; 'A' -> 'Å'
                'u' -> 'ů'; 'U' -> 'Ů'
                else -> null
            }
            DiacriticKind.CARON -> when (normalizedBase) {
                'c' -> 'č'; 'C' -> 'Č'
                's' -> 'š'; 'S' -> 'Š'
                'z' -> 'ž'; 'Z' -> 'Ž'
                'e' -> 'ě'; 'E' -> 'Ě'
                'r' -> 'ř'; 'R' -> 'Ř'
                else -> null
            }
            DiacriticKind.MACRON -> when (normalizedBase) {
                'a' -> 'ā'; 'A' -> 'Ā'
                'e' -> 'ē'; 'E' -> 'Ē'
                'i' -> 'ī'; 'I' -> 'Ī'
                'o' -> 'ō'; 'O' -> 'Ō'
                'u' -> 'ū'; 'U' -> 'Ū'
                else -> null
            }
            DiacriticKind.BREVE -> when (normalizedBase) {
                'a' -> 'ă'; 'A' -> 'Ă'
                'g' -> 'ğ'; 'G' -> 'Ğ'
                'u' -> 'ŭ'; 'U' -> 'Ŭ'
                else -> null
            }
        }
    }

    private fun needsStringSanitization(input: String): Boolean {
        for (ch in input) {
            if (ch.code >= 0x00A0 && (
                    ch == '\u00A0' ||
                        ch == '\u00AD' ||
                        ch in '\u2000'..'\u200D' ||
                        ch == '\u2010' ||
                        ch == '\u2011' ||
                        ch == '\u202F' ||
                        ch == '\u205F' ||
                        ch == '\uFEFF' ||
                        ch in '\uFB00'..'\uFB06' ||
                        ch in '\u0300'..'\u036F'
                    )
            ) {
                return true
            }
        }
        return false
    }

    private fun sanitizeDecodedString(input: String): String {
        if (input.isEmpty() || !needsStringSanitization(input)) return input

        val sb = StringBuilder(input.length + 2)
        for (ch in input) {
            when (ch) {
                // Convert non-breaking and fixed-width Unicode spaces to regular collapsible space
                '\u00A0', '\u2000', '\u2001', '\u2002', '\u2003', '\u2004', '\u2005',
                '\u2006', '\u2007', '\u2008', '\u2009', '\u200A', '\u202F', '\u205F' -> sb.append(' ')
                // Zero-width space / joiners / BOM: strip so words do not fracture mid-token
                '\u200B', '\u200C', '\u200D', '\uFEFF' -> Unit
                // Soft hyphen and Unicode hyphens -> ASCII '-' so dehyphenation across line breaks works
                '\u00AD', '\u2010', '\u2011' -> sb.append('-')
                // Alphabetic presentation ligatures
                '\uFB00' -> sb.append("ff")
                '\uFB01' -> sb.append("fi")
                '\uFB02' -> sb.append("fl")
                '\uFB03' -> sb.append("ffi")
                '\uFB04' -> sb.append("ffl")
                '\uFB05', '\uFB06' -> sb.append("st")
                else -> sb.append(ch)
            }
        }
        val transformed = sb.toString()
        // If string contains combining mark + base letter (not standalone combining mark), fold to NFC
        return if (transformed.length >= 2 && transformed.any { it in '\u0300'..'\u036F' }) {
            Normalizer.normalize(transformed.replace("\u0131", "i"), Normalizer.Form.NFC)
        } else {
            transformed
        }
    }

    private fun resolveAdobeGlyphName(rawName: String): String? {
        var name = rawName.trimStart('/')
        // Strip font subset prefix like "ABCDEF+ccedilla"
        val plusIdx = name.indexOf('+')
        if (plusIdx in 1..8) name = name.substring(plusIdx + 1)
        // Track whether this was a small-caps glyph (e.g. "ccedilla.sc" -> "ç" or "Ccedilla.sc" -> "Ç")
        val baseName = name.substringBefore('.')

        AGL_MAP[baseName]?.let { return it }

        // /uni00E7 or /uni00660069 (concatenated 4-hex UTF-16 units)
        if (baseName.startsWith("uni") && baseName.length >= 7 && (baseName.length - 3) % 4 == 0) {
            val hex = baseName.substring(3)
            if (hex.all { it.isDigit() || it in 'a'..'f' || it in 'A'..'F' }) {
                val sb = StringBuilder()
                var k = 0
                while (k < hex.length) {
                    val cp = hex.substring(k, k + 4).toIntOrNull(16) ?: return null
                    if (cp >= 0x20 && cp !in 0xE000..0xF8FF) sb.append(cp.toChar())
                    k += 4
                }
                if (sb.isNotEmpty()) return sb.toString()
            }
        }

        // /u00E7 or /u1E9E
        if (baseName.startsWith("u") && baseName.length in 5..7) {
            val hex = baseName.substring(1)
            if (hex.all { it.isDigit() || it in 'a'..'f' || it in 'A'..'F' }) {
                val cp = hex.toIntOrNull(16)
                if (cp != null && cp in 0x20..0x10FFFF && cp !in 0xE000..0xF8FF) {
                    return String(Character.toChars(cp))
                }
            }
        }

        // Normalized snake/case fallback (e.g., "c_cedilla", "a_tilde")
        val compact = baseName.replace("_", "")
        AGL_MAP[compact]?.let { return it }
        if (baseName.length == 1 && baseName[0].isLetterOrDigit()) return baseName

        return null
    }

    private fun decodeWinAnsiByte(code: Int): Char? = when (code) {
        in 0xA0..0xFF -> if (code == 0xA0) ' ' else code.toChar()
        0x80 -> '\u20AC'
        0x82 -> '\u201A'
        0x83 -> '\u0192'
        0x84 -> '\u201E'
        0x85 -> '\u2026'
        0x86 -> '\u2020'
        0x87 -> '\u2021'
        0x88 -> '\u02C6'
        0x89 -> '\u2030'
        0x8A -> '\u0160'
        0x8B -> '\u2039'
        0x8C -> '\u0152'
        0x8E -> '\u017D'
        0x91 -> '\u2018'
        0x92 -> '\u2019'
        0x93 -> '\u201C'
        0x94 -> '\u201D'
        0x95 -> '\u2022'
        0x96 -> '\u2013'
        0x97 -> '\u2014'
        0x98 -> '\u02DC'
        0x99 -> '\u2122'
        0x9A -> '\u0161'
        0x9B -> '\u203A'
        0x9C -> '\u0153'
        0x9E -> '\u017E'
        0x9F -> '\u0178'
        else -> null
    }

    private const val LOCAL_DIACRITIC_WINDOW = 80
    private val MOJIBAKE_HINT_REGEX = Regex("Ã[¡©­³º£µ¢ª´§€‰Š‹Œ]|Â[ºª°§]")

    private val AGL_MAP: Map<String, String> = mapOf(
        // Portuguese, Spanish, French, German, and Pan-European accented letters
        "aacute" to "á", "Aacute" to "Á",
        "agrave" to "à", "Agrave" to "À",
        "acircumflex" to "â", "Acircumflex" to "Â",
        "atilde" to "ã", "Atilde" to "Ã",
        "adieresis" to "ä", "Adieresis" to "Ä",
        "aring" to "å", "Aring" to "Å",
        "ae" to "æ", "AE" to "Æ",
        "ccedilla" to "ç", "Ccedilla" to "Ç",
        "cacute" to "ć", "Cacute" to "Ć",
        "ccaron" to "č", "Ccaron" to "Č",
        "eacute" to "é", "Eacute" to "É",
        "egrave" to "è", "Egrave" to "È",
        "ecircumflex" to "ê", "Ecircumflex" to "Ê",
        "edieresis" to "ë", "Edieresis" to "Ë",
        "iacute" to "í", "Iacute" to "Í",
        "igrave" to "ì", "Igrave" to "Ì",
        "icircumflex" to "î", "Icircumflex" to "Î",
        "idieresis" to "ï", "Idieresis" to "Ï",
        "dotlessi" to "\u0131",
        "ntilde" to "ñ", "Ntilde" to "Ñ",
        "nacute" to "ń", "Nacute" to "Ń",
        "oacute" to "ó", "Oacute" to "Ó",
        "ograve" to "ò", "Ograve" to "Ò",
        "ocircumflex" to "ô", "Ocircumflex" to "Ô",
        "otilde" to "õ", "Otilde" to "Õ",
        "odieresis" to "ö", "Odieresis" to "Ö",
        "oslash" to "ø", "Oslash" to "Ø",
        "oe" to "œ", "OE" to "Œ",
        "scaron" to "š", "Scaron" to "Š",
        "germandbls" to "ß",
        "uacute" to "ú", "Uacute" to "Ú",
        "ugrave" to "ù", "Ugrave" to "Ù",
        "ucircumflex" to "û", "Ucircumflex" to "Û",
        "udieresis" to "ü", "Udieresis" to "Ü",
        "yacute" to "ý", "Yacute" to "Ý",
        "ydieresis" to "ÿ", "Ydieresis" to "Ÿ",
        "zcaron" to "ž", "Zcaron" to "Ž",
        // Standalone diacritic glyphs (subsequently fused by normalizeGlyphList)
        "acute" to "\u00B4", "acutecomb" to "\u0301",
        "grave" to "\u02CB", "gravecomb" to "\u0300",
        "circumflex" to "\u02C6", "circumflexcomb" to "\u0302",
        "tilde" to "\u02DC", "tildecomb" to "\u0303",
        "dieresis" to "\u00A8", "dieresiscomb" to "\u0308",
        "cedilla" to "\u00B8", "cedillacomb" to "\u0327",
        "macron" to "\u00AF", "breve" to "\u02D8",
        "dotaccent" to "\u02D9", "ring" to "\u02DA",
        "caron" to "\u02C7", "hungarumlaut" to "\u02DD",
        // Ligatures
        "fi" to "fi", "fl" to "fl", "ff" to "ff", "ffi" to "ffi", "ffl" to "ffl",
        // Typography, ordinals, and symbols
        "space" to " ", "nbspace" to " ", "uni00A0" to " ",
        "ordfeminine" to "ª", "ordmasculine" to "º",
        "exclamdown" to "¡", "questiondown" to "¿",
        "guillemotleft" to "«", "guillemotright" to "»",
        "guilsinglleft" to "‹", "guilsinglright" to "›",
        "endash" to "–", "emdash" to "—", "hyphen" to "-", "softhyphen" to "-", "minus" to "−",
        "quoteleft" to "‘", "quoteright" to "’",
        "quotedblleft" to "“", "quotedblright" to "”",
        "quotesinglbase" to "‚", "quotedblbase" to "„",
        "bullet" to "•", "ellipsis" to "…", "periodcentered" to "·",
        "degree" to "°", "section" to "§", "paragraph" to "¶",
        "dagger" to "†", "daggerdbl" to "‡",
        "copyright" to "©", "registered" to "®", "trademark" to "™",
        "Euro" to "€", "euro" to "€", "sterling" to "£", "cent" to "¢", "yen" to "¥",
        "plusminus" to "±", "multiply" to "×", "divide" to "÷",
        "onehalf" to "½", "onequarter" to "¼", "threequarters" to "¾",
        "onesuperior" to "¹", "twosuperior" to "²", "threesuperior" to "³"
    )
}
