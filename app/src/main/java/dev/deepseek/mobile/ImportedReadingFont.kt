package dev.deepseek.mobile

import android.content.Context
import android.graphics.Typeface
import android.graphics.fonts.Font
import android.graphics.fonts.FontFamily
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.runtime.*
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal object ImportedReadingFont {
    const val FAMILY = "dsha-local-reading-font"
    var face by mutableStateOf<Typeface?>(null)
        private set

    var label by mutableStateOf("")
        private set

    private fun target(ctx: Context) = File(ctx.filesDir, "reading-font.otf")

    private fun loadFace(file: File): Typeface {
        val font = Font.Builder(file).build()
        return Typeface.CustomFallbackBuilder(FontFamily.Builder(font).build())
            .setSystemFallback("sans-serif")
            .build()
    }

    fun restore(ctx: Context) {
        val file = target(ctx)
        if (file.isFile) {
            face = runCatching { loadFace(file) }.getOrNull()
            label =
                ctx.getSharedPreferences("font-settings-v080", 0)
                    .getString("importedName", "本地字体")
                    .orEmpty()
        }
    }

    suspend fun importFile(ctx: Context, uri: Uri) {
        val (typeface, name) =
            withContext(Dispatchers.IO) {
                val tmp = File.createTempFile("reading-font-", null, ctx.filesDir)
                try {
                    requireNotNull(ctx.contentResolver.openInputStream(uri)).use { input ->
                        tmp.outputStream().use { output ->
                            val buffer = ByteArray(65536)
                            var total = 0
                            while (true) {
                                val count = input.read(buffer)
                                if (count < 0) break
                                total += count
                                require(total <= 48 * 1024 * 1024) { "字体文件超过 48 MB" }
                                output.write(buffer, 0, count)
                            }
                        }
                    }
                    val result = loadFace(tmp)
                    val name =
                        ctx.contentResolver
                            .query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                            ?.use {
                                if (it.moveToFirst()) it.getString(0) else null
                            }
                            ?.take(100) ?: "本地字体"
                    Files.move(
                        tmp.toPath(),
                        target(ctx).toPath(),
                        StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING,
                    )
                    result to name
                } finally {
                    tmp.delete()
                }
            }
        label = name
        face = typeface
        ctx.getSharedPreferences("font-settings-v080", 0)
            .edit()
            .putString("importedName", name)
            .apply()
        select()
    }

    fun select() {
        FontSettings.otherFamily = FAMILY
        FontSettings.preset = FontPreset.OTHER
        FontSettings.changed()
    }
}
