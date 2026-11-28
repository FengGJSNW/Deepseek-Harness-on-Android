package dev.deepseek.mobile

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.text.DateFormat
import java.util.Date
import java.util.Locale

internal enum class LibraryKind(val title: String, val english: String) {
    ALL("全部", "All"),
    DOCUMENT("文档", "Documents"),
    SLIDES("演示", "Slides"),
    SHEETS("表格", "Sheets"),
    IMAGE("图像", "Images"),
    WEB("网页", "Web"),
    OTHER("其他", "Other"),
}

internal fun libraryKind(name: String, mime: String): LibraryKind {
    val extension = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
    val type = mime.substringBefore(';').trim().lowercase(Locale.ROOT)
    return when {
        type.startsWith("image/") ||
            extension in setOf("png", "jpg", "jpeg", "webp", "gif", "svg", "avif", "heic") ->
            LibraryKind.IMAGE
        extension in setOf("ppt", "pptx", "odp") ||
            type.contains("presentation") ||
            type.contains("powerpoint") -> LibraryKind.SLIDES
        extension in setOf("xls", "xlsx", "csv", "tsv", "ods") ||
            type.contains("spreadsheet") ||
            type.contains("excel") -> LibraryKind.SHEETS
        extension in setOf("html", "htm") || type in setOf("text/html", "application/xhtml+xml") ->
            LibraryKind.WEB
        extension in setOf("pdf", "doc", "docx", "txt", "md", "rtf", "odt") ||
            type.startsWith("text/") ||
            type.contains("pdf") ||
            type.contains("word") -> LibraryKind.DOCUMENT
        else -> LibraryKind.OTHER
    }
}

internal fun libraryIcon(kind: LibraryKind) =
    when (kind) {
        LibraryKind.ALL -> AppIcons.WorkspaceTabs
        LibraryKind.DOCUMENT -> AppIcons.Description
        LibraryKind.SLIDES -> AppIcons.RemoteComputer
        LibraryKind.SHEETS -> AppIcons.PersonalData
        LibraryKind.IMAGE -> AppIcons.Image
        LibraryKind.WEB -> AppIcons.Browser
        LibraryKind.OTHER -> AppIcons.FolderOpen
    }

@Composable
internal fun LibraryTypeSelector(selected: LibraryKind, choose: (LibraryKind) -> Unit) {
    // Six icon tabs, like the supplied layout. Other formats remain visible under All.
    val options =
        LibraryKind.entries
            .filter { it != LibraryKind.OTHER }
            .map { it to settingText(it.title, it.english) }
    PrismSlidingSegments(
        options,
        selected,
        choose,
        Modifier.fillMaxWidth().testTag("library-types"),
        optionTag = { "library-type-${it.name}" },
        icon = ::libraryIcon,
        iconOnly = true,
    )
}

@Composable
internal fun LibraryFileCard(file: ConversationFileItem, listView: Boolean, detail: () -> Unit) {
    val kind = remember(file.name, file.mime) { libraryKind(file.name, file.mime) }
    DshaCard(
        modifier =
            Modifier.clip(ContinuousShape(DshaSurface.corner))
                .clickable(role = Role.Button, onClick = detail)
                .testTag("conversation-file-${file.key}"),
        padding = PaddingValues(0.dp),
        spacing = 0.dp,
    ) {
        @Composable
        fun information(modifier: Modifier) {
            Column(modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(
                    file.name,
                    style = PrismTypography.callout,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Box(
                        Modifier.size(5.dp)
                            .background(WhaleMuted.copy(alpha = .55f), ContinuousShape(2.dp)),
                    )
                    Text(
                        settingText(kind.title, kind.english),
                        color = WhaleMuted,
                        style = PrismTypography.caption,
                    )
                }
            }
        }
        if (listView)
            Row(verticalAlignment = Alignment.CenterVertically) {
                LibraryFilePreview(file, Modifier.width(92.dp).height(80.dp))
                information(Modifier.weight(1f))
            }
        else {
            LibraryFilePreview(file, Modifier.fillMaxWidth().aspectRatio(1.18f))
            information(Modifier.fillMaxWidth())
        }
    }
}

@Composable
internal fun LibraryFileDetail(
    file: ConversationFileItem,
    opening: Boolean,
    locating: Boolean,
    close: () -> Unit,
    open: () -> Unit,
    source: () -> Unit,
) {
    val kind = libraryKind(file.name, file.mime)
    val date =
        remember(file.updatedAt) {
            if (file.updatedAt > 0)
                DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
                    .format(Date(file.updatedAt))
            else settingText("未记录", "Not recorded")
        }
    WhaleSheet(settingText("资料详情", "Resource details"), file.name, close) {
        LibraryFilePreview(
            file,
            Modifier.fillMaxWidth().height(180.dp).clip(ContinuousShape(DshaSurface.corner)),
        )
        SettingsGroup {
            DshaInteractiveRow(
                libraryIcon(kind),
                settingText("类型", "Type"),
                settingText(kind.title, kind.english),
                rowClickable = false,
                trailing = {},
                onClick = {},
            )
            DshaInteractiveRow(
                AppIcons.Description,
                settingText("大小", "Size"),
                formatFileSize(file.size),
                rowClickable = false,
                trailing = {},
                onClick = {},
            )
            DshaInteractiveRow(
                AppIcons.PersonalData,
                settingText("添加时间", "Added"),
                date,
                rowClickable = false,
                trailing = {},
                onClick = {},
            )
            DshaInteractiveRow(
                AppIcons.Agents,
                settingText("来源", "Owner"),
                if (file.uploaded) settingText("你", "You") else "Agent",
                rowClickable = false,
                trailing = {},
                onClick = {},
            )
            DshaInteractiveRow(
                AppIcons.Chat,
                file.conversation,
                settingText("上传或生成此资料的会话", "Conversation that uploaded or generated this resource"),
                onClick = source,
            )
        }
        DshaActionRow {
            DshaTonalButton(open, enabled = !opening) {
                DshaButtonLabel(if (opening) "打开中" else "预览资料")
            }
            DshaButton(source, enabled = !locating) {
                DshaButtonLabel(if (locating) "定位中" else "打开来源会话")
            }
        }
    }
}

@Composable
internal fun LibraryCreateSheet(
    close: () -> Unit,
    upload: () -> Unit,
    create: (LibraryKind) -> Unit,
) {
    WhaleSheet(
        settingText("添加资料", "Add resources"),
        settingText(
            "上传已有文件，或在新的 Work 会话中描述创作需求。",
            "Upload a file, or describe a creation in a new Work conversation.",
        ),
        close,
    ) {
        SettingsGroup {
            SettingsLink(AppIcons.Paperclip, settingText("上传文件", "Upload files"), "", upload)
            listOf(
                    LibraryKind.DOCUMENT,
                    LibraryKind.SLIDES,
                    LibraryKind.SHEETS,
                    LibraryKind.IMAGE,
                    LibraryKind.WEB,
                )
                .forEach { kind ->
                    SettingsLink(
                        libraryIcon(kind),
                        settingText("新建${kind.title}", "New ${kind.english}"),
                        "",
                    ) {
                        create(kind)
                    }
                }
        }
    }
}
