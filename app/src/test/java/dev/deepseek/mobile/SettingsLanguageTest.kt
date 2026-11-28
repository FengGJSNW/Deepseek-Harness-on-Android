package dev.deepseek.mobile

import android.app.Application
import android.app.LocaleManager
import android.content.ComponentName
import android.content.pm.ActivityInfo
import android.os.LocaleList
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class SettingsLanguageTest {
    private val context
        get() = ApplicationProvider.getApplicationContext<Application>()

    @Before
    fun prepare() {
        context.getSharedPreferences("settings-profile", 0).edit().clear().commit()
        context.getSystemService(LocaleManager::class.java).applicationLocales =
            LocaleList.getEmptyLocaleList()
        SettingsPreferences.load(context)
    }

    @Test
    fun mainActivityHandlesLocaleAndDirectionWithoutReplacingItsWindow() {
        val info =
            context.packageManager.getActivityInfo(
                ComponentName(context, MainActivity::class.java),
                0,
            )
        val changes =
            ActivityInfo.CONFIG_LOCALE or
                ActivityInfo.CONFIG_LAYOUT_DIRECTION or
                ActivityInfo.CONFIG_KEYBOARD_HIDDEN
        assertEquals(changes, info.configChanges and changes)
    }

    @Test
    fun languageChangesAndSystemChangesStayInSyncWithoutResettingOtherSettings() {
        SettingsPreferences.update("description", "keep this profile")
        SettingsPreferences.update("language", "en")
        val manager = context.getSystemService(LocaleManager::class.java)
        assertEquals("en", manager.applicationLocales[0].language)
        assertEquals("Settings", settingText("设置", "Settings"))
        manager.applicationLocales = LocaleList.forLanguageTags("zh-CN")
        SettingsPreferences.syncApplicationLanguage(context)
        assertEquals("zh", SettingsPreferences.language)
        assertEquals(
            "zh",
            context.getSharedPreferences("settings-profile", 0).getString("language", null),
        )
        assertEquals("keep this profile", SettingsPreferences.description)
        SettingsPreferences.load(context)
        assertEquals("zh", SettingsPreferences.language)
        assertEquals("keep this profile", SettingsPreferences.description)
    }

    @Test
    fun clearingTheAppLanguageOverrideUsesTheUpdatedSystemConfiguration() {
        SettingsPreferences.update("language", "zh")
        context.getSystemService(LocaleManager::class.java).applicationLocales =
            LocaleList.getEmptyLocaleList()
        val configuration = android.content.res.Configuration(context.resources.configuration)
        configuration.setLocales(LocaleList.forLanguageTags("en-US"))
        SettingsPreferences.syncApplicationLanguage(
            context.createConfigurationContext(configuration),
        )
        assertEquals("en", SettingsPreferences.language)
        assertEquals(
            "en",
            context.getSharedPreferences("settings-profile", 0).getString("language", null),
        )
    }

    @Test
    fun invalidLanguageDoesNotOverwriteTheSavedChoiceOrFrameworkLocale() {
        SettingsPreferences.update("language", "en")
        assertThrows(IllegalArgumentException::class.java) {
            SettingsPreferences.update("language", "invalid")
        }
        assertEquals("en", SettingsPreferences.language)
        assertEquals(
            "en",
            context.getSystemService(LocaleManager::class.java).applicationLocales[0].language,
        )
        assertEquals(
            "en",
            context.getSharedPreferences("settings-profile", 0).getString("language", null),
        )
    }
}
