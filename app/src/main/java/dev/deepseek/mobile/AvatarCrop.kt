package dev.deepseek.mobile

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import java.io.File
import kotlin.math.*
import kotlinx.coroutines.*

internal data class AvatarCropRect(val left: Int, val top: Int, val side: Int)

internal fun avatarCropRect(
    width: Int,
    height: Int,
    viewport: Float,
    zoom: Float,
    pan: Offset,
): AvatarCropRect {
    require(width > 0 && height > 0 && viewport > 0)
    val scale = max(viewport / width, viewport / height) * zoom.coerceIn(1f, 4f)
    val side = (viewport / scale).roundToInt().coerceIn(1, min(width, height))
    val left = ((width - side) / 2f - pan.x / scale).roundToInt().coerceIn(0, width - side)
    val top = ((height - side) / 2f - pan.y / scale).roundToInt().coerceIn(0, height - side)
    return AvatarCropRect(left, top, side)
}

@Composable
internal fun rememberAvatarPicker(done: (Uri) -> Unit): () -> Unit {
    var source by remember { mutableStateOf<Uri?>(null) }
    val currentDone by rememberUpdatedState(done)
    val picker = rememberLauncherForActivityResult(AvatarPhotoPicker) { source = it }
    source?.let { uri ->
        AvatarCropPage(uri, { source = null }) { cropped ->
            source = null
            currentDone(cropped)
        }
    }
    return {
        picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
    }
}

@Composable
private fun AvatarCropPage(source: Uri, close: () -> Unit, save: (Uri) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var bitmap by remember(source) { mutableStateOf<Bitmap?>(null) }
    var error by remember(source) { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    var viewport by remember { mutableFloatStateOf(1f) }
    var zoom by remember(source) { mutableFloatStateOf(1f) }
    var pan by remember(source) { mutableStateOf(Offset.Zero) }
    LaunchedEffect(source) {
        try {
            bitmap =
                withContext(Dispatchers.IO) {
                    ImageDecoder.decodeBitmap(
                        ImageDecoder.createSource(context.contentResolver, source),
                    ) { decoder, info, _ ->
                        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                        val sample = max(info.size.width, info.size.height) / 2048f
                        if (sample > 1f)
                            decoder.setTargetSize(
                                (info.size.width / sample).roundToInt(),
                                (info.size.height / sample).roundToInt(),
                            )
                    }
                }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            error = "无法读取图片，请重新选择。"
        }
    }
    Dialog(
        onDismissRequest = { if (!saving) close() },
        properties =
            DialogProperties(
                usePlatformDefaultWidth = false,
                decorFitsSystemWindows = false,
            ),
    ) {
        Column(
            Modifier.fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
                .statusBarsPadding()
                .navigationBarsPadding()
                .testTag("avatar-crop-page"),
        ) {
            Row(
                Modifier.fillMaxWidth().padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                DshaIconButton("取消裁剪", { if (!saving) close() }) { Icon(AppIcons.ArrowBack, null) }
                Text(
                    "裁剪头像",
                    Modifier.weight(1f).padding(start = 12.dp),
                    style = PrismTypography.headline,
                )
                DshaTextButton(
                    onClick = {
                        val image = bitmap ?: return@DshaTextButton
                        if (saving) return@DshaTextButton
                        saving = true
                        val rect = avatarCropRect(image.width, image.height, viewport, zoom, pan)
                        scope.launch {
                            var file: File? = null
                            try {
                                val result =
                                    withContext(Dispatchers.IO) {
                                        val dir =
                                            File(context.filesDir, "avatar-crops").apply {
                                                mkdirs()
                                            }
                                        val output = File.createTempFile("avatar-", ".png", dir)
                                        file = output
                                        val crop =
                                            Bitmap.createBitmap(
                                                image,
                                                rect.left,
                                                rect.top,
                                                rect.side,
                                                rect.side,
                                            )
                                        val scaled = Bitmap.createScaledBitmap(crop, 512, 512, true)
                                        output.outputStream().use {
                                            require(
                                                scaled.compress(Bitmap.CompressFormat.PNG, 100, it),
                                            )
                                        }
                                        if (scaled !== image) scaled.recycle()
                                        if (crop !== image && crop !== scaled) crop.recycle()
                                        Uri.fromFile(output)
                                    }
                                save(result)
                            } catch (e: CancellationException) {
                                file?.delete()
                                throw e
                            } catch (_: Exception) {
                                file?.delete()
                                error = "保存失败，请重试。"
                            } finally {
                                saving = false
                            }
                        }
                    },
                    enabled = bitmap != null && !saving,
                ) {
                    DshaButtonLabel(if (saving) "保存中…" else "完成")
                }
            }
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                val image = bitmap
                if (image != null) {
                    val pixels = remember(image) { image.asImageBitmap() }
                    Canvas(
                        Modifier.fillMaxWidth()
                            .padding(horizontal = 24.dp)
                            .aspectRatio(1f)
                            .onSizeChanged { viewport = it.width.toFloat().coerceAtLeast(1f) }
                            .pointerInput(image) {
                                detectTransformGestures { center, delta, factor, _ ->
                                    val next = (zoom * factor).coerceIn(1f, 4f)
                                    val focus = center - Offset(size.width / 2f, size.height / 2f)
                                    val moved = (pan - focus) * (next / zoom) + focus + delta
                                    val scale =
                                        max(viewport / image.width, viewport / image.height) * next
                                    val x = max(0f, (image.width * scale - viewport) / 2f)
                                    val y = max(0f, (image.height * scale - viewport) / 2f)
                                    pan = Offset(moved.x.coerceIn(-x, x), moved.y.coerceIn(-y, y))
                                    zoom = next
                                }
                            }
                            .testTag("avatar-crop-image"),
                    ) {
                        val rect = avatarCropRect(image.width, image.height, size.width, zoom, pan)
                        drawImage(
                            pixels,
                            srcOffset = IntOffset(rect.left, rect.top),
                            srcSize = IntSize(rect.side, rect.side),
                            dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()),
                        )
                        val shade =
                            Path().apply {
                                fillType = PathFillType.EvenOdd
                                addRect(androidx.compose.ui.geometry.Rect(Offset.Zero, size))
                                addOval(androidx.compose.ui.geometry.Rect(Offset.Zero, size))
                            }
                        drawPath(shade, Color.Black.copy(alpha = .5f))
                        drawCircle(
                            Color.White.copy(alpha = .8f),
                            size.minDimension / 2f - 1.dp.toPx(),
                            style = androidx.compose.ui.graphics.drawscope.Stroke(1.dp.toPx()),
                        )
                    }
                } else Text(error.ifBlank { "正在读取图片…" })
            }
            Text(
                error.ifBlank { "双指缩放，拖动调整位置" },
                Modifier.align(Alignment.CenterHorizontally).padding(24.dp),
                style = PrismTypography.callout,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
