package com.tyranor.next.core.game.save

import com.core.rpgmaker.RpgSaveLimits
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Locale

/** global 的时间戳不能代表每个进度槽位。覆盖前保留两侧索引，按各槽位的胜方取插件信息。 */
internal class RpgMzGlobalInfo(
    standard: File? = null,
    tyranor: File? = null,
    preferTyranor: Boolean = false,
) {
    private val pc = if (preferTyranor) null else readIndex(standard)
    private val local = readIndex(tyranor)
    private val slots = mutableMapOf<Int, Boolean>()

    fun select(slot: String, standardWins: Boolean) {
        if (!slot.startsWith("file")) return
        val id = slot.substring(4).toIntOrNull() ?: return
        if (id in 0..999) slots[id] = standardWins
    }

    @Throws(IOException::class)
    fun repair(directory: File, standard: File? = null, pending: File? = null): Boolean {
        if (slots.isEmpty()) return false
        val target = File(directory, "global.bin")
        val index = if (target.exists()) {
            readIndex(target) ?: throw IOException("Unreadable global index")
        } else {
            JSONArray()
        }
        val data = merge(directory, index) ?: return false
        val time = System.currentTimeMillis()
        if (pending != null) {
            val previous = if (target.exists()) target.readBytes() else byteArrayOf()
            stage(pending, fingerprint(directory, previous), data)
        }
        replace(target, data, time)
        if (standard != null) replace(standard, RpgSaveFormat.encodeMzPayload(data), time)
        pending?.delete()
        return true
    }

    // global 按整体时间决胜前，先保住已同步进度对应的插件字段。
    fun stageBeforeOverwrite(directory: File, winner: File, loser: File, pending: File): Boolean {
        if (slots.isEmpty() || pc == null || local == null) return false
        val previous = RpgSaveFormat.decodeMzPayload(winner.readBytes()) ?: return false
        val other = RpgSaveFormat.decodeMzPayload(loser.readBytes()) ?: return false
        if (previous.contentEquals(other)) return false
        val index = readIndex(winner) ?: throw IOException("Unreadable global index")
        val data = merge(directory, index) ?: return false
        // 中断时输方可能尚未被覆盖，也可能已与胜方对齐。两种状态均可续写。
        val identities = fingerprint(directory, previous) + TWO_SNAPSHOTS + fingerprint(directory, other)
        stage(pending, identities, data)
        return true
    }

    private fun stage(pending: File, identities: ByteArray, data: ByteArray) {
        if (data.size > RpgSaveLimits.MAX_SAVE_BYTES) throw IOException("MZ payload too large")
        val body = identities + data
        replace(pending, MessageDigest.getInstance("SHA-256").digest(body) + body, System.currentTimeMillis(), MAX_PENDING_BYTES)
    }

    private fun merge(directory: File, index: JSONArray): ByteArray? {
        val title = (0 until index.length()).firstNotNullOfOrNull { index.optJSONObject(it)?.optString("title") }.orEmpty()
        var changed = false
        for ((id, standardWins) in slots) {
            val existing = index.optJSONObject(id)
            val selected = (if (standardWins) pc else local)?.optJSONObject(id)
                ?: existing ?: local?.optJSONObject(id) ?: pc?.optJSONObject(id)
                ?: recover(File(directory, "file$id.bin"), title) ?: continue
            if (existing?.toString() == selected.toString()) continue
            index.put(id, selected)
            changed = true
        }
        if (!changed) return null
        return index.toString().encodeToByteArray()
    }

    private fun readIndex(file: File?): JSONArray? {
        if (file == null || !file.isFile || file.length() !in 1..RpgSaveLimits.MAX_SAVE_BYTES) return null
        return try {
            val data = RpgSaveFormat.decodeMzPayload(file.readBytes()) ?: return null
            if (data.size > RpgSaveLimits.MAX_SAVE_BYTES) return null
            JSONArray(data.decodeToString())
        } catch (_: JSONException) {
            null
        } catch (_: IOException) {
            null
        }
    }

    private fun recover(file: File, title: String): JSONObject? {
        if (!file.isFile || file.length() !in 1..RpgSaveLimits.MAX_SAVE_BYTES) return null
        val save = try {
            JSONObject(file.readText())
        } catch (_: JSONException) {
            return null
        }
        val system = save.optJSONObject("system") ?: return null
        val party = save.optJSONObject("party") ?: return null
        val members = party.optJSONArray("_actors") ?: return null
        val actors = save.optJSONObject("actors")?.optJSONArray("_data")
        val faces = JSONArray()
        val characters = JSONArray()
        for (i in 0 until minOf(members.length(), 4)) {
            val actor = actors?.optJSONObject(members.optInt(i)) ?: continue
            faces.put(JSONArray().put(actor.optString("_faceName")).put(actor.optInt("_faceIndex")))
            characters.put(JSONArray().put(actor.optString("_characterName")).put(actor.optInt("_characterIndex")))
        }
        val seconds = system.optLong("_framesOnSave").coerceAtLeast(0) / 60
        return JSONObject()
            .put("title", title)
            .put("characters", characters)
            .put("faces", faces)
            .put("playtime", String.format(Locale.ROOT, "%02d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60))
            .put("timestamp", file.lastModified())
            .put("gold", party.optLong("_gold"))
    }

    companion object {
        private const val DIGEST_BYTES = 32
        // 旧记录在两个摘要后直接跟 JSON 数组；零字节标记带有另一侧快照的记录。
        private const val TWO_SNAPSHOTS: Byte = 0
        private const val MAX_PENDING_BYTES = RpgSaveLimits.MAX_SAVE_BYTES + 3 * DIGEST_BYTES + 1

        private fun fingerprint(directory: File, data: ByteArray): ByteArray =
            MessageDigest.getInstance("SHA-256").apply {
                update(directory.canonicalPath.encodeToByteArray())
                update(0.toByte())
            }.digest(data)

        fun resume(directory: File, standard: File, pending: File): Boolean {
            if (!pending.exists()) return false
            if (pending.length() !in (2 * DIGEST_BYTES + 1L)..MAX_PENDING_BYTES) throw IOException("Invalid pending index")
            val record = pending.readBytes()
            val digest = MessageDigest.getInstance("SHA-256")
            digest.update(record, DIGEST_BYTES, record.size - DIGEST_BYTES)
            if (!digest.digest().contentEquals(record.copyOfRange(0, DIGEST_BYTES))) {
                throw IOException("Damaged pending index")
            }
            val previous = record.copyOfRange(DIGEST_BYTES, 2 * DIGEST_BYTES)
            var offset = 2 * DIGEST_BYTES
            val alternate = if (record[offset] == TWO_SNAPSHOTS) {
                offset += 1 + DIGEST_BYTES
                if (record.size <= offset) throw IOException("Invalid pending index")
                record.copyOfRange(offset - DIGEST_BYTES, offset)
            } else null
            val data = record.copyOfRange(offset, record.size)
            val target = File(directory, "global.bin")
            val missing = mutableListOf<File>()
            for (file in listOf(target, standard)) {
                if (file.length() > RpgSaveLimits.MAX_SAVE_BYTES) throw IOException("MZ payload too large")
                val current = if (file.exists()) RpgSaveFormat.decodeMzPayload(file.readBytes()) else byteArrayOf()
                if (data.contentEquals(current)) continue
                val identity = current?.let { fingerprint(directory, it) }
                if (identity == null || (!previous.contentEquals(identity) && !identity.contentEquals(alternate))) {
                    // 用户更换目录或写入了另一版索引，交回正常冲突处理。
                    pending.delete()
                    return false
                }
                missing += file
            }
            val time = System.currentTimeMillis()
            for (file in missing) {
                replace(file, if (file == target) data else RpgSaveFormat.encodeMzPayload(data), time)
            }
            pending.delete()
            return missing.isNotEmpty()
        }

        fun replace(target: File, data: ByteArray, time: Long, limit: Long = RpgSaveLimits.MAX_SAVE_BYTES) {
            if (data.size > limit) throw IOException("MZ payload too large")
            val parent = target.parentFile ?: throw IOException("Missing save directory")
            if (!parent.isDirectory && !parent.mkdirs() && !parent.isDirectory) throw IOException("Missing save directory")
            val tmp = File.createTempFile("mz-", ".tmp", parent)
            try {
                FileOutputStream(tmp).use { out ->
                    out.write(data)
                    out.fd.sync()
                }
                tmp.setLastModified(time)
                Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } finally {
                tmp.delete()
            }
        }
    }
}
