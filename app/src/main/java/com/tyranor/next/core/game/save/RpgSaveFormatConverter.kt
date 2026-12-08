package com.tyranor.next.core.game.save

import com.tyranor.next.core.engine.EngineType
import kotlinx.coroutines.CancellationException
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * RPG Maker MV/MZ 标准存档（JoiPlay/PC）→ Tyranor 格式的转化。
 *
 * MV 两侧内容字节级一致，转化是纯改名；MZ 的标准负载是 deflate 流而引擎侧读明文 JSON，
 * 复制时由 [RpgSaveFormat.decodeMzPayload] 补一次解压。候选不可用（坏负载、写盘或留底失败）时
 * 按顺序回退到同槽位的下一份副本。
 *
 * 三参数 [convert] 的目标是引擎实际读写的生效存档目录（独立存档开启时为外部目录，否则
 * `<游戏根>/savedata`）；两参数的兼容重载固定写 `<游戏根>/savedata`。源可以是该目录本身、
 * 历史 `Savedata/`，也可以是标准侧 `<内容根>/save`。转化按文件名映射生成 Tyranor 命名文件，
 * 源文件移入其所在目录的 `original/` 留底。
 *
 * 规则：
 * - 按**槽位**处理：`global` / `config` / `fileN`（MV 另含 `.bak`）各自一个目标；同槽位的
 *   规范名与 `_N` 副本一起处理，只写一个引擎读到的代表文件。
 * - 「复制代表内容到目标名 → 全部源文件移入 `original/` 留底」，MV 字节级一致；MZ 解压后写出。
 *   代表文件优先取无后缀规范名；只有副本时取修改时间较新者
 *   （见 [RpgSaveFormat.standardCandidateComparator]）。
 * - 目标文件已存在时**跳过不覆盖**：该槽位全部源文件留底成功才计 skipped，部分留底失败计 failed。
 * - 单槽位失败只影响该槽位：源文件原样保留、清理半成品目标，计入 failed。
 * - 同槽位其余副本只留底归置（计入 [RpgSaveFormat.ConvertResult.duplicates]；目标已存在时，
 *   被归置的副本同样计入该字段）。
 * - `key_<sha256>.bin` 哈希存档是 Tyranor 自身写入形态（引擎按确定性哈希名读写），只统计不处理。
 */
object RpgSaveFormatConverter {

    /**
     * 把 [gameRoot] 下的标准存档转化为 Tyranor 格式（非独立存档布局的兼容入口）：
     * 扫描 `<游戏根>/savedata` 与历史 `Savedata/`，输出到引擎读写的 `savedata`。
     *
     * 独立存档开启时引擎实际读写外部目录，调用方应改用 [convert] 传入生效目录。
     *
     * @throws IOException 存档目录无法创建时抛出（调用方据此提示启动失败）。
     */
    @Throws(IOException::class)
    fun convert(gameRoot: File, engine: EngineType): RpgSaveFormat.ConvertResult =
        convert(
            outputDir = RpgSaveFormat.saveDirectory(gameRoot),
            sourceDirs = listOf(RpgSaveFormat.saveDirectory(gameRoot), File(gameRoot, "Savedata")),
            engine = engine,
        )

