package dev.deepseek.mobile

import android.content.Context
import androidx.compose.runtime.staticCompositionLocalOf
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal data class LibraryThumbnail(val image: File? = null, val excerpt: String = "")

/** Page-owned, bounded cache. Re-entering another service or restoring data gets a new cache. */
internal class LibraryThumbnailCache {
    private val entries =
        object : LinkedHashMap<String, LibraryThumbnail>(48, .75f, true) {
            override fun removeEldestEntry(
                eldest: MutableMap.MutableEntry<String, LibraryThumbnail>?,
            ) = size > 48
        }

    @Synchronized private fun get(key: String) = entries[key]

    @Synchronized
    private fun put(key: String, value: LibraryThumbnail) {
        entries[key] = value
    }

    suspend fun load(context: Context, file: ConversationFileItem): LibraryThumbnail {
        val key = "${file.workSession}:${file.key}:${file.updatedAt}:${file.size}"
        get(key)?.let {
            return it
        }
        val result =
            try {
                if (file.workSession.isEmpty() || file.legacyImage) LibraryThumbnail()
                else {
                    val store = AttachmentStore(context)
                    val info = store.get(file.id)
                    check(info.sessionId == file.workSession)
                    val path = store.file(file.id)
                    val kind = libraryKind(info.name, info.mime)
                    if (
                        info.mime in
                            setOf("image/png", "image/jpeg", "image/webp", "image/gif", "image/bmp")
                    )
                        LibraryThumbnail(image = path)
                    else if (
                        kind in setOf(LibraryKind.DOCUMENT, LibraryKind.SHEETS, LibraryKind.SLIDES)
                    )
                        LibraryThumbnail(excerpt = DocumentText.read(path, info, 900).take(900))
                    else LibraryThumbnail()
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                LibraryThumbnail()
            }
        currentCoroutineContext().ensureActive()
        put(key, result)
        return result
    }
}

internal val LocalLibraryThumbnails = staticCompositionLocalOf { LibraryThumbnailCache() }
