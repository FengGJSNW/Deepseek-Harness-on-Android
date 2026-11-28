package dev.deepseek.mobile

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class KnowledgeModelBindingsTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val prefs = context.getSharedPreferences("knowledge-models", 0)
    private val bindings = KnowledgeModelBindings(prefs)

    @Before
    fun clear() {
        prefs.edit().clear().commit()
    }

    @Test
    fun readsExistingBindingsWithoutMigration() {
        prefs
            .edit()
            .putString("embedding.connection", "legacy")
            .putString("embedding.model", "embed-v1")
            .commit()
        assertEquals("embed-v1", bindings.model("embedding", "legacy"))
        assertEquals("", bindings.model("embedding", "other"))
        assertEquals("", bindings.model("embedding", ""))
    }

    @Test
    fun blankNewConnectionDoesNotClearAnotherConnectionsModels() {
        bindings.save("", "existing", "embed-v1", "rerank-v1")
        bindings.save("", "new", "", "")
        assertEquals("embed-v1", bindings.model("embedding", "existing"))
        assertEquals("rerank-v1", bindings.model("rerank", "existing"))
    }

    @Test
    fun editingAddressMovesModelsToTheReplacementConnection() {
        bindings.save("", "old", "embed-v1", "rerank-v1")
        val draft = KnowledgeModelDraft(bindings, "old")
        draft.save("replacement")
        assertEquals("embed-v1", bindings.model("embedding", "replacement"))
        assertEquals("rerank-v1", bindings.model("rerank", "replacement"))
        assertEquals("", bindings.model("embedding", "old"))
    }

    @Test
    fun blankOnlyClearsTheEditedConnectionsBinding() {
        bindings.save("", "first", "embed-v1", "rerank-v1")
        bindings.save("", "second", "", "rerank-v2")
        bindings.save("first", "first", "", "")
        assertFalse(prefs.contains("embedding.connection"))
        assertEquals("rerank-v2", bindings.model("rerank", "second"))
    }

    @Test
    fun nonblankModelReplacesOnlyTheExplicitRole() {
        bindings.save("", "first", "embed-v1", "rerank-v1")
        bindings.save("", "second", " embed-v2 ", "")
        assertEquals("embed-v2", bindings.model("embedding", "second"))
        assertEquals("rerank-v1", bindings.model("rerank", "first"))
    }
}
