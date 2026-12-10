package com.tyranor.next.core.game.scan

/**
 * Minori（PAZ / Musica）引擎通用档案探测工具。
 *
 * 依据 GARbro `PazOpener`（v0 / v1+）与实测 Minori 封包结构：
 * 1. 核心封包组合（根目录直接文件、忽略大小写）：必须存在 `scr.paz`，且至少存在 2 个伴生核心包
 *    （`bg.paz`、`sys.paz`、`bgm.paz`、`voice.paz`、`se.paz`、`mov.paz`、`st.paz`）。
 *    `*_cn.paz`、`PM*.paz` 等附加/汉化补丁包不单独触发识别。
 * 2. PAZ 头部校验（只读前 36 字节，不写死任何固定 XOR 密钥或游戏专用密钥）：
 *    - v1+（36 字节头）：以 `raw[35]` 为 XOR 密钥解码前 36 字节，前 32 字节内须含 NUL 终止的非空可打印
 *      ASCII 前缀（NUL 之后允许存在原版打包器未清零字节），后 4 字节小端 `index_size` 须满足
 *      `>= 8`、8 字节对齐（Blowfish 分组）、`<= 16 MiB` 且 `36 + index_size <= fileSize`；
 *      同目录命中的全部核心包解码后前缀须一致。
 *    - v0（无 32 字节前缀的早期 4 字节头）：以 `raw[3]` 为 XOR 密钥解码前 4 字节得到小端 `index_size`，
 *      须满足 `>= 8`、8 字节对齐、`<= 16 MiB` 且 `4 + index_size < fileSize`；同目录命中的全部核心包
 *      须共享同一 `xorKey`。
 *
 * 分卷档案（`bg.paz` 后续的 `bg.pazA`…）只由首卷 `bg.paz` 参与识别，续卷名不在核心包集合内。
 *
 * 本工具只负责「识别 Minori 引擎」，不限制具体作品；能否运行由外置宿主在启动时判定。
 */
internal object MinoriPazProbe {
    const val PAZ_V1_HEADER_LEN = 36
    const val PAZ_V0_HEADER_LEN = 4
    const val MIN_INDEX_SIZE = 8L
    const val MAX_INDEX_SIZE = 16L * 1024L * 1024L
    const val MIN_COMPANION_COUNT = 2
    const val SCRIPT_ARCHIVE_NAME = "scr.paz"

    val COMPANION_ARCHIVES: Set<String> = setOf(
        "bg.paz",
        "sys.paz",
        "bgm.paz",
        "voice.paz",
        "se.paz",
        "mov.paz",
        "st.paz",
    )

    val CORE_ARCHIVES: Set<String> = COMPANION_ARCHIVES + SCRIPT_ARCHIVE_NAME

    internal data class PazV1Header(
        val prefix: String,
        val indexSize: Long,
        val xorKey: Int,
    )

    internal data class PazV0Header(
        val indexSize: Long,
        val xorKey: Int,
    )

    fun parseV1Header(
        head: ByteArray?,
        fileSize: Long? = null,
        headBufferLimit: Int = EthornellArchiveProbe.MAX_BYTES,
    ): PazV1Header? {
        if (head == null || head.size < PAZ_V1_HEADER_LEN) return null
        val xorKey = head[35].toInt() and 0xFF
        val decoded = ByteArray(PAZ_V1_HEADER_LEN) { index ->
            ((head[index].toInt() and 0xFF) xor xorKey).toByte()
        }
        var nulPos = -1
        for (index in 0 until 32) {
            val value = decoded[index].toInt() and 0xFF
            if (value == 0) {
                nulPos = index
                break
            }
            if (value !in 0x20..0x7E) return null
        }
        if (nulPos <= 0) return null
        val prefix = String(decoded, 0, nulPos, Charsets.US_ASCII)
        val indexSize = readLittleEndianU32(decoded, 32)
        if (!isValidIndexSize(indexSize)) return null
        val upperBound = effectiveUpperBound(head, fileSize, headBufferLimit)
        if (upperBound != null && PAZ_V1_HEADER_LEN.toLong() + indexSize > upperBound) return null
        return PazV1Header(prefix = prefix, indexSize = indexSize, xorKey = xorKey)
    }

