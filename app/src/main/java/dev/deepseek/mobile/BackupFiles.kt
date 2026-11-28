package dev.deepseek.mobile

import android.content.Context
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.security.MessageDigest
import java.util.UUID

/** Short-lived private copies only; never indexes or deletes user-selected source files. */
internal object BackupFiles {
    fun staging(context: Context): File {
        val base = File(context.cacheDir.canonicalFile, "backup-staging")
        require(base.canonicalFile == base.absoluteFile && !Files.isSymbolicLink(base.toPath()))
        check(base.isDirectory || base.mkdirs()) { "无法创建备份暂存目录" }
        return File(base, UUID.randomUUID().toString()).also {
            check(it.mkdir()) { "无法创建备份暂存目录" }
        }
    }

    fun discard(context: Context, directory: File, part: String? = null) {
        val base = File(context.cacheDir.canonicalFile, "backup-staging")
        require(directory.parentFile == base && directory.name.matches(Regex("[a-f0-9-]{36}")))
        require(directory.canonicalFile == directory.absoluteFile)
        if (part == null) remove(directory)
        else {
            require(part in setOf("preview", "confirmed"))
            val child = File(directory, part)
            require(child.canonicalFile == child.absoluteFile)
            remove(child)
        }
    }

    /** Only at process startup before a picker/export can exist. Do not touch other cache data. */
    fun cleanupAbandoned(context: Context) {
        val base = File(context.cacheDir.canonicalFile, "backup-staging")
        if (!Files.exists(base.toPath(), NOFOLLOW_LINKS)) return
        require(
            base.isDirectory &&
                base.canonicalFile == base.absoluteFile &&
                !Files.isSymbolicLink(base.toPath()),
        )
        Files.newDirectoryStream(base.toPath()).use { entries ->
            for (entry in entries) {
                val directory = entry.toFile()
                require(directory.name.matches(Regex("[a-f0-9-]{36}"))) { "备份暂存目录包含未知条目" }
                discard(context, directory)
            }
        }
        if (base.list()?.isEmpty() == true) check(base.delete())
    }

    private fun remove(file: File) {
        if (!Files.exists(file.toPath(), NOFOLLOW_LINKS)) return
        if (Files.isDirectory(file.toPath(), NOFOLLOW_LINKS)) {
            require(!Files.isSymbolicLink(file.toPath()))
            for (child in requireNotNull(file.listFiles())) remove(child)
        }
        check(file.delete()) { "无法清理私有备份暂存文件" }
    }

    fun files(root: File, checkCancelled: () -> Unit = {}): List<File> {
        if (!Files.exists(root.toPath(), NOFOLLOW_LINKS)) return emptyList()
        val result = ArrayList<File>()
        var visited = 0
        fun visit(file: File, depth: Int) {
            checkCancelled()
            require(++visited <= BackupArchiveLimits().maxEntries * 3 && depth <= 64) {
                "备份目录过多或层级过深"
            }
            require(
                file.canonicalFile == file.absoluteFile && !Files.isSymbolicLink(file.toPath()),
            ) {
                "备份内容不能包含符号链接"
            }
            when {
                file.isDirectory -> {
                    val children = ArrayList<File>()
                    Files.newDirectoryStream(file.toPath()).use { stream ->
                        for (child in stream) {
                            checkCancelled()
                            require(children.size < BackupArchiveLimits().maxEntries) { "备份目录条目过多" }
                            children += child.toFile()
                        }
                    }
                    children.sortedBy { it.name }.forEach { visit(it, depth + 1) }
                }
                file.isFile -> {
                    require(result.size < BackupArchiveLimits().maxEntries) { "备份文件数量超出限制" }
                    result += file
                }
                else -> error("备份内容包含特殊文件")
            }
        }
        visit(root, 0)
        return result
    }

    fun copy(
        input: InputStream,
        output: OutputStream?,
        limit: Long,
        checkCancelled: () -> Unit = {},
    ): Pair<Long, String> {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(32 * 1024)
        var total = 0L
        while (true) {
            checkCancelled()
            val count = input.read(buffer)
            if (count < 0) break
            require(count.toLong() <= limit - total) { "备份文件大小超出限制" }
            total += count
            output?.write(buffer, 0, count)
            digest.update(buffer, 0, count)
        }
        return total to digest.digest().joinToString("") { "%02x".format(it) }
    }

    fun copy(
        source: File,
        target: File,
        limit: Long,
        checkCancelled: () -> Unit = {},
    ): Pair<Long, String> {
        require(source.isFile && source.canonicalFile == source.absoluteFile)
        check(target.parentFile!!.isDirectory || target.parentFile!!.mkdirs())
        require(target.canonicalFile == target.absoluteFile && !target.exists())
        return Files.newInputStream(source.toPath(), NOFOLLOW_LINKS).use { input ->
            target.outputStream().use { output -> copy(input, output, limit, checkCancelled) }
        }
    }
}
