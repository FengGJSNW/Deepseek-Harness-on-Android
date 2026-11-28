package dev.deepseek.mobile.harness

import android.content.res.AssetManager
import android.util.AtomicFile
import java.io.File
import java.io.FileNotFoundException
import org.json.JSONArray
import org.json.JSONObject

/** Text-only skills: assets remain in the APK; only user choices are persisted. */
internal class BuiltinSkills(private val assets: AssetManager, private val stateFile: File) {
    private val catalog by lazy {
        val data =
            assets.open("builtin-skills/catalog.json").use {
                JSONObject(it.boundedBytes(32 * 1024).decodeToString(throwOnInvalidSequence = true))
            }
        require(data.getInt("version") == 1) { "不支持的内置技能索引" }
        val rows = data.getJSONArray("skills")
        require(rows.length() in 1..32)
        List(rows.length()) { index ->
                val row = rows.getJSONObject(index)
                val name = row.getString("name")
                val description = row.getString("description")
                require(name.length in 1..64 && name.matches(Regex("[a-z0-9]+(?:-[a-z0-9]+)*")))
                require(description.length in 1..1024)
                InstalledSkill("builtin:$name", name, description, "", true)
            }
            .also { require(it.distinctBy { row -> row.name }.size == it.size) }
    }

    fun list(): List<InstalledSkill> =
        synchronized(stateLock) {
            val state = state()
            catalog.mapNotNull { skill ->
                val value = state.opt(skill.name)
                require(value == null || value is JSONObject) { "内置技能选择数据无效" }
                val choice = value as? JSONObject
                if (choice != null) {
                    require(choice.opt("enabled") is Boolean && choice.opt("removed") is Boolean) {
                        "内置技能选择数据无效"
                    }
                }
                if (choice?.getBoolean("removed") == true) null
                else skill.copy(enabled = choice?.getBoolean("enabled") ?: true)
            }
        }

    fun enable(id: String, enabled: Boolean) = change(id, enabled, removed = false)

    fun remove(id: String) = change(id, enabled = false, removed = true)

    /** Explicit user action only. Custom packages are stored separately and never changed. */
    fun restore() = synchronized(stateLock) { save(JSONObject()) }

    fun preview(id: String): String {
        val skill = catalog.firstOrNull { it.id == id } ?: error("没有此内置技能")
        return assets.open("builtin-skills/${skill.name}/SKILL.md").use {
            it.boundedBytes(128 * 1024).decodeToString(throwOnInvalidSequence = true)
        }
    }

    fun read(id: String, path: String, offset: Int): JSONObject {
        require(path == "SKILL.md") { "此内置技能仅包含 SKILL.md" }
        val text = preview(id)
        val start = offset.coerceIn(0, text.length)
        val end = (start + 12_000).coerceAtMost(text.length)
        return JSONObject()
            .put("path", path)
            .put("text", text.substring(start, end))
            .put("nextOffset", if (end == text.length) JSONObject.NULL else end)
            .put("files", JSONArray().put("SKILL.md"))
            .put("builtin", true)
    }

    private fun change(id: String, enabled: Boolean, removed: Boolean) =
        synchronized(stateLock) {
            val skill = catalog.firstOrNull { it.id == id } ?: error("没有此内置技能")
            val state = state()
            state.put(skill.name, JSONObject().put("enabled", enabled).put("removed", removed))
            save(state)
        }

    private fun state(): JSONObject {
        val atomic = AtomicFile(stateFile)
        val input =
            try {
                atomic.openRead()
            } catch (error: FileNotFoundException) {
                if (!stateFile.exists() && !File(stateFile.path + ".bak").exists())
                    return JSONObject()
                throw error
            }
        return input.use {
            JSONObject(it.boundedBytes(32 * 1024).decodeToString(throwOnInvalidSequence = true))
        }
    }

    private fun save(state: JSONObject) {
        val atomic = AtomicFile(stateFile)
        val output = atomic.startWrite()
        try {
            output.write(state.toString().toByteArray(Charsets.UTF_8))
            atomic.finishWrite(output)
        } catch (error: Throwable) {
            atomic.failWrite(output)
            throw error
        }
    }

    companion object {
        // Serialize atomic-file reads/writes even when settings and tests use separate stores.
        private val stateLock = Any()
    }
}
