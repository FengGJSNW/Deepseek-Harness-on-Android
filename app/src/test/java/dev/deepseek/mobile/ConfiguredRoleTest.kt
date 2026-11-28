package dev.deepseek.mobile

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.io.File
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ConfiguredRoleTest {
    @Test
    fun createUsesChosenConfigurationAndItsPersonaWithoutAnExtraPersonaSelection() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = ChatDatabase(File(context.cacheDir, "configured-role"))
        val profiles = ChatProfiles(context)
        val persona = store.tx {
            store.edit("template", chatJson("name" to "测试设定", "prompt" to "测试指令"))
        }
        val config = profiles.newProfile("选择的配置")
        profiles.update(config, "provider_settings.default_personality", persona.getString("id"))
        val result =
            createConfiguredRole(
                store,
                profiles,
                chatJson(
                    "config" to config.getString("id"),
                    "name" to "角色昵称",
                    "bio" to "角色简介",
                ),
            )
        val role = store.role(result.getString("id"))
        assertEquals("角色昵称", role.getString("name"))
        assertEquals("角色简介", role.getString("bio"))
        assertEquals(persona.getString("id"), role.getString("template"))
        assertEquals("测试指令", JSONObject(role.getString("snapshot")).getString("prompt"))
        assertEquals(
            config.getString("id"),
            ChatProfiles(context).active(role.getString("id")).getString("id"),
        )
        assertEquals(role.getString("id"), store.room(result.getString("room")).getString("peer"))
    }

    @Test
    fun emptyPersonaIsValidButDeletedConfigurationDoesNotCreateAnOrphanRole() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = ChatDatabase(File(context.cacheDir, "plain-config-role"))
        val profiles = ChatProfiles(context)
        assertThrows(IllegalArgumentException::class.java) {
            createConfiguredRole(store, profiles, chatJson("config" to "missing", "name" to "不应创建"))
        }
        val stale = profiles.newProfile("已删除人格的配置")
        profiles.update(stale, "provider_settings.default_personality", "missing-persona")
        assertThrows(Exception::class.java) {
            createConfiguredRole(
                store,
                profiles,
                chatJson("config" to stale.getString("id"), "name" to "不应创建"),
            )
        }
        assertEquals(0, store.state().items("rooms").size)
        assertEquals(0, store.state().items("roles").size)
        val result =
            createConfiguredRole(store, profiles, chatJson("config" to "default", "name" to "默认角色"))
        assertEquals("", store.role(result.getString("id")).getString("template"))
        assertEquals("default", profiles.assignment(result.getString("id")))
    }
}
