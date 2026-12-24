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
    fun repair(directory: File, standard: File? = null): Boolean {
        if (slots.isEmpty()) return false
        val target = File(directory, "global.bin")
        val index = if (target.exists()) {
            readIndex(target) ?: throw IOException("Unreadable global index")
        } else {
            JSONArray()
        }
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
        if (!changed) return false
        val data = index.toString().encodeToByteArray()
        val time = System.currentTimeMillis()
        replace(target, data, time)
        if (standard != null) replace(standard, RpgSaveFormat.encodeMzPayload(data), time)
        return true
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
        fun replace(target: File, data: ByteArray, time: Long) {
            if (data.size > RpgSaveLimits.MAX_SAVE_BYTES) throw IOException("MZ payload too large")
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
