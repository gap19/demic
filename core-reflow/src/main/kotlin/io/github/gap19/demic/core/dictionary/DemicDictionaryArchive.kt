package io.github.gap19.demic.core.dictionary

import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.util.LinkedHashMap
import java.util.zip.Inflater

/**
 * Zero-dependency reader for Demic's block-compressed `.demicdict` v1 binary archives.
 *
 * Keeps only the sparse block directory (~25 KB) in memory and inflates individual
 * 20 KB DEFLATE blocks on demand from a read-only [ByteBuffer] (such as an APK
 * memory-mapped asset slice), achieving sub-millisecond lookups with negligible RAM.
 */
class DemicDictionaryArchive private constructor(
    val language: DictionaryLanguage,
    private val buffer: ByteBuffer,
    private val closeAction: (() -> Unit)? = null
) : Closeable {

    private data class BlockPointer(
        val offset: Int,
        val compressedLen: Int,
        val firstKey: ByteArray
    )

    data class RawArchiveEntry(
        val key: String,
        val headword: String,
        val portugueseTranslations: List<String>,
        val alsoFormOf: List<String>,
        val senses: List<DictionarySense>
    )

    val totalEntries: Int
    val totalRedirects: Int
    private val entryDir: List<BlockPointer>
    private val redirectDir: List<BlockPointer>

    private val blockCache = LinkedHashMap<Int, ByteArray>(24, 0.75f, true)
    private val inflater = Inflater()
    private val scratchChunk = ByteArray(24576)
    private var closed = false

    init {
        val hdr = sliceAt(0, HEADER_SIZE)
        val m0 = hdr.get().toInt().toChar()
        val m1 = hdr.get().toInt().toChar()
        val m2 = hdr.get().toInt().toChar()
        val m3 = hdr.get().toInt().toChar()
        require("$m0$m1$m2$m3" == "DDIC") { "Invalid .demicdict magic header" }
        val version = hdr.short.toInt() and 0xFFFF
        require(version == 1) { "Unsupported .demicdict version: $version" }
        hdr.get(); hdr.get() // 2-byte language tag

        val entryBlockCount = hdr.int
        val redirectBlockCount = hdr.int
        val entryIndexOffset = hdr.int
        val redirectIndexOffset = hdr.int
        totalEntries = hdr.int
        totalRedirects = hdr.int

        entryDir = readDirectory(entryIndexOffset, redirectIndexOffset - entryIndexOffset, entryBlockCount)
        redirectDir = readDirectory(redirectIndexOffset, buffer.capacity() - redirectIndexOffset, redirectBlockCount)
    }

    fun findEntry(normalizedKey: String): RawArchiveEntry? {
        if (normalizedKey.isEmpty() || entryDir.isEmpty()) return null
        val targetBytes = normalizedKey.toByteArray(Charsets.UTF_8)
        val blockIdx = findBlockIndex(entryDir, targetBytes)
        if (blockIdx < 0) return null

        val ptr = entryDir[blockIdx]
        val raw = loadInflatedBlock(ptr.offset, ptr.compressedLen)
        val bb = ByteBuffer.wrap(raw).order(ByteOrder.BIG_ENDIAN)
        val count = bb.short.toInt() and 0xFFFF

        for (i in 0 until count) {
            val keyBytes = readBytesU16(bb)
            val cmp = compareUtf8Unsigned(keyBytes, targetBytes)
            if (cmp == 0) {
                val headword = readStringU16(bb)
                val ptStr = readStringU16(bb)
                val alsoStr = readStringU16(bb)
                val senseCount = bb.get().toInt() and 0xFF
                val senses = ArrayList<DictionarySense>(senseCount)
                for (s in 0 until senseCount) {
                    val pos = readStringU8(bb)
                    val def = readStringU16(bb)
                    senses.add(DictionarySense(pos, def))
                }
                return RawArchiveEntry(
                    key = normalizedKey,
                    headword = headword,
                    portugueseTranslations = splitList(ptStr),
                    alsoFormOf = splitList(alsoStr),
                    senses = senses
                )
            } else {
                // Skip remaining fields of this record
                skipU16(bb) // headword
                skipU16(bb) // ptStr
                skipU16(bb) // alsoStr
                val senseCount = bb.get().toInt() and 0xFF
                for (s in 0 until senseCount) {
                    skipU8(bb)
                    skipU16(bb)
                }
                if (cmp > 0) return null
            }
        }
        return null
    }

    fun findRedirectTarget(variantKey: String): String? {
        if (variantKey.isEmpty() || redirectDir.isEmpty()) return null
        val targetBytes = variantKey.toByteArray(Charsets.UTF_8)
        val blockIdx = findBlockIndex(redirectDir, targetBytes)
        if (blockIdx < 0) return null

        val ptr = redirectDir[blockIdx]
        val raw = loadInflatedBlock(ptr.offset, ptr.compressedLen)
        val bb = ByteBuffer.wrap(raw).order(ByteOrder.BIG_ENDIAN)
        val count = bb.short.toInt() and 0xFFFF

        for (i in 0 until count) {
            val keyBytes = readBytesU16(bb)
            val cmp = compareUtf8Unsigned(keyBytes, targetBytes)
            if (cmp == 0) {
                return readStringU16(bb)
            } else {
                skipU16(bb)
                if (cmp > 0) return null
            }
        }
        return null
    }

    private fun readDirectory(offset: Int, length: Int, count: Int): List<BlockPointer> {
        if (count <= 0 || length <= 0) return emptyList()
        val bb = sliceAt(offset, length)
        val list = ArrayList<BlockPointer>(count)
        for (i in 0 until count) {
            val bOffset = bb.int
            val compLen = bb.int
            val firstKey = readBytesU16(bb)
            list.add(BlockPointer(bOffset, compLen, firstKey))
        }
        return list
    }

    private fun findBlockIndex(dir: List<BlockPointer>, target: ByteArray): Int {
        var lo = 0
        var hi = dir.lastIndex
        var ans = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val cmp = compareUtf8Unsigned(dir[mid].firstKey, target)
            if (cmp <= 0) {
                ans = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        return ans
    }

    @Synchronized
    private fun loadInflatedBlock(offset: Int, compressedLen: Int): ByteArray {
        if (closed) throw IOException("Dictionary archive is closed")
        blockCache[offset]?.let { return it }
        val compBytes = ByteArray(compressedLen)
        val slice = sliceAt(offset, compressedLen)
        slice.get(compBytes)

        inflater.reset()
        inflater.setInput(compBytes)
        var total = 0
        var buf = ByteArray(24576)
        while (!inflater.finished()) {
            val n = inflater.inflate(scratchChunk)
            if (n <= 0) {
                if (inflater.needsInput() || inflater.needsDictionary()) break
            } else {
                if (total + n > buf.size) {
                    buf = buf.copyOf(maxOf(buf.size * 2, total + n))
                }
                System.arraycopy(scratchChunk, 0, buf, total, n)
                total += n
            }
        }
        val out = if (total == buf.size) buf else buf.copyOf(total)
        if (blockCache.size >= 20) {
            val eldestKey = blockCache.keys.firstOrNull()
            if (eldestKey != null) blockCache.remove(eldestKey)
        }
        blockCache[offset] = out
        return out
    }

    private fun sliceAt(offset: Int, length: Int): ByteBuffer {
        if (offset < 0 || length < 0 || offset.toLong() + length.toLong() > buffer.capacity().toLong()) {
            throw IOException("Corrupted .demicdict slice (offset=$offset, length=$length, capacity=${buffer.capacity()})")
        }
        val dup = buffer.duplicate()
        dup.position(offset)
        dup.limit(offset + length)
        return dup.slice().order(ByteOrder.BIG_ENDIAN)
    }

    private fun readBytesU16(bb: ByteBuffer): ByteArray {
        val len = bb.short.toInt() and 0xFFFF
        val arr = ByteArray(len)
        bb.get(arr)
        return arr
    }

    private fun readStringU16(bb: ByteBuffer): String = String(readBytesU16(bb), Charsets.UTF_8)

    private fun readStringU8(bb: ByteBuffer): String {
        val len = bb.get().toInt() and 0xFF
        val arr = ByteArray(len)
        bb.get(arr)
        return String(arr, Charsets.UTF_8)
    }

    private fun skipU16(bb: ByteBuffer) {
        val len = bb.short.toInt() and 0xFFFF
        bb.position(bb.position() + len)
    }

    private fun skipU8(bb: ByteBuffer) {
        val len = bb.get().toInt() and 0xFF
        bb.position(bb.position() + len)
    }

    private fun splitList(raw: String): List<String> {
        if (raw.isBlank()) return emptyList()
        val delim = if (raw.contains('\t')) '\t' else ','
        return raw.split(delim).map { it.trim() }.filter { it.isNotEmpty() }
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        blockCache.clear()
        try { inflater.end() } catch (_: Exception) {}
        closeAction?.invoke()
    }

    companion object {
        private const val HEADER_SIZE = 32

        fun openFile(file: File, language: DictionaryLanguage): DemicDictionaryArchive {
            val raf = RandomAccessFile(file, "r")
            return try {
                val mapped = raf.channel.map(FileChannel.MapMode.READ_ONLY, 0L, raf.length())
                DemicDictionaryArchive(language, mapped) {
                    try { raf.close() } catch (_: Exception) {}
                }
            } catch (t: Throwable) {
                try { raf.close() } catch (_: Exception) {}
                throw t
            }
        }

        fun fromByteBuffer(
            buffer: ByteBuffer,
            language: DictionaryLanguage,
            onClose: (() -> Unit)? = null
        ): DemicDictionaryArchive = DemicDictionaryArchive(language, buffer, onClose)

        internal fun compareUtf8Unsigned(a: ByteArray, b: ByteArray): Int {
            val minLen = minOf(a.size, b.size)
            for (i in 0 until minLen) {
                val av = a[i].toInt() and 0xFF
                val bv = b[i].toInt() and 0xFF
                if (av != bv) return av - bv
            }
            return a.size - b.size
        }
    }
}
