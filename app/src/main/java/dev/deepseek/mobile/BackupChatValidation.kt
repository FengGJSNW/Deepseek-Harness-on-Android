package dev.deepseek.mobile

import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import java.io.File
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

/**
 * Opens only the private offline copy. Never constructs ChatDatabase or starts its queue workers.
 */
internal object BackupChatValidation {
    private val hashPattern = Regex("[a-f0-9]{64}")
    private val columns =
        linkedMapOf(
                "meta" to "k v",
                "templates" to "id version data",
                "roles" to "id template version snapshot name bio avatar external",
                "rooms" to "id kind name avatar strategy pinned muted seen created peer",
                "members" to "room role",
                "files" to "id name mime size hash",
                "messages" to "seq id room author parts status error stamp origin",
                "memory" to "id room role body source",
                "turns" to "pos event role reply status",
                "bots" to "role endpoint secret",
                "bot_queue" to "event role state",
                "numbers" to "num key",
                "chat_forwards" to "id room nodes",
                "role_models" to "role ref",
                "chat_usage" to "message role tokens model",
                "chat_usage_models" to "message model",
                "reception" to "event room due prepared",
                "stickers" to "file hash name description collection tags",
                "role_stickers" to "role file",
                "chat_vectors" to "model text vector",
                "sqlite_sequence" to "name seq",
                "android_metadata" to "locale",
            )
            .mapValues { it.value.split(' ').toSet() }
    private val integerColumns =
        mapOf(
            "templates" to setOf("version"),
            "roles" to setOf("version", "external"),
            "rooms" to setOf("pinned", "muted", "seen", "created"),
            "files" to setOf("size"),
            "messages" to setOf("seq", "stamp"),
            "turns" to setOf("pos"),
            "numbers" to setOf("num"),
            "chat_usage" to setOf("tokens"),
            "reception" to setOf("due"),
        )
    private val primaryKeys =
        mapOf(
            "meta" to listOf("k"),
            "templates" to listOf("id"),
            "roles" to listOf("id"),
            "rooms" to listOf("id"),
            "members" to listOf("room", "role"),
            "files" to listOf("id"),
            "messages" to listOf("seq"),
            "memory" to listOf("id"),
            "turns" to listOf("pos"),
            "bots" to listOf("role"),
            "bot_queue" to listOf("event", "role"),
            "numbers" to listOf("num"),
            "chat_forwards" to listOf("id"),
            "role_models" to listOf("role"),
            "chat_usage_models" to listOf("message"),
            "reception" to listOf("event"),
            "stickers" to listOf("file"),
            "role_stickers" to listOf("role", "file"),
            "chat_vectors" to listOf("model", "text"),
        )
    private val required =
        setOf(
            "meta",
            "templates",
            "roles",
            "rooms",
            "members",
            "files",
            "messages",
            "memory",
            "turns",
            "bots",
            "bot_queue",
            "numbers",
        )

