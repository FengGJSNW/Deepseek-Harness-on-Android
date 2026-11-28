package dev.deepseek.mobile

import android.content.Context
import androidx.compose.runtime.*

internal val settingsPalette =
    linkedMapOf(
        "蓝" to 0xFF426EFE,
        "红" to 0xFFC54B50,
        "橙" to 0xFFAB561B,
        "黄" to 0xFF977018,
        "绿" to 0xFF288053,
        "青" to 0xFF167E86,
        "紫" to 0xFF795AB5,
        "粉" to 0xFFB44D82,
    )

internal object SettingsPreferences {
    private lateinit var context: Context
    private lateinit var prefs: android.content.SharedPreferences
    var name by mutableStateOf("")
        private set

    var description by mutableStateOf("")
        private set

    var avatar by mutableStateOf("")
        private set

    var language by mutableStateOf("zh")
        private set

    var start by mutableStateOf("")
        private set

    var lastMode by mutableStateOf("")
        private set

    fun rememberMode(mode: String) {
        require(mode in setOf("work", "chat"))
        if (lastMode == mode) return
        lastMode = mode
        if (::prefs.isInitialized) prefs.edit().putString("lastMode", mode).apply()
    }

    var accent by mutableStateOf("蓝")
        private set

    var background by mutableStateOf("流体渐变")
        private set

    var predictions by mutableStateOf(false)
        private set

    var quick by mutableStateOf(false)
        private set

    fun load(ctx: Context) {
        context = ctx.applicationContext
        prefs = ctx.getSharedPreferences("settings-profile", 0)
        name = prefs.getString("name", "").orEmpty()
        description = prefs.getString("description", "").orEmpty()
        avatar = prefs.getString("avatar", "").orEmpty()
        language =
            applicationLanguage(ctx)
                ?: prefs.getString("language", "zh")?.takeIf { it in setOf("zh", "en") }
                ?: "zh"
        start = prefs.getString("start", "").orEmpty()
        lastMode = prefs.getString("lastMode", "").orEmpty()
        accent = prefs.getString("accent", "蓝").orEmpty()
        background = prefs.getString("background", "流体渐变").orEmpty()
        predictions = prefs.getBoolean("predictions", false)
        quick = prefs.getBoolean("quick", false)
    }

    private fun applicationLanguage(ctx: Context): String? {
        if (android.os.Build.VERSION.SDK_INT < 33) return null
        val locales =
            ctx.getSystemService(android.app.LocaleManager::class.java)?.applicationLocales
        return locales?.get(0)?.language?.takeIf { it == "zh" || it == "en" }
    }

    fun syncApplicationLanguage(ctx: Context) {
        if (!::prefs.isInitialized || android.os.Build.VERSION.SDK_INT < 33) return
        // Clearing Android's app-language override returns resources to the system locale.
        val configured =
            applicationLanguage(ctx)
                ?: if (ctx.resources.configuration.locales[0]?.language == "en") "en" else "zh"
        if (language == configured) return
        language = configured
        prefs.edit().putString("language", configured).apply()
    }

    fun update(key: String, value: String) {
        val changedLanguage = key == "language" && language != value
        when (key) {
            "name" -> name = value
            "description" -> description = value
            "avatar" -> avatar = value
            "language" -> {
                require(value == "zh" || value == "en") { "Unsupported application language" }
                language = value
            }
            "start" -> start = value
            "background" -> background = value
            "accent" -> accent = value
            else -> error("Unknown setting")
        }
        prefs.edit().putString(key, value).apply()
        if (changedLanguage && android.os.Build.VERSION.SDK_INT >= 33) {
            val lm = context.getSystemService(android.app.LocaleManager::class.java)
            val locales =
                android.os.LocaleList.forLanguageTags(if (value == "en") "en" else "zh-CN")
            if (lm.applicationLocales != locales) lm.applicationLocales = locales
        }
    }

    fun enablePredictions(value: Boolean) {
        predictions = value
        prefs.edit().putBoolean("predictions", value).apply()
    }

    fun enableQuick(value: Boolean) {
        quick = value
        prefs.edit().putBoolean("quick", value).apply()
    }
}

internal fun settingText(zh: String, en: String): String =
    if (SettingsPreferences.language == "en") en else zh
