package dev.deepseek.mobile

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class ProviderKeyStoreTest {
    @Test
    fun migratesAnEncryptedDeepSeekKeyAndIsolatesSupplierCapabilities() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val prefs =
            context.getSharedPreferences("provider-test-${UUID.randomUUID()}", Context.MODE_PRIVATE)
        val scoped =
            object : ContextWrapper(context) {
                override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
                    prefs
            }
        val store = KeyStore(scoped)
        val legacy = "test-legacy-deepseek-1234"
        val image = "test-image-openai-5678"
        try {
            store.save(legacy)
            val encrypted =
                JSONArray(prefs.getString("entries", "[]")).getJSONObject(0).getString("encrypted")
            assertTrue(prefs.edit().clear().putString("encrypted", encrypted).commit())

            val migrated = store.list().single()
            assertEquals(ApiProvider.DEEPSEEK, migrated.provider)
            assertEquals(setOf(ApiCapability.CHAT), migrated.capabilities)
            assertTrue(migrated.selected)
            assertEquals(legacy, store.resolve(ApiProvider.DEEPSEEK, ApiCapability.CHAT)?.secret)
            assertFalse(prefs.contains("encrypted"))

            val imageId = store.save(image, "图片", ApiProvider.OPENAI, setOf(ApiCapability.IMAGE))
            assertNull(store.resolve(ApiProvider.OPENAI, ApiCapability.CHAT))
            assertNull(store.resolve(ApiProvider.DEEPSEEK, ApiCapability.CHAT, imageId))
            assertEquals(image, store.resolve(ApiProvider.OPENAI, ApiCapability.IMAGE)?.secret)
            assertEquals(legacy, store.resolve(ApiProvider.DEEPSEEK, ApiCapability.CHAT)?.secret)
            assertFalse(prefs.getString("entries", "").orEmpty().contains(image))

            prefs.edit().putString("preferred-provider","openai").commit()
            assertFalse(KeyStore(scoped).list().single { it.id == imageId }.selected)
            assertFalse(prefs.contains("preferred-provider"))
            store.update(imageId, "图片", emptySet())
            assertNull(store.resolve(ApiProvider.OPENAI, ApiCapability.IMAGE))
            val reopened = KeyStore(scoped)
            assertTrue(reopened.list().single { it.id == imageId }.capabilities.isEmpty())
            reopened.delete(imageId)
            assertEquals(migrated.id, reopened.list().single().id)
        } finally {
            store.clear()
        }
    }
}
