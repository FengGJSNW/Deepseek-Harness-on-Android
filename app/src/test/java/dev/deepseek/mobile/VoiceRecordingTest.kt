package dev.deepseek.mobile

import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class VoiceRecordingTest {
    @get:Rule val temporary = TemporaryFolder()

    private class Recorder : VoiceRecorderBackend {
        var releases = 0
        var stops = 0
        var level = 40
        var muted = false
        var failStart = false
        var failStop = false
        var empty = false

        override fun start(file: File) {
            if (failStart) error("start failed")
            if (!empty) file.writeBytes(byteArrayOf(1, 2, 3))
        }

        override fun amplitude() = level

        override fun silenced() = muted

        override fun stop() {
            stops++
            if (failStop) error("stop failed")
        }

        override fun release() {
            releases++
        }
    }

    private fun fails(problem: VoiceProblem, action: () -> Unit) {
        try {
            action()
            fail("capture must not reach an uploader")
        } catch (e: VoiceRecordingException) {
            assertEquals(problem, e.problem)
        }
    }

    @Test
    fun deniedPermissionAllocatesNeitherRecorderNorFile() {
        var created = false
        fails(VoiceProblem.Permission) {
            VoiceRecording.start(
                temporary.root,
                { VoiceProblem.Permission },
                {
                    created = true
                    Recorder()
                },
                now = { 0L },
                validate = { true },
            )
        }
        assertFalse(created)
        assertEquals(0, temporary.root.listFiles()!!.size)
    }

    @Test
    fun everyFailureDiscardsTheClipAndReleasesTheMicrophone() {
        for (problem in
            listOf(
                VoiceProblem.Start,
                VoiceProblem.Interrupted,
                VoiceProblem.TooShort,
                VoiceProblem.Empty,
                VoiceProblem.Muted,
                VoiceProblem.Permission,
            )) {
            val recorder =
                Recorder().apply {
                    failStart = problem == VoiceProblem.Start
                    failStop = problem == VoiceProblem.Interrupted
                }
            var now = 0L
            var access: VoiceProblem? = null
            fails(problem) {
                val capture =
                    VoiceRecording.start(
                        temporary.root,
                        { access },
                        { recorder },
                        now = { now },
                        validate = { true },
                    )
                now = if (problem == VoiceProblem.TooShort) 100L else 1000L
                if (problem == VoiceProblem.Empty) recorder.empty = true
                if (problem == VoiceProblem.Muted) recorder.muted = true
                if (problem == VoiceProblem.Permission) access = VoiceProblem.Permission
                if (problem == VoiceProblem.Empty)
                    temporary.root.listFiles()!!.forEach { it.writeBytes(byteArrayOf()) }
                capture.finish()
            }
            assertEquals(problem.name, 0, temporary.root.listFiles()!!.size)
            assertEquals(problem.name, 1, recorder.releases)
        }
    }

    @Test
    fun silentOrHeaderOnlyRecordingsCannotBeSentOrTranscribed() {
        for (silent in listOf(true, false)) {
            var now = 0L
            val recorder = Recorder().apply { if (silent) level = 0 }
            val capture =
                VoiceRecording.start(
                    temporary.root,
                    { null },
                    { recorder },
                    now = { now },
                    validate = { silent },
                )
            now = 1000L
            fails(VoiceProblem.Empty) { capture.finish() }
            assertEquals(0, temporary.root.listFiles()!!.size)
        }
    }

    @Test
    fun permissionLossIsStickyEvenWhenRestoredBeforeRelease() {
        var now = 0L
        var access: VoiceProblem? = null
        val recorder = Recorder()
        val capture =
            VoiceRecording.start(
                temporary.root,
                { access },
                { recorder },
                now = { now },
                validate = { true },
            )
        access = VoiceProblem.Permission
        fails(VoiceProblem.Permission) { capture.amplitude() }
        access = null
        now = 1000L
        fails(VoiceProblem.Permission) { capture.finish() }
        assertEquals(0, temporary.root.listFiles()!!.size)
    }

    @Test
    fun cancelDoesNotStopOrPublishAndValidClipCanOnlyBeFinishedOnce() {
        val cancelled = Recorder()
        val first =
            VoiceRecording.start(
                temporary.root,
                { null },
                { cancelled },
                now = { 0L },
                validate = { true },
            )
        first.cancel()
        first.cancel()
        fails(VoiceProblem.Interrupted) { first.finish() }
        assertEquals(0, cancelled.stops)
        assertEquals(1, cancelled.releases)
        assertEquals(0, temporary.root.listFiles()!!.size)
        var now = 0L
        val recorder = Recorder()
        val capture =
            VoiceRecording.start(
                temporary.root,
                { null },
                { recorder },
                now = { now },
                validate = { true },
            )
        now = 1000L
        val file = capture.finish()
        assertTrue(file.length() > 0)
        assertEquals(1, recorder.stops)
        assertEquals(1, recorder.releases)
        fails(VoiceProblem.Interrupted) { capture.finish() }
        capture.cancel()
        assertFalse(file.exists())
    }
}