    fun parseV0Header(
        head: ByteArray?,
        fileSize: Long? = null,
        headBufferLimit: Int = EthornellArchiveProbe.MAX_BYTES,
    ): PazV0Header? {
        if (head == null || head.size < PAZ_V0_HEADER_LEN) return null
        val xorKey = head[3].toInt() and 0xFF
        val decoded = ByteArray(PAZ_V0_HEADER_LEN) { index ->
            ((head[index].toInt() and 0xFF) xor xorKey).toByte()
        }
        val indexSize = readLittleEndianU32(decoded, 0)
        if (!isValidIndexSize(indexSize)) return null
        val upperBound = effectiveUpperBound(head, fileSize, headBufferLimit)
        // v0 无前缀魔数，严格要求除索引外存在数据区，避免截断或极小伪文件误判。
        if (upperBound != null && PAZ_V0_HEADER_LEN.toLong() + indexSize >= upperBound) return null
        return PazV0Header(indexSize = indexSize, xorKey = xorKey)
    }

    fun <T> isValidMinoriDirectory(
        coreArchiveNodes: Map<String, List<T>>,
        headOf: (T) -> ByteArray?,
        sizeOf: (T) -> Long?,
        headBufferLimit: Int = EthornellArchiveProbe.MAX_BYTES,
    ): Boolean {
        val scrNodes = coreArchiveNodes[SCRIPT_ARCHIVE_NAME].orEmpty()
        if (scrNodes.isEmpty()) return false
        val companionEntries = coreArchiveNodes.entries.filter { (name, nodes) ->
            name != SCRIPT_ARCHIVE_NAME && name in COMPANION_ARCHIVES && nodes.isNotEmpty()
        }
        if (companionEntries.size < MIN_COMPANION_COUNT) return false

        // 缓存本次校验已读取的头与大小，避免 v1+ -> v0 回退时重复读盘。
        val readCache = HashMap<T, Pair<ByteArray?, Long?>>()
        fun headerAndSize(node: T): Pair<ByteArray?, Long?> =
            readCache.getOrPut(node) { headOf(node) to sizeOf(node) }

        // 路径 1：v1+（36 字节头），要求 scr.paz 与所有已命中的伴生核心包均通过 v1+ 校验且前缀一致。
        val scrV1Prefixes = scrNodes.mapNotNull { node ->
            val (head, size) = headerAndSize(node)
            parseV1Header(head, size, headBufferLimit)?.prefix
        }.toSet()
        if (scrV1Prefixes.isNotEmpty()) {
            val allCompanionsMatchPrefix = scrV1Prefixes.any { expectedPrefix ->
                companionEntries.all { (_, nodes) ->
                    nodes.any { node ->
                        val (head, size) = headerAndSize(node)
                        parseV1Header(head, size, headBufferLimit)?.prefix == expectedPrefix
                    }
                }
            }
            if (allCompanionsMatchPrefix) return true
        }

        // 路径 2：v0（早期 4 字节头），要求 scr.paz 与所有已命中的伴生核心包均通过 v0 校验且共享 xorKey。
        val scrV0Keys = scrNodes.mapNotNull { node ->
            val (head, size) = headerAndSize(node)
            parseV0Header(head, size, headBufferLimit)?.xorKey
        }.toSet()
        if (scrV0Keys.isNotEmpty()) {
            val allCompanionsMatchKey = scrV0Keys.any { expectedKey ->
                companionEntries.all { (_, nodes) ->
                    nodes.any { node ->
                        val (head, size) = headerAndSize(node)
                        parseV0Header(head, size, headBufferLimit)?.xorKey == expectedKey
                    }
                }
            }
            if (allCompanionsMatchKey) return true
        }

        return false
    }

    private fun readLittleEndianU32(bytes: ByteArray, offset: Int): Long =
        (bytes[offset].toLong() and 0xFFL) or
            ((bytes[offset + 1].toLong() and 0xFFL) shl 8) or
            ((bytes[offset + 2].toLong() and 0xFFL) shl 16) or
            ((bytes[offset + 3].toLong() and 0xFFL) shl 24)

    private fun isValidIndexSize(indexSize: Long): Boolean =
        indexSize >= MIN_INDEX_SIZE &&
            indexSize <= MAX_INDEX_SIZE &&
            (indexSize and 7L) == 0L

    private fun effectiveUpperBound(head: ByteArray, fileSize: Long?, headBufferLimit: Int): Long? =
        when {
            head.size < headBufferLimit && fileSize != null -> minOf(fileSize, head.size.toLong())
            head.size < headBufferLimit -> head.size.toLong()
            else -> fileSize
        }
}
