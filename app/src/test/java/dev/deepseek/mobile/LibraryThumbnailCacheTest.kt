package dev.deepseek.mobile

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class LibraryThumbnailCacheTest {
    @Test
    fun excerptsAreBoundedAndCacheCannotCrossOwners() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val store = AttachmentStore(context)
        val session = UUID.randomUUID().toString()
        val file =
            store.save(
                "local text ".repeat(1000).byteInputStream(),
                session,
                "test.txt",
                "text/plain",
            )
        val item =
            ConversationFileItem(
                "work:$session:${file.id}",
                file.id,
                file.name,
                file.mime,
                file.size,
                "source",
                1000,
                true,
                workSession = session,
            )
        val cache = LibraryThumbnailCache()
        val thumbnail = cache.load(context, item)
        assertTrue(thumbnail.excerpt.startsWith("local text"))
        assertTrue(thumbnail.excerpt.length <= 900)
        assertSame(thumbnail, cache.load(context, item))
        assertTrue(cache.load(context, item.copy(workSession = "another-owner")).excerpt.isEmpty())
        assertTrue(
            cache
                .load(context, item.copy(workSession = "", chatService = "remote"))
                .excerpt
                .isEmpty(),
        )
    }
}
