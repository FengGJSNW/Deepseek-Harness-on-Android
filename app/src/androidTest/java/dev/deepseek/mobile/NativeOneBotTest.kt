package dev.deepseek.mobile

import android.database.sqlite.SQLiteDatabase
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class NativeOneBotTest {
    @Test
    fun oldHistoryAndOneBotActions() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = File(ctx.cacheDir, "chat-migration-" + chatId()).apply { mkdirs() }
        val legacy = SQLiteDatabase.openOrCreateDatabase(File(dir, "chat.sqlite3"), null)
        legacy.execSQL("CREATE TABLE meta(k TEXT PRIMARY KEY,v TEXT NOT NULL)")
        val uuid = java.util.UUID.randomUUID().toString()
        legacy.execSQL("INSERT INTO meta VALUES('id',?)", arrayOf(uuid))
        legacy.execSQL(
            "CREATE TABLE files(id TEXT PRIMARY KEY,name TEXT,mime TEXT,size INTEGER,hash TEXT)",
        )
        val source = byteArrayOf(1, 2, 3)
        val hash = digest(source)
        File(dir, "attachments").mkdirs()
        File(dir, "attachments/" + hash).writeBytes(source)
        legacy.execSQL(
            "INSERT INTO files VALUES(?,'old.txt','text/plain',3,?)",
            arrayOf(hash, hash),
        )
        legacy.execSQL(
            "CREATE TABLE messages(seq INTEGER PRIMARY KEY AUTOINCREMENT,id TEXT NOT NULL UNIQUE,room TEXT,author TEXT,parts TEXT,status TEXT,error TEXT,stamp INTEGER,origin TEXT)",
        )
        legacy.execSQL(
            "INSERT INTO messages VALUES(1,'old-message','old-room','user',?,'sent','',1,'')",
            arrayOf(JSONArray().put(chatJson("type" to "file", "id" to hash)).toString()),
        )
        legacy.close()
        val s = ChatDatabase(dir)
        try {
            assertEquals(uuid, s.id)
            assertArrayEquals(
                source,
                s.blob(s.message("old-message").items("parts").single().getString("id"))
                    .readBytes(),
            )
            val template = s.tx { s.edit("template", chatJson("name" to "会话模板")) }.getString("id")
            fun role(name: String) = s.tx {
                s.edit("role", chatJson("name" to name, "template" to template, "external" to true))
            }
            val bot = role("同名")
            val peer = role("同名")
            val rid = bot.getString("id")
            val room =
                s.tx {
                        s.edit(
                            "group",
                            chatJson(
                                "name" to "测试群",
                                "members" to JSONArray(listOf(rid, peer.getString("id"))),
                            ),
                        )
                    }
                    .getString("room")
            val protocol = ChatOneBot(s, ctx) { _, _, _ -> }
            val first = s.tx { s.append(room, "user", JSONArray().put(textPart("原文"))) }
            val group = protocol.number(room)
            val user = protocol.number("user")
            val raw = "base64://AQID"
            val chain =
                JSONArray()
                    .put(protocol.segment("text", chatJson("text" to "到站")))
                    .put(protocol.segment("record", chatJson("file" to raw, "mime" to "audio/wav")))
                    .put(
                        protocol.segment(
                            "file",
                            chatJson("file" to raw, "mime" to "text/plain", "name" to "票据.txt"),
                        ),
                    )
                    .put(protocol.segment("at", chatJson("qq" to user)))
                    .put(protocol.segment("reply", chatJson("id" to protocol.number(first))))
                    .put(
                        protocol.segment(
                            "image",
                            chatJson(
                                "file" to
                                    "base64://R0lGODlhAQABAIAAAAAAAP///ywAAAAAAQABAAACAUwAOw==",
                                "mime" to "image/gif",
                                "subType" to 1,
                            ),
                        ),
                    )
            val res =
                protocol.action(
                    rid,
                    "send_group_msg",
                    chatJson("group_id" to group, "message" to chain),
                ) as org.json.JSONObject
            val m = s.message(protocol.key(res.getString("message_id")))
            assertEquals(rid, m.getString("author"))
            assertEquals(room, m.getString("room"))
            assertEquals(
                listOf("text", "audio", "file", "at", "reply", "sticker"),
                m.items("parts").map { it.getString("type") },
            )
            val forwarded =
                protocol.action(
                    rid,
                    "send_group_forward_msg",
                    chatJson(
                        "group_id" to group,
                        "messages" to
                            JSONArray()
                                .put(
                                    protocol.segment(
                                        "node",
                                        chatJson("id" to protocol.number(first)),
                                    ),
                                )
                                .put(
                                    protocol.segment(
                                        "node",
                                        chatJson("id" to res.getLong("message_id")),
                                    ),
                                ),
                    ),
                ) as org.json.JSONObject
            val card =
                s.message(protocol.key(forwarded.getString("message_id"))).items("parts").single()
            val nodes =
                (protocol.action(rid, "get_forward_msg", chatJson("id" to card.getString("id")))
                        as org.json.JSONObject)
                    .items("messages")
            assertEquals(2, nodes.size)
            assertEquals("record", nodes.last().items("content")[1].getString("type"))
            val poke =
                protocol.action(rid, "group_poke", chatJson("group_id" to group, "user_id" to user))
                    as org.json.JSONObject
            assertEquals(
                user,
                protocol
                    .event(rid, s.message(protocol.key(poke.getString("message_id"))))
                    .getLong("target_id"),
            )
            assertThrows(IllegalArgumentException::class.java) {
                protocol.action(
                    rid,
                    "send_private_msg",
                    chatJson(
                        "user_id" to user,
                        "message" to
                            JSONArray()
                                .put(
                                    protocol.segment(
                                        "reply",
                                        chatJson("id" to protocol.number(first)),
                                    ),
                                ),
                    ),
                )
            }
        } finally {
            s.db.close()
            dir.deleteRecursively()
        }
    }
}
