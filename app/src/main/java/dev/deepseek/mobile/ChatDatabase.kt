package dev.deepseek.mobile

import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

internal fun chatId() = UUID.randomUUID().toString().replace("-", "")

internal fun textPart(text: String) = chatJson("type" to "text", "text" to text)

internal fun digest(data: ByteArray) =
    MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }

internal class ChatDatabase(
    val root: File,
    val maintenance: ChatMaintenanceGate = ChatMaintenanceGate(),
) {
    val blobs = File(root, "attachments").apply { mkdirs() }
    private var connection = SQLiteDatabase.openOrCreateDatabase(File(root, "chat.sqlite3"), null)
    val db: SQLiteDatabase
        get() {
            maintenance.checkAccess()
            check(connection.isOpen) { "Chat 数据库已关闭" }
            return connection
        }

    @Volatile private var databaseId = ""

    init {
        initialize(recoverInterrupted = true)
    }

    private fun initialize(recoverInterrupted: Boolean) {
        db.enableWriteAheadLogging()
        db.setForeignKeyConstraintsEnabled(true)
        SCHEMA.trimIndent().split(';').map(String::trim).filter(String::isNotEmpty).forEach {
            db.execSQL(it)
        }
        tx {
            if (rows("PRAGMA table_info(chat_usage)").none { it.getString("name") == "model" }) {
                exec("ALTER TABLE chat_usage ADD COLUMN model TEXT")
                if (
                    rows(
                            "SELECT 1 FROM sqlite_master WHERE type='table' AND name='chat_usage_models'",
                        )
                        .isNotEmpty()
                ) {
                    exec(
                        "UPDATE chat_usage SET model=(SELECT m.model FROM chat_usage_models m WHERE m.message=chat_usage.message)",
                    )
                }
            }
            exec("INSERT OR IGNORE INTO meta VALUES('id',?)", UUID.randomUUID().toString())
            exec("INSERT OR IGNORE INTO meta VALUES('revision','0')")
            if (recoverInterrupted) {
                exec(
                    "UPDATE messages SET status='failed',error='服务已重启，可以重试' WHERE status IN ('streaming','queued')",
                )
                exec("UPDATE turns SET status='failed' WHERE status IN ('running','queued')")
            }
        }
        databaseId = get("SELECT v FROM meta WHERE k='id'").getString("v")
    }

    val id: String
        get() = databaseId

    fun exec(sql: String, vararg args: Any?) = maintenance.operation { db.execSQL(sql, args) }

    @Synchronized
    fun <T> tx(body: () -> T): T = maintenance.operation {
        db.beginTransaction()
        try {
            val result = body()
            exec("UPDATE meta SET v=CAST(v AS INTEGER)+1 WHERE k='revision'")
            db.setTransactionSuccessful()
            result
        } finally {
            db.endTransaction()
        }
    }

    fun rows(sql: String, vararg args: Any): List<JSONObject> = maintenance.operation {
        db.rawQuery(sql, args.map { it.toString() }.toTypedArray()).use { c ->
            buildList {
                while (c.moveToNext()) add(
                    JSONObject().apply {
                        c.columnNames.forEachIndexed { i, key ->
                            when (c.getType(i)) {
                                Cursor.FIELD_TYPE_INTEGER -> put(key, c.getLong(i))
                                Cursor.FIELD_TYPE_STRING -> put(key, c.getString(i))
                            }
                        }
                    },
                )
            }
        }
    }

    /** Only callable from a drained maintenance permit; do not copy a live WAL database. */
    @Synchronized
    internal fun checkpointForMaintenance() {
        check(maintenance.isPaused)
        db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { cursor ->
            check(cursor.moveToFirst() && cursor.getInt(0) == 0) { "Chat 数据库仍有读写占用" }
        }
    }

    @Synchronized
    internal fun closeForMaintenance() {
        checkpointForMaintenance()
        db.close()
    }

    /** Failure cleanup must not depend on checkpoint succeeding. Admission remains closed. */
    @Synchronized
    internal fun abortReopenForMaintenance() {
        check(maintenance.isPaused)
        maintenance.checkAccess()
        connection.close()
    }

    /** Opens the caller's already installed/rolled-back database; never creates a missing file. */
    @Synchronized
    internal fun reopenForMaintenance(restored: Boolean) {
        check(maintenance.isPaused && !connection.isOpen)
        val file = File(root, "chat.sqlite3")
        check(file.isFile) { "Chat 数据库文件不存在，请先恢复原文件" }
        connection = SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE)
        try {
            db.rawQuery("PRAGMA quick_check", null).use { cursor ->
                check(cursor.moveToFirst() && cursor.getString(0) == "ok" && !cursor.moveToNext()) {
                    "Chat 数据库校验失败"
                }
            }
            // A valid SQLite file is not necessarily a Chat database.
            check(
                get("SELECT v FROM meta WHERE k='id'")
                    .getString("v")
                    .matches(Regex("[A-Za-z0-9_-]{1,128}")),
            ) {
                "Chat 服务标识无效"
            }
            val tables =
                rows("SELECT name FROM sqlite_master WHERE type='table'")
                    .map { it.getString("name") }
                    .toSet()
            check(
                setOf(
                        "meta",
                        "templates",
                        "roles",
                        "rooms",
                        "members",
                        "messages",
                        "files",
                        "turns",
                        "bot_queue",
                        "reception",
                    )
                    .all { it in tables },
            ) {
                "Chat 数据库结构不完整"
            }
            initialize(recoverInterrupted = false)
            if (restored)
                tx {
                    exec("DELETE FROM reception")
                    exec(
                        "UPDATE bot_queue SET state='skipped' WHERE state IN ('queued','dispatched')",
                    )
                    exec("UPDATE turns SET status='cancelled' WHERE status IN ('queued','running')")
                    exec(
                        "UPDATE messages SET status='cancelled',error='恢复后未自动续发，请确认后重试' WHERE status IN ('queued','streaming')",
                    )
                }
        } catch (failure: Throwable) {
            try {
                connection.close()
            } catch (cleanup: Throwable) {
                failure.addSuppressed(cleanup)
            }
            throw failure
        }
    }

    fun get(sql: String, vararg args: Any) = rows(sql, *args).firstOrNull() ?: error("记录不存在")

    fun room(id: String) = get("SELECT * FROM rooms WHERE id=?", id)

    fun role(id: String) =
        get(
            "SELECT roles.*, ref AS model_override FROM roles LEFT JOIN role_models ON role_models.role=roles.id WHERE roles.id=?",
            id,
        )

    fun members(room: String) =
        rows("SELECT role FROM members WHERE room=? ORDER BY rowid", room).map {
            it.getString("role")
        }

    fun file(id: String) = get("SELECT * FROM files WHERE id=?", id)

    fun blob(id: String) = File(blobs, file(id).getString("hash"))

    @Synchronized
    fun upload(bytes: ByteArray, name: String, mime: String): JSONObject = maintenance.operation {
        require(bytes.size <= 32 * 1024 * 1024)
        val hash = digest(bytes)
        val id = digest((hash + "\u0000" + name + "\u0000" + mime).toByteArray())
        val dest = File(blobs, hash)
        if (!dest.exists()) {
            val tmp = File.createTempFile("upload", null, blobs)
            try {
                tmp.writeBytes(bytes)
                check(tmp.renameTo(dest))
            } finally {
                tmp.delete()
            }
        }
        tx {
            exec(
                "INSERT OR IGNORE INTO files VALUES(?,?,?,?,?)",
                id,
                name.take(180),
                mime,
                bytes.size,
                hash,
            )
            file(id)
        }
    }

    fun message(id: String) = unpack(get("SELECT * FROM messages WHERE id=?", id))

    fun unpack(m: JSONObject): JSONObject {
        val parts = JSONArray(m.getString("parts"))
        if (m.optString("author") != "user") {
            for (i in 0 until parts.length()) {
                val part = parts.getJSONObject(i)
                if (part.optString("type") == "text")
                    part.put("text", ChatReplyCodec.historicalText(part.optString("text")))
            }
        }
        m.put("parts", parts)
        if (m.optString("author") == "user" && m.optString("status") == "sent") {
            rows("SELECT due FROM reception WHERE event=?", m.getString("id")).firstOrNull()?.let {
                m.put("pendingUntil", it.getLong("due"))
            }
        }
        return m
    }

    fun append(
        room: String,
        author: String,
        parts: JSONArray,
        id: String = chatId(),
        status: String = "sent",
        origin: String = "",
    ): String {
        exec(
            "INSERT INTO messages(id,room,author,parts,status,error,stamp,origin) VALUES(?,?,?,?,?,'',?,?)",
            id,
            room,
            author,
            parts.toString(),
            status,
            System.currentTimeMillis(),
            origin,
        )
        return id
    }

    fun name(id: String) =
        if (id == "user") "你"
        else
            rows("SELECT name FROM roles WHERE id=?", id)
                .firstOrNull()
                ?.optString("name")
                .orEmpty()
                .ifBlank { "已移除成员" }

    fun summary(parts: JSONArray) =
        parts.completionObjects().joinToString(" ") { p ->
            when (p.optString("type")) {
                "text" -> p.optString("text")
                "at" -> "@" + if (p.getString("id") == "all") "全体成员" else name(p.getString("id"))
                "poke" -> "戳一戳 " + name(p.getString("id"))
                "audio" -> "[语音]"
                "video" -> "[视频]"
                "image" -> "[图片]"
                "sticker" -> "[表情包]"
                "forward" -> "[聊天记录]"
                "reply" -> "[引用]"
                else -> "[文件] " + p.optString("name")
            }
        }

    fun state(): JSONObject {
        val rooms =
            rows(
                "SELECT r.*, (SELECT count(*) FROM messages WHERE room=r.id AND seq>r.seen AND author!='user') unread FROM rooms r",
            )
        rooms.forEach { r ->
            val room = r.getString("id")
            if (r.has("peer"))
                role(r.getString("peer")).let {
                    r.put("name", it.getString("name")).put("avatar", it.optString("avatar"))
                }
            r.put("members", JSONArray(members(room)))
                .put("time", r.optLong("created"))
                .put("summary", "")
            rows("SELECT * FROM messages WHERE room=? ORDER BY seq DESC LIMIT 1", room)
                .firstOrNull()
                ?.let { m ->
                    val prefix =
                        if (r.optString("kind") == "group") name(m.getString("author")) + "："
                        else ""
                    val snippet =
                        summary(JSONArray(m.getString("parts"))).trim().ifEmpty {
                            when (m.optString("status")) {
                                "streaming",
                                "queued" -> "正在回复…"
                                "failed" -> "回复失败"
                                "cancelled" -> "已停止回复"
                                "send_failed" -> "发送失败"
                                else -> ""
                            }
                        }
                    r.put("summary", if (snippet.isEmpty()) "" else prefix + snippet.take(120))
                        .put("time", m.getLong("stamp"))
                        .put("last_seq", m.getLong("seq"))
                        .put("last_author", m.getString("author"))
                        .put("last_status", m.getString("status"))
                }
        }
        val roles =
            rows(
                "SELECT roles.id,template,version,roles.name,bio,roles.avatar,external,snapshot,ref AS model_override,rooms.created,(SELECT sum(tokens) FROM chat_usage WHERE role=roles.id) AS tokens FROM roles JOIN rooms ON peer=roles.id LEFT JOIN role_models ON role_models.role=roles.id",
            )
        return chatJson(
            "service" to id,
            "revision" to get("SELECT v FROM meta WHERE k='revision'").getLong("v"),
            "roles" to
                JSONArray(
                    roles.onEach { role ->
                        role.put(
                            "template_model",
                            JSONObject(role.remove("snapshot") as String).optString("model"),
                        )
                    },
                ),
            "rooms" to
                JSONArray(
                    rooms.sortedWith(
                        compareByDescending<JSONObject> { it.optInt("pinned") }
                            .thenByDescending { it.optLong("time") },
                    ),
                ),
            "templates" to
                JSONArray(
                    rows("SELECT * FROM templates ORDER BY rowid").map {
                        JSONObject(it.getString("data"))
                            .put("id", it.getString("id"))
                            .put("version", it.getInt("version"))
                    },
                ),
        )
    }

    fun edit(path: String, d: JSONObject): JSONObject {
        val id = d.optString("id").ifBlank { chatId() }
        val room = d.optString("room").ifBlank { chatId() }
        fun label() = d.getString("name").trim().also { require(it.length in 1..120) }
        when (path) {
            "template" -> {
                label()
                d.items("images").forEach { file(it.getString("id")) }
                if (d.has("id")) {
                    require(
                        get("SELECT version FROM templates WHERE id=?", id).getInt("version") ==
                            d.getInt("version"),
                    ) {
                        "人格版本已改变"
                    }
                    exec(
                        "UPDATE templates SET version=version+1,data=? WHERE id=?",
                        d.toString(),
                        id,
                    )
                } else exec("INSERT INTO templates VALUES(?,1,?)", id, d.toString())
            }
            "role" -> {
                val templateId = d.optString("template")
                val t =
                    if (templateId.isBlank()) null
                    else get("SELECT * FROM templates WHERE id=?", templateId)
                val snap = t?.let { JSONObject(it.getString("data")) } ?: JSONObject()
                exec(
                    "INSERT INTO roles VALUES(?,?,?,?,?,?,?,?)",
                    id,
                    templateId,
                    t?.getInt("version") ?: 0,
                    snap.toString(),
                    label(),
                    d.optString("bio"),
                    d.optString("avatar"),
                    if (d.optBoolean("external")) 1 else 0,
                )
                exec(
                    "INSERT INTO rooms(id,kind,created,peer) VALUES(?,'dm',?,?)",
                    room,
                    System.currentTimeMillis(),
                    id,
                )
                exec("INSERT INTO members VALUES(?,?)", room, id)
                snap
                    .optString("opening")
                    .takeIf { it.isNotBlank() }
                    ?.let { append(room, id, JSONArray().put(textPart(it))) }
            }
            "profile" -> {
                if (d.optBoolean("apply")) {
                    val t =
                        get("SELECT * FROM templates WHERE id=?", role(id).getString("template"))
                    exec(
                        "UPDATE roles SET snapshot=?, version=? WHERE id=?",
                        t.getString("data"),
                        t.getInt("version"),
                        id,
                    )
                } else
                    exec(
                        "UPDATE roles SET name=?,bio=?,avatar=? WHERE id=?",
                        label(),
                        d.optString("bio"),
                        d.optString("avatar"),
                        id,
                    )
                return get("SELECT id AS room FROM rooms WHERE peer=?", id)
            }
            "group" -> {
                val members = d.ids("members").distinct()
                require(members.size >= 2)
                members.forEach(::role)
                if (!d.has("room"))
                    exec(
                        "INSERT INTO rooms(id,kind,created) VALUES(?,'group',?)",
                        room,
                        System.currentTimeMillis(),
                    )
                require(room(room).getString("kind") == "group")
                exec(
                    "UPDATE rooms SET name=?,avatar=?,strategy=? WHERE id=?",
                    label(),
                    d.optString("avatar"),
                    d.optString("strategy", "auto"),
                    room,
                )
                exec("DELETE FROM members WHERE room=?", room)
                members.forEach { exec("INSERT INTO members VALUES(?,?)", room, it) }
            }
            "settings" ->
                for (key in listOf("seen", "pinned", "muted")) if (d.has(key)) {
                    val value = d.getLong(key)
                    if (key == "seen")
                        exec("UPDATE rooms SET seen=max(seen,?) WHERE id=?", value, room)
                    else exec("UPDATE rooms SET $key=? WHERE id=?", value, room)
                }
            "remember" -> {
                val m = message(id)
                val role = d.getString("role")
                require(m.getString("room") == room && role in members(room))
                exec(
                    "INSERT OR IGNORE INTO memory VALUES(?,?,?,?,?)",
                    chatId(),
                    room,
                    role,
                    summary(m.getJSONArray("parts")),
                    id,
                )
            }
            "share" -> {
                val mem =
                    get(
                        "SELECT memory.* FROM memory JOIN rooms ON rooms.id=memory.room WHERE memory.id=? AND rooms.kind='dm'",
                        id,
                    )
                require(room(room).getString("kind") == "group")
                append(room, "user", JSONArray().put(textPart(mem.getString("body"))))
                members(room).forEach {
                    exec(
                        "INSERT OR IGNORE INTO memory VALUES(?,?,?,?,?)",
                        chatId(),
                        room,
                        it,
                        mem.getString("body"),
                        id,
                    )
                }
            }
            else -> error("未知操作 $path")
        }
        return chatJson("id" to id, "room" to room)
    }

    fun dissolveGroup(room: String) {
        require(room(room).getString("kind") == "group") { "只能解散群聊" }
        val ids = rows("SELECT id FROM messages WHERE room=?", room).map { it.getString("id") }
        for (id in ids) {
            exec("DELETE FROM chat_usage WHERE message=?", id)
            exec("DELETE FROM bot_queue WHERE event=?", id)
            exec("DELETE FROM turns WHERE event=? OR reply=?", id, id)
            exec("DELETE FROM meta WHERE k IN (?,?)", "batch:$id", "prepared:$id")
            exec("DELETE FROM numbers WHERE key=?", id)
        }
        exec("DELETE FROM reception WHERE room=?", room)
        exec("DELETE FROM memory WHERE room=?", room)
        exec("DELETE FROM chat_forwards WHERE room=?", room)
        exec("DELETE FROM members WHERE room=?", room)
        exec("DELETE FROM messages WHERE room=?", room)
        exec("DELETE FROM numbers WHERE key=?", room)
        exec("DELETE FROM rooms WHERE id=?", room)
    }

    companion object {
        private const val SCHEMA =
            """
            CREATE TABLE IF NOT EXISTS meta(k TEXT PRIMARY KEY, v TEXT NOT NULL);
            CREATE TABLE IF NOT EXISTS templates(id TEXT PRIMARY KEY, version INTEGER, data TEXT);
            CREATE TABLE IF NOT EXISTS roles(id TEXT PRIMARY KEY, template TEXT, version INTEGER,
                snapshot TEXT, name TEXT, bio TEXT, avatar TEXT, external INTEGER);
            CREATE TABLE IF NOT EXISTS rooms(id TEXT PRIMARY KEY, kind TEXT, name TEXT, avatar TEXT,
                strategy TEXT DEFAULT 'auto', pinned INTEGER DEFAULT 0, muted INTEGER DEFAULT 0,
                seen INTEGER DEFAULT 0, created INTEGER, peer TEXT UNIQUE REFERENCES roles(id));
            CREATE TABLE IF NOT EXISTS members(room TEXT REFERENCES rooms(id), role TEXT REFERENCES roles(id),
                PRIMARY KEY(room,role));
            CREATE TABLE IF NOT EXISTS files(id TEXT PRIMARY KEY,name TEXT,mime TEXT,size INTEGER,hash TEXT);
            CREATE TABLE IF NOT EXISTS messages(seq INTEGER PRIMARY KEY AUTOINCREMENT,
                id TEXT NOT NULL UNIQUE,room TEXT REFERENCES rooms(id),author TEXT,
                parts TEXT,status TEXT,error TEXT,stamp INTEGER,origin TEXT);
            CREATE INDEX IF NOT EXISTS timeline ON messages(room,seq);
            CREATE TABLE IF NOT EXISTS memory(id TEXT PRIMARY KEY,room TEXT,role TEXT,
                body TEXT,source TEXT,UNIQUE(room,role,source));
            CREATE TABLE IF NOT EXISTS turns(pos INTEGER PRIMARY KEY AUTOINCREMENT,
                event TEXT,role TEXT,reply TEXT UNIQUE,status TEXT,UNIQUE(event,role));
            CREATE TABLE IF NOT EXISTS bots(role TEXT PRIMARY KEY,endpoint TEXT,secret TEXT);
            CREATE TABLE IF NOT EXISTS bot_queue(event TEXT,role TEXT,state TEXT,PRIMARY KEY(event,role));
            CREATE TABLE IF NOT EXISTS numbers(num INTEGER PRIMARY KEY AUTOINCREMENT,key TEXT UNIQUE);

            CREATE TABLE IF NOT EXISTS chat_forwards(id TEXT PRIMARY KEY,room TEXT,nodes TEXT);
            CREATE TABLE IF NOT EXISTS role_models(role TEXT PRIMARY KEY REFERENCES roles(id), ref TEXT NOT NULL);
            CREATE TABLE IF NOT EXISTS chat_usage(message TEXT,role TEXT,tokens INTEGER,model TEXT);
            CREATE TABLE IF NOT EXISTS reception(event TEXT PRIMARY KEY,room TEXT,due INTEGER,prepared TEXT);
            CREATE TABLE IF NOT EXISTS stickers(file TEXT PRIMARY KEY REFERENCES files(id), hash TEXT UNIQUE, name TEXT, description TEXT, collection TEXT, tags TEXT);
            CREATE TABLE IF NOT EXISTS role_stickers(role TEXT REFERENCES roles(id), file TEXT REFERENCES stickers(file) ON DELETE CASCADE, PRIMARY KEY(role,file));
            CREATE TABLE IF NOT EXISTS chat_vectors(model TEXT,text TEXT,vector TEXT,PRIMARY KEY(model,text));
            """
    }
}
