package dev.deepseek.mobile

import android.Manifest
import android.content.Context
import android.media.AudioManager
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaRecorder
import android.os.Build
import android.os.SystemClock
import androidx.core.content.PermissionChecker
import java.io.File

internal enum class VoiceProblem(val notice: String) {
    Permission("未获得麦克风权限，请允许录音后重新按住说话；若不再弹出授权，请到系统设置中开启"),
    Muted("麦克风已关闭或被系统静音，请开启麦克风后重新录音"),
    Start("无法启动录音，请检查麦克风是否被其他应用占用"),
    Interrupted("录音已中断，请重新录制"),
    TooShort("录音时间太短，请再试一次"),
    Empty("没有录到声音，请检查麦克风权限后重新录音"),
}

internal class VoiceRecordingException(val problem: VoiceProblem) :
    IllegalStateException(problem.notice)

internal fun microphoneProblem(context: Context): VoiceProblem? =
    when {
        PermissionChecker.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) !=
            PermissionChecker.PERMISSION_GRANTED -> VoiceProblem.Permission
        context.getSystemService(AudioManager::class.java)?.isMicrophoneMute == true ->
            VoiceProblem.Muted
        else -> null
    }

internal interface VoiceRecorderBackend {
    fun start(file: File)

    fun amplitude(): Int

    fun silenced(): Boolean

    fun stop()

    fun release()
}

@Suppress("DEPRECATION")
internal class AndroidVoiceRecorder(context: Context) : VoiceRecorderBackend {
    private val recorder =
        if (Build.VERSION.SDK_INT >= 31) MediaRecorder(context) else MediaRecorder()

    override fun start(file: File) {
        recorder.setAudioSource(MediaRecorder.AudioSource.MIC)
        recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
        recorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
        recorder.setOutputFile(file.path)
        recorder.prepare()
        recorder.start()
    }

    override fun amplitude() = recorder.maxAmplitude

    override fun silenced() = recorder.activeRecordingConfiguration?.isClientSilenced == true

    override fun stop() = recorder.stop()

    override fun release() = recorder.release()
}

/** Only finish() may hand a validated file to the uploader; all other exits discard it. */
internal class VoiceRecording
private constructor(
    private val file: File,
    private val recorder: VoiceRecorderBackend,
    private val access: () -> VoiceProblem?,
    private val now: () -> Long,
    private val validate: (File) -> Boolean,
) {
    private val started = now()
    private var closed = false
    private var peak = 0
    private var failure: VoiceProblem? = null

    @Synchronized
    fun amplitude(): Int {
        if (closed) return 0
        try {
            access()?.let { throw VoiceRecordingException(it) }
            if (recorder.silenced()) throw VoiceRecordingException(VoiceProblem.Muted)
            return recorder.amplitude().coerceAtLeast(0).also { peak = maxOf(peak, it) }
        } catch (e: Exception) {
            val problem = (e as? VoiceRecordingException)?.problem ?: VoiceProblem.Interrupted
            failure = problem
            throw VoiceRecordingException(problem)
        }
    }

    @Synchronized
    fun finish(): File {
        if (closed) throw VoiceRecordingException(VoiceProblem.Interrupted)
        var stopped = false
        try {
            failure?.let { throw VoiceRecordingException(it) }
            amplitude()
            if (now() - started < MIN_DURATION_MS)
                throw VoiceRecordingException(VoiceProblem.TooShort)
            recorder.stop()
            stopped = true
        } catch (e: VoiceRecordingException) {
            throw e
        } catch (e: SecurityException) {
            throw VoiceRecordingException(VoiceProblem.Permission)
        } catch (e: Exception) {
            throw VoiceRecordingException(VoiceProblem.Interrupted)
        } finally {
            closed = true
            runCatching { recorder.release() }
            if (!stopped) file.delete()
        }
        try {
            // Some ROMs let MediaRecorder start while returning only silence. A valid MP4
            // header or a successful stop is not proof that microphone data was captured.
            if (peak == 0 || file.length() == 0L || !validate(file))
                throw VoiceRecordingException(VoiceProblem.Empty)
            access()?.let { throw VoiceRecordingException(it) }
            return file
        } catch (e: Exception) {
            file.delete()
            throw (e as? VoiceRecordingException ?: VoiceRecordingException(VoiceProblem.Empty))
        }
    }

    @Synchronized
    fun cancel() {
        if (!closed) {
            closed = true
            runCatching { recorder.release() }
        }
        file.delete()
    }

    companion object {
        internal const val MIN_DURATION_MS = 500L

        fun start(
            directory: File,
            access: () -> VoiceProblem?,
            create: () -> VoiceRecorderBackend,
            now: () -> Long = SystemClock::elapsedRealtime,
            validate: (File) -> Boolean = ::hasRecordedAudio,
        ): VoiceRecording {
            // Check before constructing MediaRecorder or even allocating an empty file.
            access()?.let { throw VoiceRecordingException(it) }
            directory.mkdirs()
            val file = File.createTempFile("voice-", ".m4a", directory)
            var recorder: VoiceRecorderBackend? = null
            try {
                val backend = create()
                recorder = backend
                backend.start(file)
                return VoiceRecording(file, backend, access, now, validate).also {
                    // Android returns zero on the first amplitude read; prime it now.
                    it.amplitude()
                }
            } catch (e: Exception) {
                runCatching { recorder?.release() }
                file.delete()
                throw when (e) {
                    is VoiceRecordingException -> e
                    is SecurityException -> VoiceRecordingException(VoiceProblem.Permission)
                    else -> VoiceRecordingException(VoiceProblem.Start)
                }
            }
        }
    }
}

private fun hasRecordedAudio(file: File): Boolean {
    val extractor = MediaExtractor()
    try {
        extractor.setDataSource(file.path)
        for (track in 0 until extractor.trackCount) {
            val format = extractor.getTrackFormat(track)
            if (format.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") != true) continue
            if (
                !format.containsKey(MediaFormat.KEY_DURATION) ||
                    format.getLong(MediaFormat.KEY_DURATION) <
                        VoiceRecording.MIN_DURATION_MS * 1000L
            )
                continue
            extractor.selectTrack(track)
            return extractor.sampleTime >= 0L && extractor.sampleSize > 0L
        }
        return false
    } finally {
        extractor.release()
    }
}