    fun validateAndSanitize(directory: File, checkCancelled: () -> Unit = {}) {
        require(
            directory.name == "role-chat" &&
                directory.isDirectory &&
                directory.canonicalFile == directory.absoluteFile &&
                generateSequence(directory.parentFile) { it.parentFile }
                    .any {
                        it.name in setOf("backup-staging", "backup-restore-transaction")
                    },
        ) {
            "只允许验证私有备份暂存区中的 Chat 副本"
        }
        val file = File(directory, "chat.sqlite3")
        require(file.isFile && file.canonicalFile == file.absoluteFile) { "Chat 数据库不存在" }
        for (child in directory.listFiles() ?: error("无法读取 Chat 暂存目录")) {
            require(child.name in setOf("chat.sqlite3", "attachments")) { "Chat 备份包含事务侧文件或未知文件" }
            require(child.canonicalFile == child.absoluteFile) { "Chat 备份不可包含链接" }
        }
        file.inputStream().use { input ->
            val header = ByteArray(16)
            require(
                input.read(header) == 16 &&
                    header.contentEquals("SQLite format 3\u0000".toByteArray()),
            ) {
                "不是有效的本机 Chat SQLite 数据库"
            }
        }
        checkCancelled()
        val db =
            SQLiteDatabase.openDatabase(
                file.path,
                null,
                SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
            )
        try {
            db.execSQL("PRAGMA trusted_schema=OFF")
            val tables = schema(db, checkCancelled)
            integrity(db)
            db.setForeignKeyConstraintsEnabled(true)
            val files = media(db, File(directory, "attachments"), checkCancelled)
            validateRecords(db, tables, files, checkCancelled)
            checkCancelled()
            db.beginTransaction()
            try {
                for ((table, column) in listOf("roles" to "snapshot", "templates" to "data")) {
                    scan(db, "SELECT id,$column FROM $table", checkCancelled) { row ->
                        val value = jsonObject(row.text(1))
                        for (key in
                            listOf(
                                "model",
                                "model_override",
                                "modelConnection",
                                "connection",
                                "models",
                            )) value.remove(key)
                        db.execSQL(
                            "UPDATE $table SET $column=? WHERE id=?",
                            arrayOf(value.toString(), row.text(0)),
                        )
                    }
                }
                if ("role_models" in tables) db.execSQL("DELETE FROM role_models")
                if ("reception" in tables) db.execSQL("DELETE FROM reception")
                db.execSQL("DELETE FROM meta WHERE k LIKE 'batch:%' OR k LIKE 'prepared:%'")
                db.execSQL("UPDATE bots SET endpoint='',secret=''")
                db.execSQL(
                    "UPDATE bot_queue SET state='skipped' WHERE state IN ('queued','dispatched','running','pending')",
                )
                db.execSQL(
                    "UPDATE turns SET status='cancelled' WHERE status IN ('queued','running','waiting','pending')",
                )
                db.execSQL(
                    "UPDATE messages SET status='cancelled',error='从备份恢复，未自动续发，请确认后重试' WHERE status IN ('queued','streaming','running','sending','pending')",
                )
                db.execSQL("UPDATE meta SET v=CAST(v AS INTEGER)+1 WHERE k='revision'")
                checkCancelled()
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
            db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { cursor ->
                check(cursor.moveToFirst() && cursor.getInt(0) == 0) { "Chat 副本 checkpoint 失败" }
            }
            db.rawQuery("PRAGMA journal_mode=DELETE", null).use { cursor ->
                check(cursor.moveToFirst() && cursor.getString(0).equals("delete", true)) {
                    "Chat 副本无法转为独立数据库"
                }
            }
            integrity(db)
        } finally {
            db.close()
        }
        // A successful closed DELETE-mode connection cannot require recovery side files.
        for (suffix in listOf("-wal", "-shm", "-journal")) {
            val sidecar = File(directory, "chat.sqlite3$suffix")
            if (sidecar.exists()) {
                require(
                    sidecar.isFile &&
                        sidecar.canonicalFile == sidecar.absoluteFile &&
                        sidecar.length() == 0L,
                ) {
                    "Chat 副本仍有未提交事务，拒绝恢复"
                }
                check(sidecar.delete()) { "无法清理 Chat 副本侧文件" }
            }
        }
        checkCancelled()
        SQLiteDatabase.openDatabase(
                file.path,
                null,
                SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
            )
            .use { integrity(it) }
    }

    private fun schema(db: SQLiteDatabase, checkCancelled: () -> Unit): Set<String> {
        val tables = HashSet<String>()
        scan(db, "SELECT type,name,tbl_name,sql FROM sqlite_master", checkCancelled) { row ->
            val type = row.text(0)
            val name = row.text(1)
            val owner = row.text(2)
            when (type) {
                "table" -> {
                    require(name in columns && tables.add(name)) { "不是支持的本机 Chat 数据库：$name" }
                    val sql = row.text(3)
                    require(!Regex("(?i)\\b(VIRTUAL|GENERATED|ATTACH)\\b").containsMatchIn(sql)) {
                        "Chat 备份含不支持的表结构"
                    }
                }
                "index" -> {
                    require(
                        owner in columns &&
                            (name.startsWith("sqlite_autoindex_") && row.isNull(3) ||
                                name == "timeline"),
                    ) {
                        "Chat 备份含未知索引"
                    }
                    if (name == "timeline") {
                        require(owner == "messages") { "Chat 消息索引归属无效" }
                        val fields = mutableListOf<String>()
                        db.rawQuery("PRAGMA index_info(timeline)", null).use { c ->
                            while (c.moveToNext()) fields.add(c.getString(2).orEmpty())
                        }
                        require(fields == listOf("room", "seq")) { "Chat 消息索引格式无效" }
                    }
                }
                else -> error("Chat 备份不允许触发器、视图或其他数据库对象")
            }
        }
        require(tables.containsAll(required)) { "Chat 数据库缺少必要表" }
        for (table in tables) {
            val found = HashSet<String>()
            db.rawQuery("PRAGMA table_info($table)", null).use { c ->
                while (c.moveToNext()) {
                    val name = c.getString(1)
                    require(found.add(name)) { "Chat 数据库列重复" }
                    val type =
                        if (table == "sqlite_sequence") ""
                        else if (name in integerColumns[table].orEmpty()) "INTEGER" else "TEXT"
                    require(c.getString(2).uppercase() == type) { "Chat 数据库列类型无效" }
                    val expectedKey = primaryKeys[table].orEmpty().indexOf(name) + 1
                    require(c.getInt(5) == expectedKey) { "Chat 数据库主键结构无效" }
                }
            }
            val expected = columns.getValue(table)
            require(found == expected || table == "chat_usage" && found == expected - "model") {
                "Chat 数据库表字段不兼容：$table"
            }
        }
        var id = ""
        var revision = ""
        scan(db, "SELECT k,v FROM meta WHERE k IN ('id','revision')", checkCancelled) {
            if (it.text(0) == "id") id = it.text(1) else revision = it.text(1)
        }
        require(
            id.matches(Regex("[A-Za-z0-9_-]{1,128}")) &&
                revision.toLongOrNull()?.let { it >= 0 } == true,
        ) {
            "Chat 数据库标识或版本无效"
        }
        return tables
    }

    private fun integrity(db: SQLiteDatabase) {
        db.rawQuery("PRAGMA integrity_check(1)", null).use {
            check(it.moveToFirst() && it.getString(0) == "ok" && !it.moveToNext()) {
                "Chat 数据库完整性校验失败"
            }
        }
        db.rawQuery("PRAGMA foreign_key_check", null).use {
            check(!it.moveToFirst()) { "Chat 数据库存在无效关联" }
        }
    }

    private fun media(
        db: SQLiteDatabase,
        directory: File,
        checkCancelled: () -> Unit,
    ): Set<String> {
        val ids = HashSet<String>()
        val hashes = HashMap<String, Long>()
        scan(db, "SELECT id,name,mime,size,hash FROM files", checkCancelled) { row ->
            val id = row.text(0)
            val size = row.integer(3)
            val hash = row.text(4)
            require(
                id.isNotBlank() &&
                    id.length <= 256 &&
                    ids.add(id) &&
                    hashPattern.matches(hash) &&
                    size in 0..32L * 1024 * 1024,
            ) {
                "Chat 附件记录无效"
            }
            require(row.text(1).length <= 1024 && row.text(2).length <= 256) { "Chat 附件描述无效" }
            require(hashes.put(hash, size)?.let { it == size } != false) { "Chat 附件大小冲突" }
        }
        val found = HashSet<String>()
        if (directory.exists()) {
            require(directory.isDirectory && directory.canonicalFile == directory.absoluteFile) {
                "Chat 附件目录无效"
            }
            for (file in directory.listFiles() ?: error("无法读取 Chat 附件")) {
                checkCancelled()
                require(
                    file.isFile &&
                        file.canonicalFile == file.absoluteFile &&
                        file.name in hashes &&
                        file.length() == hashes.getValue(file.name),
                ) {
                    "Chat 附件缺失归属或大小不一致"
                }
                val digest = MessageDigest.getInstance("SHA-256")
                file.inputStream().use { input ->
                    val bytes = ByteArray(16384)
                    while (true) {
                        checkCancelled()
                        val count = input.read(bytes)
                        if (count < 0) break
                        digest.update(bytes, 0, count)
                    }
                }
                require(digest.digest().joinToString("") { "%02x".format(it) } == file.name) {
                    "Chat 附件摘要不匹配"
                }
                found.add(file.name)
            }
        }
        require(found == hashes.keys) { "Chat 备份缺少附件内容" }
        return ids
    }

    private fun validateRecords(
        db: SQLiteDatabase,
        tables: Set<String>,
        files: Set<String>,
        checkCancelled: () -> Unit,
    ) {
        fun optionalText(value: JSONObject, key: String) {
            require(!value.has(key) || value.get(key) is String) { "Chat 字段必须是文本：$key" }
        }
        fun template(raw: String) {
            val value = jsonObject(raw)
            for (key in listOf("name", "prompt", "opening", "model", "voice", "bio")) optionalText(
                value,
                key,
            )
            for (key in listOf("examples", "knowledge", "images")) {
                if (!value.has(key)) continue
                val rows = value.getJSONArray(key)
                require(rows.length() <= 10000) { "Chat 人格资料过大" }
                for (i in 0 until rows.length()) {
                    checkCancelled()
                    val row = rows.getJSONObject(i)
                    for (field in
                        if (key == "examples") listOf("user", "role")
                        else listOf("text", "source", "scene")) optionalText(row, field)
                    if (key == "images")
                        require(row.get("id") is String && row.getString("id") in files) {
                            "Chat 人格参考图不存在"
                        }
                }
            }
        }
        scan(db, "SELECT id,snapshot,name,bio,avatar FROM roles", checkCancelled) {
            require(it.text(0).isNotBlank()) { "Chat 角色标识为空" }
            template(it.text(1))
            it.text(2)
            it.text(3)
            it.text(4)
        }
        scan(db, "SELECT id,data FROM templates", checkCancelled) {
            it.text(0)
            template(it.text(1))
        }
        scan(db, "SELECT id,kind FROM rooms", checkCancelled) {
            require(it.text(0).isNotBlank() && it.text(1) in setOf("dm", "group")) { "Chat 会话类型无效" }
        }
        scan(db, "SELECT id,parts,status FROM messages", checkCancelled) {
            require(it.text(0).isNotBlank()) { "Chat 消息标识为空" }
            parts(jsonArray(it.text(1)), files, 0, checkCancelled)
            it.text(2)
        }
        if ("chat_forwards" in tables)
            scan(db, "SELECT nodes FROM chat_forwards", checkCancelled) {
                nodes(jsonArray(it.text(0)), files, 0, checkCancelled)
            }
        if ("stickers" in tables)
            scan(
                db,
                "SELECT s.file,s.hash,s.tags,f.hash FROM stickers s LEFT JOIN files f ON f.id=s.file",
                checkCancelled,
            ) {
                require(
                    it.text(0) in files &&
                        hashPattern.matches(it.text(1)) &&
                        it.text(1) == it.text(3),
                ) {
                    "Chat 表情包文件无效"
                }
                // Sticker tags are comma-separated text in the local database, not a JSON array.
                require(it.text(2).length <= 16384) { "Chat 表情包标签过长" }
            }
        if ("chat_vectors" in tables)
            scan(db, "SELECT vector FROM chat_vectors", checkCancelled) {
                val vector = jsonArray(it.text(0))
                require(vector.length() <= 65536) { "Chat 知识向量过大" }
                for (i in 0 until vector.length()) require(
                    vector.get(i) is Number && vector.getDouble(i).isFinite(),
                ) {
                    "Chat 知识向量无效"
                }
            }
    }

    private fun parts(
        values: JSONArray,
        files: Set<String>,
        depth: Int,
        checkCancelled: () -> Unit,
    ) {
        require(depth <= 8 && values.length() <= 4096) { "Chat 消息嵌套或段数过多" }
        for (i in 0 until values.length()) {
            checkCancelled()
            val part = values.getJSONObject(i)
            val type = part.get("type") as? String ?: error("Chat 消息类型无效")
            when (type) {
                "text" -> require(part.get("text") is String) { "Chat 文本段格式无效" }
                "image",
                "audio",
                "file",
                "sticker" -> {
                    val id = part.get("id") as? String ?: error("Chat 附件引用无效")
                    require(
                        id in files || type == "file" && id.matches(Regex("video-[a-f0-9]{32}")),
                    ) {
                        "Chat 消息附件不存在"
                    }
                }
                "video" ->
                    require(
                        (part.get("id") as? String)?.matches(Regex("video-[a-f0-9]{32}")) == true,
                    ) {
                        "Chat 视频引用无效"
                    }
                "at",
                "poke",
                "reply" -> require(part.get("id") is String) { "Chat 消息引用无效" }
                "forward" -> {
                    require(part.get("id") is String) { "Chat 转发标识无效" }
                    nodes(part.getJSONArray("nodes"), files, depth + 1, checkCancelled)
                }
                else -> error("不支持的本机 Chat 消息段：$type")
            }
        }
    }

    private fun nodes(
        values: JSONArray,
        files: Set<String>,
        depth: Int,
        checkCancelled: () -> Unit,
    ) {
        require(depth <= 8 && values.length() in 1..64) { "Chat 转发记录无效" }
        for (i in 0 until values.length()) {
            val node = values.getJSONObject(i)
            require(!node.has("name") || node.get("name") is String) { "Chat 转发来源无效" }
            parts(node.getJSONArray("parts"), files, depth + 1, checkCancelled)
        }
    }

    private fun parsed(raw: String): Any {
        require(raw.toByteArray(Charsets.UTF_8).size <= 8 * 1024 * 1024) { "Chat 结构化记录过大" }
        val parser = JSONTokener(raw)
        val value = parser.nextValue()
        require(parser.nextClean() == 0.toChar()) { "Chat 结构化记录有多余内容" }
        return value
    }

    private fun jsonObject(raw: String) = parsed(raw) as? JSONObject ?: error("Chat 对象记录无效")

    private fun jsonArray(raw: String) = parsed(raw) as? JSONArray ?: error("Chat 数组记录无效")

    private fun Cursor.text(index: Int): String {
        require(getType(index) == Cursor.FIELD_TYPE_STRING) { "Chat 数据库文本列无效" }
        return getString(index).also { require(it.length <= 8 * 1024 * 1024) { "Chat 数据库文本过大" } }
    }

    private fun Cursor.integer(index: Int): Long {
        require(getType(index) == Cursor.FIELD_TYPE_INTEGER) { "Chat 数据库整数列无效" }
        return getLong(index)
    }

    private fun scan(
        db: SQLiteDatabase,
        sql: String,
        checkCancelled: () -> Unit,
        action: (Cursor) -> Unit,
    ) {
        db.rawQuery(sql, null).use { cursor ->
            var count = 0
            while (cursor.moveToNext()) {
                checkCancelled()
                require(++count <= 2_000_000) { "Chat 备份记录过多" }
                action(cursor)
            }
        }
    }
}