    /**
     * 把 [sourceDirs] 中检测到的标准存档转化为 Tyranor 格式，输出到 [outputDir]
     * （引擎实际读写的生效存档目录，与同步侧一致）。
     *
     * 规则：
     * - 按槽位处理：同槽位的规范名与 `_N` 副本只转化一份代表文件，其余副本同样移入 `original/`。
     * - 代表文件「复制源内容到目标名 → 全部源文件移入其所在目录的 `original/` 留底」，
     *   MV 字节级一致；MZ 解压成明文 JSON 后写出。
     * - 目标文件已存在时**跳过不覆盖**：该槽位全部源文件留底成功才计 skipped，部分留底失败计 failed。
     * - 单槽位失败只影响该槽位：源文件原样保留、清理半成品目标，计入 failed。
     * - 其余同槽位副本计入 [RpgSaveFormat.ConvertResult.duplicates]，不影响 converted/skipped。
     * - `key_<sha256>.bin` 哈希存档是 Tyranor 自身写入形态（引擎按确定性哈希名读写），只统计不处理。
     *
     * @throws IOException [outputDir] 无法创建时抛出（调用方据此提示启动失败）。
     */
    @Throws(IOException::class)
    fun convert(outputDir: File, sourceDirs: List<File>, engine: EngineType): RpgSaveFormat.ConvertResult {
        if (!RpgSaveFormat.isRpgWebEngine(engine)) {
            return RpgSaveFormat.ConvertResult(0, 0, 0, 0)
        }
        val detection = RpgSaveFormat.detectInDirs(sourceDirs, engine)
        if (detection.standardFiles.isEmpty()) {
            return RpgSaveFormat.ConvertResult(0, 0, 0, detection.hashedCount)
        }
        if (!outputDir.exists() && !outputDir.mkdirs() && !outputDir.isDirectory) {
            throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE, detail = outputDir.absolutePath)
        }
        var converted = 0
        var skipped = 0
        var failed = 0
        var duplicates = 0
        // 目标目录只枚举一次：既用于「目标已存在」判定，也避免每个槽位都 listFiles。
        // 枚举失败不能当作「没有目标」继续写：那会用 rename 静默覆盖既有引擎存档。
        val existingFiles = outputDir.listFiles()
            ?: throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE, detail = outputDir.absolutePath)
        // 同槽位的规范名与 `_N` 副本必须一起处理：只转化其中一个，剩下的会永远留在标准目录，
        // 外部表现就是「只转化了一部分存档」。按槽位分组后选代表文件，其余副本留底归置。
        RpgSaveFormat.standardSlots(detection.standardFiles, engine).forEach slotLoop@ { (slot, files) ->
            // 规范名优先；只有副本时取较新者（旧留底可能被恢复操作刷新过 mtime，不能直接比时间）
            val ordered = files.sortedWith(RpgSaveFormat.standardCandidateComparator(engine))
            val targetName = RpgSaveFormat.tyranorNameForSlot(slot, engine)
            if (targetName == null) {
                failed += ordered.size
                return@slotLoop
            }
            // 该槽位是否已有 Tyranor 存档：不限于规范名——MV 引擎会**优先**读 legacy 名
            // （RPG *.bin），若只检查规范名就会再写一份哈希文件，形成同槽位两份且被 legacy
            // 遮蔽。先把引擎读不出的目标留底（MZ 同步/导入写进的 deflate 流、0 字节残留、
            // 空 legacy 名——后者会遮蔽新写入的哈希目标），再判断是否还有可读目标。
            val existingTargets = existingFiles.filter {
                it.isFile && RpgSaveFormat.tyranorSlot(it.name, engine) == slot
            }
            for (invalid in existingTargets.filterNot { isEngineReadableTarget(it, engine) }) {
                if (!preserve(invalid, engine)) {
                    // 留底失败必须中止整个槽位：否则随后的 REPLACE 会销毁未留底的引擎存档
                    failed += ordered.size
                    return@slotLoop
                }
            }
            if (existingTargets.any { isEngineReadableTarget(it, engine) }) {
                var slotFailures = 0
                ordered.forEachIndexed { index, source ->
                    if (preserve(source, engine)) {
                        // 代表文件（目录内的规范名/较新副本）只是跳过；其余副本是留底归置
                        if (index > 0) duplicates++
                    } else {
                        slotFailures++
                    }
                }
                if (slotFailures == 0) skipped++ else failed += slotFailures
                return@slotLoop
            }
            val target = File(outputDir, targetName)
            // 代表文件优先规范名；若该候选不可用（典型是 MZ 坏 deflate，或它所在目录的
            // `original/` 无法创建），按顺序回退到下一份副本——否则一份坏档/一个不可写目录
            // 会让整个槽位永远转不进去、每次启动重复询问。copyAtomically 失败不会留下半成品目标。
            var selected: File? = null
            for (candidate in ordered) {
                if (copyAndPreserve(candidate, target, engine)) {
                    selected = candidate
                    break
                }
            }
            val winner = selected
            if (winner == null) {
                // 全部候选都不可用：源文件原样留在标准目录，下次重试
                failed += ordered.size
                return@slotLoop
            }
            converted++
            // 其余同槽位副本（含载荷不可用/目录不可写而回退掉的候选）只做留底归置
            ordered.filter { it != winner }.forEach { duplicate ->
                if (preserve(duplicate, engine)) duplicates++ else failed++
            }
        }
        return RpgSaveFormat.ConvertResult(converted, skipped, failed, detection.hashedCount, duplicates)
    }

    /**
     * 该文件能否被引擎按 Tyranor 侧存档读取：MV 只要非空即可（引擎自己解 LZString）；
     * MZ 引擎读明文 JSON，首字节是 `{`/`[` 才算可读——deflate 流（同步/导入按字节写进的
     * PC 存档）与 0 字节残留都不可读，需要先留底再重写。
     */
    private fun isEngineReadableTarget(file: File, engine: EngineType): Boolean {
        if (!file.isFile || file.length() == 0L) return false
        if (engine != EngineType.RPG_MZ) return true
        val head = ByteArray(256)
        val read = runCatching { file.inputStream().use { it.read(head) } }.getOrDefault(-1)
        if (read <= 0) return false
        val text = String(head, 0, read, Charsets.UTF_8).trimStart()
        return text.startsWith("{") || text.startsWith("[")
    }

    /**
     * 目标已存在时由调用方保证不进入；先写同目录临时文件再 rename，避免留下截断文件。
     *
     * **载荷转码**：MZ 的标准存档是 deflate 二进制流，而 Tyranor 引擎侧存的是明文 JSON
     * （hook 跳过了 `jsonToZip`）。这里对 MZ 做一次解压，写出引擎能直接读的 JSON；
     * 解压失败说明源文件不是合法 `.rmmzsave`，按失败处理而不是写出坏文件。
     * MV 不转码（两版都是 LZString 文本，逐字节复制即可）。
     */
    @Throws(IOException::class)
    private fun copyAtomically(source: File, target: File, engine: EngineType) {
        val parent = target.parentFile ?: throw IOException("no parent for ${target.absolutePath}")
        if (!parent.isDirectory && !parent.mkdirs() && !parent.isDirectory) {
            throw IOException("cannot create ${parent.absolutePath}")
        }
        val payload: ByteArray = if (RpgSaveFormat.needsPayloadTranscode(engine)) {
            val packed = source.readBytes()
            RpgSaveFormat.decodeMzPayload(packed)
                ?: throw IOException("not a valid MZ save payload: ${source.absolutePath}")
        } else {
            source.readBytes()
        }
        // 空存档不是合法载荷：不能把 0 字节目标当成功写出（引擎会读到空档，且同槽位副本被留底降级）
        if (payload.isEmpty()) throw IOException("empty save payload: ${source.absolutePath}")
        val tmp = File(parent, target.name + ".fmt_tmp." + System.nanoTime())
        try {
            FileOutputStream(tmp).use { out ->
                out.write(payload)
                out.fd.sync()
            }
            // 用 REPLACE_EXISTING：`File.renameTo` 在 Windows 上不会覆盖已存在目标，
            // 而 0 字节残留目标需要被替换（调用方只把非空目标当「已存在」）。
            var moved = false
            try {
                Files.move(
                    tmp.toPath(),
                    target.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING,
                )
                moved = true
            } catch (_: AtomicMoveNotSupportedException) {
                // 文件系统不支持原子替换：退回下面的非原子替换
            } catch (_: IOException) {
                // 原子移动在部分平台/文件系统组合上直接失败：同样退回非原子替换
            } catch (_: UnsupportedOperationException) {
                // 个别 provider 对 ATOMIC_MOVE + REPLACE_EXISTING 组合直接拒绝
            }
            if (!moved) {
                try {
                    Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
                } catch (failure: IOException) {
                    // 替换失败只能放弃本文件：直接向最终路径复制不是原子操作，进程中途被杀会留下
                    // 半成品目标——下一轮会把它当作「已存在」跳过，源文件被移入 original/ 后数据卡死。
                    // 抛错则源文件原样保留在活动目录，临时文件由 finally 清理，调用方可回退到下一份副本。
                    throw IOException("cannot atomically replace ${target.absolutePath}", failure)
                }
            }
            // rename 已成功：此后不得再抛异常，否则目标已落地却被当成候选失败。
            runCatching { target.setLastModified(source.lastModified()) }
        } finally {
            if (tmp.exists()) tmp.delete()
        }
    }

    /**
     * 尝试用 [source] 作代表：复制成功后再留底；任一步失败都清掉本轮目标并返回 false，
     * 由调用方回退到下一份同槽位副本。取消原样传播。
     */
    private fun copyAndPreserve(source: File, target: File, engine: EngineType): Boolean {
        try {
            copyAtomically(source, target, engine)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return false
        }
        if (preserve(source, engine)) return true
        // 留底失败不算转化成功：清掉刚写的目标，让下一份候选可以重写。
        runCatching { target.delete() }
        return false
    }

    /**
     * 留底的异常收敛：`SecurityException` 等非预期异常只让本槽位计失败，不能从 `convert()`
     * 逸出（否则单槽位失败会影响其它槽位）；取消原样传播（AGENTS：取消不得被吞掉）。
     */
    private fun preserve(source: File, engine: EngineType): Boolean = try {
        moveToOriginal(source, engine)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        false
    }

    /**
     * 源文件移入其所在目录的 `original/`；重名时在**规范名**上追加 `_1`/`_2`… 避免覆盖既有留底。
     *
     * 副本名（`file1_1.rpgsave`）先收敛回规范名（`file1.rpgsave`）再找空位，因此同一槽位的
     * 多轮留底始终是 `file1.rpgsave` / `file1_1.rpgsave` / `file1_2.rpgsave` 这一条序列，
     * 不会累积成 `file1_1_1.rpgsave`。编号只表示处理顺序，不表示内容新旧。
     *
     * @return 源文件是否已成功留底（不在活动目录）。false 时调用方必须记为失败：
     *   否则结果会报告成功、但标准源文件仍在活动目录，下次检测重复提示转化。
     */
    private fun moveToOriginal(source: File, engine: EngineType): Boolean {
        if (!source.exists()) return true
        val originalDir = File(source.parentFile, RpgSaveFormat.ORIGINAL_DIR)
        if (!originalDir.isDirectory && !originalDir.mkdirs() && !originalDir.isDirectory) return false
        // 副本先收敛回规范名再找空位：同一槽位的多轮留底始终是一条连续编号序列，
        // 不会累积成 file1_1_1.rpgsave。编号只表示处理顺序，不表示内容新旧。
        val target = RpgSaveFormat.uniqueBackupTarget(originalDir, source.name, engine, canonicalize = true)
            ?: return false
        if (source.renameTo(target)) return true
        // rename 跨设备/被占用时退回复制+删除；必须确认源已移走才算成功
        runCatching {
            source.copyTo(target, overwrite = false)
            source.delete()
        }
        return !source.exists()
    }
}
