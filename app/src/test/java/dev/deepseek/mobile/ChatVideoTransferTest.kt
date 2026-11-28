package dev.deepseek.mobile

import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ChatVideoTransferTest {
    @get:Rule val temp = TemporaryFolder()

    @Test
    fun missingOrGenericMimeUsesCommonVideoExtension() {
        assertEquals("video/mp4", chatAttachmentMime("clip.MP4", null))
        assertEquals("video/webm", chatAttachmentMime("clip.webm", ""))
        assertEquals(
            "video/quicktime",
            chatAttachmentMime("clip.mov", " APPLICATION/OCTET-STREAM; charset=utf-8 "),
        )
        assertEquals("video/x-matroska", chatAttachmentMime("clip.mkv", null))
        assertEquals("video/3gpp", chatAttachmentMime("clip.3gp", null))
        assertEquals("video/mp4", chatAttachmentMime("clip.m4v", null))
    }

    @Test
    fun providerAudioMimeTakesPriorityOverVideoFileName() {
        assertEquals("audio/mp4", chatAttachmentMime("recording.mp4", "audio/mp4"))
        assertEquals("audio/ogg", chatAttachmentMime("voice.ogg", " AUDIO/OGG; codecs=opus "))
        assertEquals("video/webm", chatAttachmentMime("clip.bin", "video/webm"))
    }

    @Test
    fun unknownFilesRemainGenericAttachments() {
        assertEquals("application/octet-stream", chatAttachmentMime("document.bin", null))
        assertEquals("application/octet-stream", chatAttachmentMime("clip.mp4.txt", ""))
        assertEquals("application/pdf", chatAttachmentMime("document.pdf", "application/pdf"))
    }

    @Test
    fun genericFilePartsRestoreVideoMimeFromNameAndKeepFallbackForUnknownNames() {
        val cache = ChatVideoCache(temp.newFolder())
        val entry = cache.importVideo(ChatTurnRequest(), byteArrayOf(1).inputStream())
        val id = "video-" + entry.id
        assertEquals("video/webm", cache.part(id, "clip.webm", "").getString("mime"))
        assertEquals("video/quicktime", cache.part(id, "clip.mov", "").getString("mime"))
        assertEquals("video/mp4", cache.part(id, "attachment.bin", "").getString("mime"))
    }
}
