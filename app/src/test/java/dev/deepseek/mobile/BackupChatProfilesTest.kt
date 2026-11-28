package dev.deepseek.mobile

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class BackupChatProfilesTest {
    @get:Rule val temporary = TemporaryFolder()
    private val context
        get() = ApplicationProvider.getApplicationContext<Context>()

    private fun row(): JSONObject {
        val values =
            JSONObject()
                .put("provider_settings.image_caption_prompt", "请描述图片")
                .put("provider_settings.enable", true)
                .put(
                    "models.chat",
                    JSONArray()
                        .put(
                            JSONObject().put("ref", "local-connection:model").put("enabled", true),
                        ),
                )
        val profile =
            JSONObject()
                .put("id", "profile")
                .put("name", "测试配置")
                .put("description", "人设说明")
                .put("values", values)
        return JSONObject()
            .put("profiles", JSONArray().put(profile).toString())
            .put("default", "profile")
            .put("active", "profile")
            .put("role.legacy-role", "profile")
    }

    private fun portable(row: JSONObject) =
        JSONObject()
            .put("version", 1)
            .put("groups", JSONObject().put(BackupChatProfiles.group, row))

    @Test
    fun whitelistMatchesEveryCurrentProfileFieldWithoutAllowingExtraPreferences() {
        assertEquals(ChatProfiles(context).fields.keys, BackupChatProfiles.valueKeys)
        val unknown = row().put("access_token", "secret")
        assertThrows(IllegalArgumentException::class.java) { BackupChatProfiles.validate(unknown) }
        val badValue = row()
        val profiles = JSONArray(badValue.getString("profiles"))
        profiles.getJSONObject(0).getJSONObject("values").put("provider_settings.api_key", "secret")
        badValue.put("profiles", profiles.toString())
        assertThrows(IllegalArgumentException::class.java) { BackupChatProfiles.validate(badValue) }
    }

    @Test
    fun transportCopyPreservesRoleConfigurationButDisconnectsProvidersAndKnowledge() {
        val original = portable(row())
        val before = original.toString()
        val clean =
            BackupPortableSettings.sanitizeForImport(original)
                .getJSONObject("groups")
                .getJSONObject(BackupChatProfiles.group)
        assertEquals(before, original.toString())
        assertEquals("profile", clean.getString("role.legacy-role"))
        val profile = JSONArray(clean.getString("profiles")).getJSONObject(0)
        assertEquals("人设说明", profile.getString("description"))
        val values = profile.getJSONObject("values")
        assertEquals("请描述图片", values.getString("provider_settings.image_caption_prompt"))
        assertFalse(values.getBoolean("provider_settings.enable"))
        assertFalse(values.getBoolean("kb_enabled"))
        assertFalse(values.getBoolean("provider_ltm_settings.active_reply.enable"))
        assertFalse(profile.getJSONObject("modelGroups").getBoolean("models.chat"))
        assertEquals(0, values.getJSONArray("models.chat").length())
        assertEquals(0, values.getJSONArray("kb_names").length())
    }

    @Test
    fun rollbackRestoresExactKnownPreferencesAndRemovesIntroducedRoleAssignments() {
        val prefs = context.getSharedPreferences(BackupChatProfiles.group, 0)
        prefs.edit().clear().putString("unknown-device-setting", "local-only").commit()
        val before = BackupChatProfiles.capture(context)
        BackupChatProfiles.apply(context, row())
        assertEquals("profile", prefs.getString("role.legacy-role", null))
        BackupChatProfiles.apply(context, before)
        assertFalse(prefs.contains("role.legacy-role"))
        assertFalse(prefs.contains("profiles"))
        assertEquals("local-only", prefs.getString("unknown-device-setting", null))
        val clean = BackupChatProfiles.sanitize(before)
        assertFalse(
            JSONArray(clean.getString("profiles"))
                .getJSONObject(0)
                .getJSONObject("values")
                .getBoolean("provider_settings.enable"),
        )
    }

    @Test
    fun rejectsDanglingAssignmentsAndRestoringProfileIdsWithoutTheAssociatedChatDatabase() {
        assertThrows(IllegalArgumentException::class.java) {
            BackupChatProfiles.validate(row().put("role.legacy-role", "missing"))
        }
        val root = temporary.newFolder().canonicalFile
        File(root, "portable-settings.json").writeText(portable(row()).toString())
        assertThrows(IllegalArgumentException::class.java) {
            BackupSemanticValidation.validateAndSanitize(root, setOf("portable-settings.json"))
        }
        BackupSemanticValidation.validateAndSanitize(
            root,
            setOf("portable-settings.json", "role-chat"),
        )
        val clean =
            JSONObject(File(root, "portable-settings.json").readText())
                .getJSONObject("groups")
                .getJSONObject(BackupChatProfiles.group)
        assertFalse(
            JSONArray(clean.getString("profiles"))
                .getJSONObject(0)
                .getJSONObject("values")
                .getBoolean("provider_settings.enable"),
        )
    }
}
