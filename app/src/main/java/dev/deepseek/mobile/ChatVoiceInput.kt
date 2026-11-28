package dev.deepseek.mobile

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import kotlin.math.ln
import kotlinx.coroutines.delay

internal enum class VoiceRelease {
    Send,
    Cancel,
    Transcribe,
}

internal fun voiceReleaseTarget(
    x: Float,
    y: Float,
    width: Float,
    cancelHeight: Float,
): VoiceRelease =
    if (y >= -cancelHeight) VoiceRelease.Send
    else if (x < width / 2f) VoiceRelease.Cancel else VoiceRelease.Transcribe

internal data class VoiceOverlayState(
    val target: VoiceRelease,
    val amplitude: () -> Int,
    val finish: (VoiceRelease) -> Unit,
)

@Composable
internal fun VoiceHoldButton(
    modifier: Modifier,
    recording: Boolean,
    begin: () -> Boolean,
    choose: (VoiceRelease) -> Unit,
    finish: (VoiceRelease) -> Unit,
) {
    val currentBegin by rememberUpdatedState(begin)
    val currentChoose by rememberUpdatedState(choose)
    val currentFinish by rememberUpdatedState(finish)
    Box(
        modifier
            .height(44.dp)
            .clip(ContinuousShape(10.dp))
            .background(MaterialTheme.colorScheme.onSurface.copy(alpha = .055f))
            .testTag("im-record")
            .semantics(mergeDescendants = true) {
                role = Role.Button
                stateDescription = if (recording) "正在录音" else "未录音"
                onClick(if (recording) "发送录音" else "开始录音") {
                    if (recording) currentFinish(VoiceRelease.Send) else currentBegin()
                    true
                }
            }
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    down.consume()
                    if (!currentBegin()) return@awaitEachGesture
                    var release = VoiceRelease.Cancel
                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            val point = event.changes.firstOrNull { it.id == down.id } ?: break
                            val target =
                                voiceReleaseTarget(
                                    point.position.x,
                                    point.position.y,
                                    size.width.toFloat(),
                                    64.dp.toPx(),
                                )
                            if (point.isConsumed) break
                            currentChoose(target)
                            point.consume()
                            if (!point.pressed) {
                                release = target
                                break
                            }
                        }
                    } finally {
                        currentFinish(release)
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Text(if (recording) "松开 发送" else "按住 说话", style = PrismTypography.body)
    }
}

@Composable
internal fun VoiceRecordingOverlay(state: VoiceOverlayState) {
    var levels by remember { mutableStateOf(List(25) { .08f }) }
    val amplitude by rememberUpdatedState(state.amplitude)
    LaunchedEffect(Unit) {
        while (true) {
            val value = runCatching { amplitude() }.getOrDefault(0).coerceAtLeast(0)
            levels = levels.drop(1) + (ln(1.0 + value) / ln(32769.0)).toFloat().coerceIn(.08f, 1f)
            delay(70)
        }
    }
    val target = state.target
    val bubble =
        if (target == VoiceRelease.Cancel) MaterialTheme.colorScheme.error
        else MaterialTheme.colorScheme.primary
    Box(
        Modifier.fillMaxSize()
            .background(Color.Black.copy(alpha = .64f))
            .testTag("voice-recording-overlay"),
    ) {
        Column(
            Modifier.align(Alignment.BottomCenter)
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(bottom = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                Modifier.width(188.dp)
                    .height(82.dp)
                    .clip(ContinuousShape(24.dp))
                    .background(bubble),
                contentAlignment = Alignment.Center,
            ) {
                Canvas(Modifier.width(128.dp).height(34.dp)) {
                    val gap = size.width / levels.size
                    levels.forEachIndexed { i, level ->
                        val half = size.height * level / 2
                        drawLine(
                            Color.White.copy(alpha = .85f),
                            Offset(gap * (i + .5f), center.y - half),
                            Offset(gap * (i + .5f), center.y + half),
                            2.dp.toPx(),
                            StrokeCap.Round,
                        )
                    }
                }
            }
            Text(
                when (target) {
                    VoiceRelease.Send -> "上滑取消 · 向右上滑转文字"
                    VoiceRelease.Cancel -> "松开 取消"
                    VoiceRelease.Transcribe -> "松开 转文字"
                },
                Modifier.padding(top = 14.dp, bottom = 70.dp),
                color = Color.White,
                style = PrismTypography.callout,
            )
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 28.dp),
                horizontalArrangement = Arrangement.spacedBy(24.dp),
            ) {
                listOf(VoiceRelease.Cancel to "取消", VoiceRelease.Transcribe to "转文字").forEach {
                    (action, title) ->
                    Box(
                        Modifier.weight(1f)
                            .height(64.dp)
                            .clip(ContinuousShape(30.dp))
                            .background(
                                if (target == action) bubble else Color.White.copy(alpha = .18f),
                            )
                            .clickable { state.finish(action) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(title, color = Color.White, style = PrismTypography.body)
                    }
                }
            }
            Text(
                "松开 发送",
                Modifier.padding(top = 34.dp)
                    .clickable { state.finish(VoiceRelease.Send) }
                    .padding(16.dp),
                color = Color.White,
                style = PrismTypography.headline,
            )
        }
    }
}
