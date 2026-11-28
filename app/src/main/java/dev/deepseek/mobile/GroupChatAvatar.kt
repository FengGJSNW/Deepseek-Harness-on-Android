package dev.deepseek.mobile

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

@Composable
internal fun GroupChatAvatar(
    c: RoleChatClient,
    members: List<String>,
    image: String,
    name: String,
    size: Dp = 40.dp,
) {
    if (image.isNotBlank()) {
        RoleAvatar("group", name, image, size = size)
        return
    }
    val accounts = (members + "user").distinct().take(9)
    val columns = if (accounts.size <= 1) 1 else if (accounts.size <= 4) 2 else 3
    val gap = size * .035f
    val tile = (size - gap * (columns + 1)) / columns
    Column(
        Modifier.size(size)
            .clip(ContinuousShape(size * .2f))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .testTag("group-avatar-mosaic"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(gap, Alignment.CenterVertically),
    ) {
        accounts.chunked(columns).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                row.forEach { id ->
                    if (id == "user") UserProfileAvatar(tile)
                    else
                        RoleAvatar(
                            id,
                            c.identity(id),
                            c.role(id)?.optString("avatar").orEmpty(),
                            size = tile,
                        )
                }
            }
        }
    }
}
