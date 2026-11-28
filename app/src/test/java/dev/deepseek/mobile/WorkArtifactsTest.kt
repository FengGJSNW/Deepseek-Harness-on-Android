package dev.deepseek.mobile

import org.junit.Assert.*
import org.junit.Test

class WorkArtifactsTest {
    private val image = "11111111-1111-1111-1111-111111111111"
    private val result = "22222222-2222-2222-2222-222222222222"

    private fun entry(
        type: String,
        text: String = "",
        files: List<String> = emptyList(),
        task: String = "a",
    ) = ChatEntry(type, text, files = files, taskId = task)

    @Test
    fun finalCardFollowsAllReplyParagraphsAndSourceIsUnchanged() {
        val source =
            listOf(
                entry("tool"),
                entry("file", files = listOf(image)),
                entry("assistant", "第一段"),
                entry("assistant", "第二段"),
            )
        val saved = source.toList()
        val view = workArtifactEntries(source)
        assertEquals(
            listOf("tool", "assistant", "assistant", "work_delivery"),
            view.map { it.type },
        )
        assertEquals(listOf(image), view.last().files)
        assertEquals(saved, source)
    }

    @Test
    fun earlierUncitedProductsRemainInlineAndFinalReferencePromotesOnlyItsFile() {
        val source =
            listOf(
                entry("tool"),
                entry("file", files = listOf(image, result)),
                entry("tool"),
                entry("assistant", "完成：[作品](dsha://file/$result)"),
            )
        val view = workArtifactEntries(source)
        assertEquals(listOf(image), view.single { it.type == "file" }.files)
        assertEquals(listOf(result), view.last().files)
        assertEquals("work_delivery", view.last().type)
    }

    @Test
    fun bookkeepingAfterFinalProseDoesNotDemoteItsReferencedDelivery() {
        val view =
            workArtifactEntries(
                listOf(
                    entry("tool"),
                    entry("file", files = listOf(result)),
                    entry("assistant", "[最终作品](dsha://file/$result)"),
                    entry("tool", "{\"name\":\"memory_write\",\"status\":\"done\"}"),
                ),
            )
        assertFalse(view.any { it.type == "file" })
        assertEquals("work_delivery", view.last().type)
        assertEquals(listOf(result), view.last().files)
    }

    @Test
    fun codeExamplesDoNotPromoteWorkingFilesToFinalDeliveries() {
        val view =
            workArtifactEntries(
                listOf(
                    entry("file", files = listOf(image)),
                    entry("tool"),
                    entry("assistant", "`[example](dsha://file/$image)`"),
                ),
            )
        assertFalse(view.any { it.type == "work_delivery" })
        assertEquals(listOf(image), view.first().files)
    }

    @Test
    fun duplicateDeliveriesCollapseWithoutLosingAccompanyingText() {
        val view =
            workArtifactEntries(
                listOf(
                    entry("file", "附件说明", listOf(image, image)),
                    entry("file", files = listOf(image)),
                    entry("assistant", "完成"),
                ),
            )
        assertEquals("附件说明", view.first().text)
        assertTrue(view.first().files.isEmpty())
        assertEquals(listOf(image), view.last().files)
    }

    @Test
    fun cardsNeverCrossUserOrTaskBoundaries() {
        val view =
            workArtifactEntries(
                listOf(
                    entry("file", files = listOf(image)),
                    entry("assistant", "A完成"),
                    entry("user", "下一条"),
                    entry("file", files = listOf(result), task = "b"),
                    entry("assistant", "B完成", task = "b"),
                ),
            )
        assertEquals(
            listOf("assistant", "work_delivery", "user", "assistant", "work_delivery"),
            view.map { it.type },
        )
        assertEquals("a", view[1].taskId)
        assertEquals("b", view.last().taskId)
    }

    @Test
    fun cancelledWorkRetainsPublishedFilesAndNeverInventsAFile() {
        val source =
            listOf(
                entry("tool", "{\"status\":\"failed\"}"),
                entry("file", files = listOf(image)),
                entry("system", "任务中断"),
            )
        val view = workArtifactEntries(source)
        assertEquals(listOf(image), view.last().files)
        assertEquals("任务中断", view[1].text)
        assertTrue(
            workArtifactEntries(listOf(entry("system", "失败"))).none { it.type == "work_delivery" },
        )
    }

    @Test
    fun explicitAssistantAttachmentsAndUserUploadsKeepTheirOriginalPosition() {
        val upload = entry("user", files = listOf(image))
        val inline = entry("assistant", "中间结果", listOf(result))
        assertEquals(listOf(upload, inline), workArtifactEntries(listOf(upload, inline)))
    }
}
