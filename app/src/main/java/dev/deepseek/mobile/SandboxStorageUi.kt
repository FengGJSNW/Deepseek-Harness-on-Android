package dev.deepseek.mobile

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import dev.deepseek.mobile.runtime.*
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.util.UUID
import kotlinx.coroutines.*

internal data class SandboxImageUsage(
    val origin: Pair<String, Boolean>?,
    val zipBytes: Long?,
    val privateBytes: Long,
)

internal class SandboxStorageCache(private val context: Context) {
    private val images = SandboxUsageCache<SandboxImageUsage>()
    private val instances = SandboxUsageCache<Long>()
    val instanceRevision = instances.revision
    private var instanceStates = emptyMap<String, Pair<Long, Boolean>>()
    private var imageRevision: Int? = null

    fun refreshInstance(id: String) = instances.invalidate(id)

    /** Metadata only: operations invalidate cached sizes, but never start a disk scan. */
    fun updateInstances(records: List<SandboxRecord>, busy: Set<String>, importedRevision: Int) {
        val current =
            records
                .filterNot { it.deleting }
                .associate {
                    it.id to (it.createdAt to (it.id in busy))
                }
        instances.retainKeys(current.keys)
        val imported = imageRevision != null && imageRevision != importedRevision
        current.forEach { (id, state) ->
            if (imported || instanceStates[id]?.let { it != state } == true) {
                instances.invalidate(id)
            }
        }
        instanceStates = current
        imageRevision = importedRevision
    }

    fun instanceRequest(
        record: SandboxRecord,
        info: RuntimeInfo?,
    ): SandboxUsageCache.Request<Long> =
        instances.request(
            record.id,
            "${record.createdAt}:${info?.savedAt}:${info?.generation}:${info?.phase}",
        )

    suspend fun image(store: RuntimeImages, kind: String, revision: String): SandboxImageUsage =
        images.get("$kind:$revision") {
            withContext(Dispatchers.IO) {
                val origin = store.importSource(kind)
                val uri =
                    context
                        .getSharedPreferences("runtime-zip-sources", Context.MODE_PRIVATE)
                        .getString(kind, null)
                        ?.let(Uri::parse)
                val zipBytes =
                    if (uri == null) null
                    else
                        try {
                            context.contentResolver
                                .query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)
                                ?.use { cursor ->
                                    val index = cursor.getColumnIndex(OpenableColumns.SIZE)
                                    if (index >= 0 && cursor.moveToFirst() && !cursor.isNull(index))
                                        cursor.getLong(index).takeIf { it >= 0 }
                                    else null
                                }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            null
                        }
                val directory = RuntimeArtifacts.directory(context).canonicalFile
                val bytes =
                    store.catalog
                        .first { it.kind == kind }
                        .files
                        .distinctBy { it.name }
                        .sumOf { spec ->
                            currentCoroutineContext().ensureActive()
                            val file = File(directory, spec.name).canonicalFile
                            check(file.parentFile == directory)
                            if (file.isFile) file.length() else 0L
                        }
                SandboxImageUsage(origin, zipBytes, bytes)
            }
        }

    suspend fun instance(record: SandboxRecord, request: SandboxUsageCache.Request<Long>): Long =
        instances.get(request) {
            check(request.key == record.id)
            withContext(Dispatchers.IO) {
                UUID.fromString(record.id)
                val root = File(context.filesDir, "runtimes/instances/sandbox").canonicalFile
                val folder = File(root, record.id).canonicalFile
                check(folder.parentFile == root)
                if (!folder.exists()) return@withContext 0L
                var bytes = 0L
                var visited = 0
                // Do not follow workspace links into user files or independent disks.
                Files.walk(folder.toPath()).use { paths ->
                    val iterator = paths.iterator()
                    while (iterator.hasNext()) {
                        currentCoroutineContext().ensureActive()
                        check(++visited <= 20_000) { "文件较多，暂不统计；稍后可刷新" }
                        val path = iterator.next()
                        if (Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))
                            bytes = Math.addExact(bytes, Files.size(path))
                    }
                }
                bytes
            }
        }
}

internal data class SandboxInstanceUsage(
    val bytes: Long? = null,
    val loading: Boolean = false,
    val error: String = "",
) {
    val label: String
        get() =
            if (loading) "读取中…" else bytes?.let(::sandboxDiskUsedLabel) ?: error.ifEmpty { "暂不可用" }
}

/** Both pages subscribe to the same invalidation and reuse the same per-instance request. */
@Composable
internal fun rememberSandboxInstanceUsage(
    cache: SandboxStorageCache,
    record: SandboxRecord,
    info: RuntimeInfo?,
    busy: Boolean,
): State<SandboxInstanceUsage> {
    val revision by cache.instanceRevision.collectAsState()
    val request =
        remember(
            cache,
            record.id,
            record.createdAt,
            info?.savedAt,
            info?.generation,
            info?.phase,
            revision,
        ) {
            cache.instanceRequest(record, info)
        }
    // A refresh of another instance returns the same request and leaves this producer running.
    // A new request resets the displayed value immediately, including during instance switches.
    return key(request, busy, record.deleting) {
        produceState(SandboxInstanceUsage(loading = !busy && !record.deleting)) {
            if (!busy && !record.deleting) {
                try {
                    value = SandboxInstanceUsage(bytes = cache.instance(record, request))
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    value = SandboxInstanceUsage(error = failure.message ?: "读取失败，请刷新重试")
                }
            }
        }
    }
}

@Composable
internal fun SandboxInstanceStorage(
    cache: SandboxStorageCache,
    record: SandboxRecord,
    info: RuntimeInfo?,
    busy: Boolean,
) {
    val usage by rememberSandboxInstanceUsage(cache, record, info, busy)
    DshaCard {
        Text("存储占用", style = PrismTypography.headline)
        Info(
            "实例私有文件",
            when {
                record.deleting -> "删除中…"
                busy -> "准备完成后读取"
                else -> usage.label
            },
        )
        Text(
            "包含实例检查点和私有磁盘文件，按文件逻辑大小统计；不包含运行内存、共用镜像和独立数据磁盘。独立磁盘在「磁盘」页查看。",
            color = WhaleMuted,
            style = PrismTypography.caption,
        )
        DshaTonalButton(
            onClick = { cache.refreshInstance(record.id) },
            enabled = !busy && !record.deleting && !usage.loading,
        ) {
            DshaButtonLabel("刷新占用")
        }
    }
}
