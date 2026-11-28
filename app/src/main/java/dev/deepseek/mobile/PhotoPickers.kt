package dev.deepseek.mobile

import android.content.Context
import android.content.Intent
import android.provider.MediaStore
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts

/** Prefer the system photo picker; older ROMs can use their gallery without storage permission. */
internal object StickerPhotoPicker : ActivityResultContracts.PickMultipleVisualMedia(200) {
    override fun createIntent(context: Context, input: PickVisualMediaRequest): Intent =
        galleryPickerFallback(context, super.createIntent(context, input), multiple = true)
}

internal fun galleryPickerFallback(context: Context, original: Intent, multiple: Boolean): Intent {
    if (original.action != Intent.ACTION_OPEN_DOCUMENT) return original
    val gallery =
        Intent(Intent.ACTION_PICK)
            .setDataAndType(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "image/*")
            .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, multiple)
    // A ROM without a gallery must still have a usable SAF fallback, not ActivityNotFoundException.
    return if (gallery.resolveActivity(context.packageManager) != null) gallery else original
}
