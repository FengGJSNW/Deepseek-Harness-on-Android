package dev.deepseek.mobile

import android.app.Application
import android.content.Context
import androidx.compose.ui.geometry.Offset
import androidx.test.core.app.ApplicationProvider
import java.io.File
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ChatFeedbackTest {
    @Test
    fun releaseEditsAndBuildMetadataDoNotCountAsNewVersions() {
        val same =
            """[{"tag_name":"v0.9.0","updated_at":"2099-01-01","assets":[{"updated_at":"2099-02-01"}]},{"tag_name":"v0.9.0+55"}]"""
        assertNull(newerRelease(same, "0.9.0"))
        val newer =
            """[{"tag_name":"v0.10.0"},{"tag_name":"v0.9.1"},{"tag_name":"v2.0.0","draft":true},{"tag_name":"v3.0.0-beta","prerelease":true}]"""
        assertTrue(newerRelease(newer, "0.9.0")!!.endsWith("/v0.10.0"))
        assertNull(newerRelease("""[{"tag_name":"v0.8.6.1"}]""", "0.9.0"))
        assertEquals(
            0,
            ReleaseVersion.parse("v0.9.0.0")!!.compareTo(ReleaseVersion.parse("0.9.0")!!),
        )
        assertTrue(ReleaseVersion.parse("0.9.0-beta.10")!! > ReleaseVersion.parse("0.9.0-beta.2")!!)
    }

    @Test
    fun cropKeepsTheSquareInsideTallAndWideSourcesEvenAtDragLimits() {
        assertEquals(AvatarCropRect(100, 0, 200), avatarCropRect(400, 200, 200f, 1f, Offset.Zero))
        assertEquals(AvatarCropRect(50, 150, 100), avatarCropRect(200, 400, 200f, 2f, Offset.Zero))
        for ((w, h) in listOf(400 to 200, 200 to 400)) for (zoom in listOf(1f, 2f, 4f)) {
            for (pan in listOf(Offset(-10000f, 10000f), Offset(10000f, -10000f))) {
                val r = avatarCropRect(w, h, 360f, zoom, pan)
                assertTrue(r.left >= 0 && r.top >= 0 && r.left + r.side <= w && r.top + r.side <= h)
            }
        }
    }

    @Test
    fun pokeRespectsProbabilityCooldownTargetAndMixedMessageChains() {
        val policy = ChatPokePolicy()
        val poke = listOf(chatJson("type" to "poke", "id" to "bot"))
        fun hit(
            now: Long,
            rate: Int = 100,
            enabled: Boolean = true,
            parts: List<org.json.JSONObject> = poke,
        ) = policy.respond("room", "bot", parts, enabled, rate, 10, now, 20)
        assertFalse(hit(0, enabled = false))
        assertFalse(hit(0, rate = 20))
        assertFalse(hit(0, parts = poke + textPart("消息不能被反戳吞掉")))
        assertFalse(hit(0, parts = listOf(chatJson("type" to "poke", "id" to "another"))))
        assertTrue(hit(0))
        assertFalse(hit(9999))
        assertTrue(hit(10000))
    }

    @Test
    fun dissolvingAGroupKeepsMembersAndTheirPrivateConversations() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = ChatDatabase(File(context.cacheDir, "group-feedback"))
        val a = db.tx { db.edit("role", chatJson("name" to "一")) }
        val b = db.tx { db.edit("role", chatJson("name" to "二")) }
        val group =
            db.tx {
                    db.edit(
                        "group",
                        chatJson(
                            "name" to "我的群",
                            "members" to JSONArray(listOf(a.getString("id"), b.getString("id"))),
                        ),
                    )
                }
                .getString("room")
        assertEquals("我的群", db.room(group).getString("name"))
        db.tx {
            db.edit(
                "group",
                chatJson(
                    "room" to group,
                    "name" to "新群名",
                    "members" to JSONArray(db.members(group)),
                ),
            )
        }
        assertEquals("新群名", db.room(group).getString("name"))
        val msg = db.tx { db.append(group, "user", JSONArray().put(textPart("群消息"))) }
        db.tx {
            db.exec("INSERT INTO reception VALUES(?,?,?,?)", msg, group, 100L, "")
            db.dissolveGroup(group)
        }
        assertTrue(db.rows("SELECT * FROM rooms WHERE id=?", group).isEmpty())
        assertTrue(db.rows("SELECT * FROM messages WHERE room=?", group).isEmpty())
        assertTrue(db.rows("SELECT * FROM reception WHERE room=?", group).isEmpty())
        assertEquals("一", db.role(a.getString("id")).getString("name"))
        assertEquals("dm", db.room(a.getString("room")).getString("kind"))
        assertThrows(IllegalArgumentException::class.java) {
            db.tx { db.dissolveGroup(a.getString("room")) }
        }
    }

    @Test
    fun quoteSummaryNeverEmbedsAnotherQuoteOrDuplicatesTheReply() {
        val message =
            chatJson(
                "parts" to
                    JSONArray()
                        .put(chatJson("type" to "reply", "id" to "old"))
                        .put(textPart("hello\nworld")),
            )
        assertEquals("hello world", quoteSummary(message))
        message.put("status", "withdrawn")
        assertEquals("原消息已撤回", quoteSummary(message))
    }

    @Test
    fun voiceReleaseZonesSeparateSendCancelAndTranscription() {
        assertEquals(VoiceRelease.Send, voiceReleaseTarget(10f, 0f, 240f, 64f))
        assertEquals(VoiceRelease.Cancel, voiceReleaseTarget(10f, -100f, 240f, 64f))
        assertEquals(VoiceRelease.Transcribe, voiceReleaseTarget(230f, -100f, 240f, 64f))
    }
}
