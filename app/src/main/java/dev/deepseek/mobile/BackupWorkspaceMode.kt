package dev.deepseek.mobile

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.attribute.PosixFileAttributeView
import java.nio.file.attribute.PosixFilePermission.OWNER_EXECUTE

/** Only the owner execute bit of existing user work trees is portable; never a general chmod. */
internal object BackupWorkspaceMode {
    fun accepts(path: String): Boolean =
        path.length in 1..1024 &&
            path.none { it < ' ' || it == '\u007f' || it == '\\' || it == ':' } &&
            path.split('/').none { it.isEmpty() || it == "." || it == ".." } &&
            (path.startsWith("workplace/") || path.startsWith("terminal/workplace/"))

    fun capture(path: String, file: File): Boolean? {
        if (!accepts(path)) return null
        return view(file).readAttributes().permissions().contains(OWNER_EXECUTE)
    }

    fun apply(path: String, file: File, ownerExecutable: Boolean?) {
        if (ownerExecutable == null) return // v1/v2 without this optional field retain defaults.
        require(accepts(path)) { "执行位元数据超出用户工作区范围" }
        val attributes = view(file)
        val permissions = attributes.readAttributes().permissions().toMutableSet()
        if (ownerExecutable) permissions.add(OWNER_EXECUTE) else permissions.remove(OWNER_EXECUTE)
        // Read/write and group/other bits come from the newly created destination, not the ZIP.
        attributes.setPermissions(permissions)
        check(capture(path, file) == ownerExecutable) { "无法恢复工作区文件的执行位" }
    }

    private fun view(file: File): PosixFileAttributeView {
        require(
            file.canonicalFile == file.absoluteFile &&
                Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS),
        ) {
            "执行位只适用于普通工作区文件"
        }
        return Files.getFileAttributeView(
            file.toPath(),
            PosixFileAttributeView::class.java,
            NOFOLLOW_LINKS,
        ) ?: throw IOException("当前文件系统不支持保存或恢复工作区执行位，备份操作未完成")
    }
}
