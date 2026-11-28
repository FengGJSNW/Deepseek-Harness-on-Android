package dev.deepseek.mobile

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class BackupPortableSettingsTest {
    private fun settings(group: String, values: JSONObject) =
        JSONObject().put("version", 1).put("groups", JSONObject().put(group, values))

    @Test
    fun rejectsSecretsAndPrivilegeOrOutboxPreferences() {
        for (group in listOf("credentials", "extension-secrets-v080", "role-chat-client")) {
            assertThrows(IllegalArgumentException::class.java) {
                BackupPortableSettings.validate(
                    settings(group, JSONObject().put("entries", "secret")),
                )
            }
        }
        for (key in listOf("privilegedKeepAlive", "keepSandboxesAwake")) {
            assertThrows(IllegalArgumentException::class.java) {
                BackupPortableSettings.validate(
                    settings("experience-v1", JSONObject().put(key, true)),
                )
            }
        }
    }

    @Test
    fun validatesNumericBoundsAndTypesBeforePreferencesAreWritten() {
        for (value in listOf<Any>("1.1", .1, 3, JSONObject())) {
            assertThrows(IllegalArgumentException::class.java) {
                BackupPortableSettings.validate(
                    settings("experience-v1", JSONObject().put("textScale", value)),
                )
            }
        }
        BackupPortableSettings.validate(
            settings("experience-v1", JSONObject().put("textScale", .85f)),
        )
        BackupPortableSettings.validate(
            settings("experience-v1", JSONObject().put("textScale", JSONObject.NULL)),
        )
    }

    @Test
    fun legacyOnlyChangesExportedFieldsAndTranslatesBrowserAndAgentNames() {
        val old =
            JSONObject()
                .put("maxAgents", 3)
                .put("browser", false)
                .put("phrases", JSONArray().put(JSONObject().put("id", "one").put("text", "你好")))
        val result = BackupPortableSettings.legacy(old).getJSONObject("groups")
        assertEquals(setOf("experience-v1"), result.keys().asSequence().toSet())
        val row = result.getJSONObject("experience-v1")
        assertEquals(3, row.getInt("agents"))
        assertEquals("blocked", row.getString("browserMode"))
        assertFalse(row.has("textScale"))
        assertFalse(row.has("language"))
        assertEquals("你好", JSONArray(row.getString("phrases")).getJSONObject(0).getString("text"))
    }

    @Test
    fun rejectsLocaleAndExternalAvatarGrants() {
        for (key in listOf("language", "avatar")) {
            assertThrows(IllegalArgumentException::class.java) {
                BackupPortableSettings.validate(
                    settings("settings-profile", JSONObject().put(key, "en")),
                )
            }
        }
    }

    @Test
    fun acceptsExistingPhraseCollectionsBeyondTheOldSmallBackupLimit() {
        val phrases = JSONArray()
        repeat(300) {
            phrases.put(JSONObject().put("id", "phrase-$it").put("text", "鲸".repeat(2000)))
        }
        BackupPortableSettings.validate(
            settings("experience-v1", JSONObject().put("phrases", phrases.toString())),
        )
    }

    @Test
    fun rejectsOversizedPhraseCollectionsAndFieldsWithExplicitLimits() {
        val phrases = JSONArray()
        repeat(4097) { phrases.put(JSONObject().put("id", "phrase-$it").put("text", "短语")) }
        val countError =
            assertThrows(IllegalArgumentException::class.java) {
                BackupPortableSettings.validate(
                    settings("experience-v1", JSONObject().put("phrases", phrases.toString())),
                )
            }
        assertTrue(countError.message.orEmpty().contains("4096"))
        val tooLong =
            JSONArray().put(JSONObject().put("id", "phrase").put("text", "字".repeat(2001)))
        assertThrows(IllegalArgumentException::class.java) {
            BackupPortableSettings.validate(
                settings("experience-v1", JSONObject().put("phrases", tooLong.toString())),
            )
        }
    }
}
