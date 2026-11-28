package dev.deepseek.mobile

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.test.core.app.ApplicationProvider
import java.util.UUID
import java.util.concurrent.CancellationException
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ChatKnowledgeBindingsTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val prefs = context.getSharedPreferences("knowledge-models", 0)
    private val bindings = ChatKnowledgeBindings(prefs)
    @get:Rule val directory = TemporaryFolder()

    @Before
    fun clearFixtures() {
        for (name in
            listOf(
                "knowledge-models",
                "service-connections",
                "credentials",
                "extension-secrets-v080",
            )) {
            context.getSharedPreferences(name, 0).edit().clear().commit()
        }
    }

    private fun bind(kind: String, id: String, model: String = "model-v1") {
        prefs.edit().putString("$kind.connection", id).putString("$kind.model", model).commit()
    }

    private fun row(id: String, kind: String = KNOWLEDGE_TAG) =
        chatJson(
            "id" to id,
            "kind" to kind,
            "address" to "https://example.com/v1",
            "name" to "fixture",
        )

    private fun rows(vararg rows: JSONObject) {
        context
            .getSharedPreferences("service-connections", 0)
            .edit()
            .putString("rows", JSONArray(rows.toList()).toString())
            .commit()
    }

    private fun withKnowledge(notices: MutableList<String>, block: (ChatKnowledge) -> Unit) {
        val database = ChatDatabase(directory.newFolder())
        try {
            block(ChatKnowledge(context, database) { notices.add(it) })
        } finally {
            database.db.close()
        }
    }

    @Test
    fun deletingKnowledgeConnectionClearsOnlyItsOwnBindingAndPreservesOtherRows() {
        val removed = UUID.randomUUID().toString()
        val retained = UUID.randomUUID().toString()
        val search = UUID.randomUUID().toString()
        rows(row(removed), row(retained), row(search, SEARCH_TAG))
        bind("embedding", removed)
        bind("rerank", retained, "keep-rerank")
        prefs.edit().putString("future.connection", removed).putString("unrelated", "keep").commit()
        val notices = mutableListOf<String>()
        val store = ServiceConnections(context) { notices.add(it) }
        store.delete(removed)
        assertNull(bindings.reference("embedding"))
        assertFalse(prefs.contains("embedding.connection"))
        assertEquals(ChatKnowledgeModelRef(retained, "keep-rerank"), bindings.reference("rerank"))
        assertEquals(removed, prefs.getString("future.connection", null))
        assertEquals("keep", prefs.getString("unrelated", null))
        assertEquals(setOf(retained, search), store.all().map { it.getString("id") }.toSet())
        assertEquals(listOf(ChatKnowledgeBindings.DELETED_NOTICE), notices)
    }

    @Test
    fun deletingBothOwnedRolesNotifiesOnceAndRepeatedDeleteIsHarmless() {
        val id = UUID.randomUUID().toString()
        rows(row(id))
        bind("embedding", id)
        bind("rerank", id)
        val notices = mutableListOf<String>()
        val store = ServiceConnections(context) { notices.add(it) }
        store.delete(id)
        store.delete(id)
        assertNull(bindings.reference("embedding"))
        assertNull(bindings.reference("rerank"))
        assertEquals(1, notices.size)
    }

    @Test
    fun deletingSearchUnknownOrUnboundConnectionDoesNotClearKnowledgeOrWarn() {
        val search = UUID.randomUUID().toString()
        val knowledge = UUID.randomUUID().toString()
        val legacy = UUID.randomUUID().toString()
        rows(row(search, SEARCH_TAG), row(knowledge))
        bind("embedding", search)
        bind("rerank", legacy)
        val before = prefs.all.toMap()
        val notices = mutableListOf<String>()
        val store = ServiceConnections(context) { notices.add(it) }
        store.delete(search)
        store.delete(knowledge)
        store.delete(legacy)
        assertEquals(before, prefs.all)
        assertTrue(notices.isEmpty())
    }

    @Test
    fun failedConnectionPersistenceLeavesBindingsAndSecretsUntouched() {
        val id = UUID.randomUUID().toString()
        rows(row(id))
        bind("embedding", id)
        val secretPrefs = context.getSharedPreferences("extension-secrets-v080", 0)
        secretPrefs.edit().putString(id, "synthetic-encrypted-placeholder").commit()
        val source = context.getSharedPreferences("service-connections", 0)
        var failedCommits = 0
        val failing =
            object : SharedPreferences by source {
                override fun edit(): SharedPreferences.Editor {
                    val editor = source.edit()
                    return object : SharedPreferences.Editor by editor {
                        override fun putString(
                            key: String,
                            value: String?,
                        ): SharedPreferences.Editor {
                            editor.putString(key, value)
                            return this
                        }

                        override fun commit(): Boolean {
                            failedCommits++
                            return false
                        }
                    }
                }
            }
        val wrapped =
            object : ContextWrapper(context) {
                override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
                    if (name == "service-connections") failing
                    else super.getSharedPreferences(name, mode)
            }
        val notices = mutableListOf<String>()
        ServiceConnections(wrapped) { notices.add(it) }.delete(id)
        assertEquals("The fluent editor must reach the injected commit failure", 1, failedCommits)
        assertEquals(id, bindings.reference("embedding")!!.connection)
        assertEquals(id, ServiceConnections(context).all().single().getString("id"))
        assertTrue(secretPrefs.contains(id))
        assertEquals(1, notices.size)
        assertTrue(notices.single().contains("未能保存"))
    }

    @Test
    fun resolverPrefersServiceAndKeepsExplicitLegacyConnectionCompatibility() {
        bind("embedding", "explicit-old-id", "old-model")
        val visited = mutableListOf<ChatKnowledgeModelRef>()
        assertEquals(
            "service",
            bindings.resolve(
                "embedding",
                { "service" },
                {
                    fail("Legacy must not override a matching service")
                    null
                },
                { fail("Valid service must not warn") },
            ),
        )
        val legacy =
            bindings.resolve(
                "embedding",
                { null },
                {
                    visited.add(it)
                    "legacy"
                },
                { fail("Valid legacy binding must not warn") },
            )
        assertEquals("legacy", legacy)
        assertEquals(listOf(ChatKnowledgeModelRef("explicit-old-id", "old-model")), visited)
    }

    @Test
    fun missingOrInvalidBindingDoesNotPickAnotherConnection() {
        val problems = mutableListOf<ChatKnowledgeModelRef>()
        bind("embedding", "")
        assertNull(
            bindings.resolve<String>(
                "embedding",
                { error("No connection selected") },
                {
                    error("Must not select the default legacy credential")
                },
                problems::add,
            ),
        )
        bind("embedding", "missing")
        assertNull(bindings.resolve<String>("embedding", { null }, { null }, problems::add))
        bind("embedding", "damaged")
        assertNull(
            bindings.resolve<String>(
                "embedding",
                { error("Broken configuration") },
                {
                    error("A corrupt service must not fall through to a different source")
                },
                problems::add,
            ),
        )
        assertEquals(listOf("", "missing", "damaged"), problems.map { it.connection })
    }

    @Test
    fun configurationCancellationIsNeverConvertedIntoFallback() {
        bind("embedding", "cancelled")
        val cancelled = CancellationException("stopped")
        val thrown =
            assertThrows(CancellationException::class.java) {
                bindings.resolve<String>(
                    "embedding",
                    { throw cancelled },
                    { null },
                    {
                        fail("Cancellation must not display a configuration warning")
                    },
                )
            }
        assertSame(cancelled, thrown)
    }

    @Test
    fun unconfiguredKnowledgeRetainsTextRankingWithoutWarnings() {
        val notices = mutableListOf<String>()
        withKnowledge(notices) { knowledge ->
            val items = listOf(chatJson("text" to "小狗"), chatJson("text" to "猫猫"))
            assertEquals("猫猫", knowledge.select("猫", items, final = 1).single().getString("text"))
            assertTrue(notices.isEmpty())
        }
    }

    @Test
    fun staleAndMissingSecretBindingsFallBackToTextAndWarnOnlyOnceUntilChanged() {
        val existing = UUID.randomUUID().toString()
        rows(row(existing)) // No encrypted key: configuration is unusable, no HTTP call is made.
        bind("embedding", "deleted-connection")
        bind("rerank", existing)
        val notices = mutableListOf<String>()
        withKnowledge(notices) { knowledge ->
            val items = listOf(chatJson("text" to "小狗"), chatJson("text" to "猫猫"))
            repeat(2) {
                assertEquals(
                    "猫猫",
                    knowledge.select("猫", items, final = 1).single().getString("text"),
                )
            }
            assertEquals(listOf(ChatKnowledgeBindings.UNAVAILABLE_NOTICE), notices)
            prefs.edit().clear().commit()
            knowledge.select("猫", items)
            assertEquals(1, notices.size)
            bind("embedding", "deleted-connection")
            knowledge.select("猫", items)
            assertEquals(2, notices.size)
        }
    }

    @Test
    fun cancelledTextRetrievalDoesNotReturnSuccessOrDisplayWarning() {
        bind("embedding", "deleted")
        val notices = mutableListOf<String>()
        withKnowledge(notices) { knowledge ->
            val turn = ChatTurnRequest().apply { cancel() }
            assertThrows(CancellationException::class.java) {
                knowledge.select("猫", listOf(chatJson("text" to "猫猫")), turn = turn)
            }
            assertTrue(notices.isEmpty())
        }
    }
}
