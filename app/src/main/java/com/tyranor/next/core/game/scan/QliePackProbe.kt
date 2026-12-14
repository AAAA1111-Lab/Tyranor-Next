package com.tyranor.next.core.game.scan

import java.util.Locale

/**
 * QLIE（FilePack 1.0 / 2.0 / 3.0 / 3.1）引擎通用档案探测工具。
 *
 * 探测依据为 FilePack 封包末尾固定 28 字节尾标（无需解压或解密目录）：
 * - `[0..16)`：`FilePackVer1.0\0\0` / `FilePackVer2.0\0\0` / `FilePackVer3.0\0\0` / `FilePackVer3.1\0\0`
 * - `[16..20)`：小端无符号 32 位条目数（`1..1_000_000`）
 * - `[20..28)`：小端无符号 64 位索引偏移（非负，且须小于 `fileSize - 28`）
 *
 * 本工具只负责通用格式识别，不维护作品清单、密钥或可执行文件名白名单；能否运行由外置宿主判定。
 */
internal object QliePackProbe {
    const val TRAILER_LEN = 28
    const val MAX_PROBED_PACKS = 16
    const val MAX_FILE_COUNT = 1_000_000L

    private val MAGICS: List<ByteArray> = listOf(
        "FilePackVer1.0\u0000\u0000".toByteArray(Charsets.US_ASCII),
        "FilePackVer2.0\u0000\u0000".toByteArray(Charsets.US_ASCII),
        "FilePackVer3.0\u0000\u0000".toByteArray(Charsets.US_ASCII),
        "FilePackVer3.1\u0000\u0000".toByteArray(Charsets.US_ASCII),
    )

    internal data class Trailer(
        val version: String,
        val fileCount: Long,
        val indexOffset: Long,
    )

    /**
     * 同一次尾读取得的实际文件长度与末尾字节。
     * 当 `fileSize < TRAILER_LEN` 时 `tail` 为 `null`，便于在 SAF 缺失 `COLUMN_SIZE` 时
     * 仍跳过短文件而不消耗探测额度，并在校验时始终使用真实文件长度约束索引上界。
     */
    internal class TailSample(
        val tail: ByteArray?,
        val fileSize: Long,
    )

    fun parseTrailer(tail: ByteArray?, fileSize: Long? = null): Trailer? {
        if (tail == null || tail.size < TRAILER_LEN) return null
        val start = tail.size - TRAILER_LEN
        val matched = MAGICS.firstOrNull { magic ->
            magic.indices.all { i -> tail[start + i] == magic[i] }
        } ?: return null
        val fileCount = readU32Le(tail, start + 16)
        if (fileCount <= 0L || fileCount > MAX_FILE_COUNT) return null
        val indexOffset = readI64Le(tail, start + 20)
        if (indexOffset < 0L) return null
        if (fileSize != null && (fileSize < TRAILER_LEN.toLong() || indexOffset >= fileSize - TRAILER_LEN.toLong())) {
            return null
        }
        val version = String(matched, 0, 14, Charsets.US_ASCII)
        return Trailer(version, fileCount, indexOffset)
    }

    fun <T> isValidQlieDirectory(
        packCandidates: List<Pair<String, T>>,
        tailOf: (T) -> TailSample?,
        sizeOf: (T) -> Long?,
    ): Boolean {
        if (packCandidates.isEmpty()) return false
        val ordered = packCandidates.sortedWith(
            compareBy<Pair<String, T>>(
                { packSortPriority(it.first) },
                { packNumericIndex(it.first) },
                { it.first.lowercase(Locale.ROOT) },
            ),
        )
        var probed = 0
        for ((_, node) in ordered) {
            if (probed >= MAX_PROBED_PACKS) break
            val knownSize = sizeOf(node)
            if (knownSize != null && knownSize < TRAILER_LEN.toLong()) continue
            val sample = tailOf(node)
            if (sample != null && sample.fileSize < TRAILER_LEN.toLong()) continue
            probed++
            if (sample != null && parseTrailer(sample.tail, sample.fileSize) != null) return true
        }
        return false
    }

    private fun packSortPriority(lowerName: String): Int =
        if (packNumericIndex(lowerName) != Long.MAX_VALUE) 0 else 1

    private fun packNumericIndex(lowerName: String): Long {
        val base = lowerName.lowercase(Locale.ROOT)
        if (!base.startsWith("data") || !base.endsWith(".pack")) return Long.MAX_VALUE
        val digits = base.removePrefix("data").removeSuffix(".pack")
        if (digits.isEmpty() || !digits.all { it in '0'..'9' }) return Long.MAX_VALUE
        return digits.toLongOrNull() ?: Long.MAX_VALUE
    }

    private fun readU32Le(buf: ByteArray, offset: Int): Long =
        (buf[offset].toLong() and 0xFFL) or
            ((buf[offset + 1].toLong() and 0xFFL) shl 8) or
            ((buf[offset + 2].toLong() and 0xFFL) shl 16) or
            ((buf[offset + 3].toLong() and 0xFFL) shl 24)

    private fun readI64Le(buf: ByteArray, offset: Int): Long {
        var value = 0L
        for (i in 0 until 8) {
            value = value or ((buf[offset + i].toLong() and 0xFFL) shl (i * 8))
        }
        return value
    }
}
