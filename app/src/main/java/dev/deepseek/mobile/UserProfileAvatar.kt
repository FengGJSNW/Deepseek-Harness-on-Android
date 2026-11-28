package dev.deepseek.mobile

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage

@Composable
internal fun UserProfileAvatar(size: Dp, modifier: Modifier = Modifier) {
    val photo = SettingsPreferences.avatar
    val label = settingText("我的头像", "My profile photo")
    var failed by remember(photo) { mutableStateOf(false) }
    Box(
        Modifier.size(size)
            .clip(CircleShape)
            .then(modifier)
            .background(WhaleBlue.copy(alpha = .12f))
            .testTag("user-profile-avatar")
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        if (photo.isNotBlank() && !failed) {
            AsyncImage(
                model = photo,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
                onError = { failed = true },
            )
        } else {
            Text(
                SettingsPreferences.name.take(1).ifBlank { settingText("我", "Me") },
                color = WhaleBlue,
                style =
                    if (size >= 64.dp) PrismTypography.pageTitle
                    else
                        MaterialTheme.typography.titleMedium.copy(
                            fontSize = minOf(18f, size.value * .45f).sp,
                        ),
            )
        }
    }
}
