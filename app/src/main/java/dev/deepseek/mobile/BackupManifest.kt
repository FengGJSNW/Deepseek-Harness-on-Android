package dev.deepseek.mobile

import java.io.File
import org.json.JSONArray
import org.json.JSONObject

internal data class BackupArchiveScope(val id: String, val roots: List<String>)

internal data class BackupArchiveEntry(
    val path: String,
    val size: Long,
    val sha256: String,
    val ownerExecutable: Boolean? = null,
)

internal data class BackupArchiveMetadata(
    val createdAt: Long,
    val appVersion: String,
    val appVersionCode: Int,
    val scopes: List<BackupArchiveScope>,
)

internal data class BackupManifest(
    val version: Int,
    val createdAt: Long,
    val appVersion: String,
    val appVersionCode: Int,
    val scopes: List<BackupArchiveScope>,
    val files: List<BackupArchiveEntry>,
) {
    val totalBytes: Long
        get() = files.sumOf { it.size }

    internal fun encoded(): ByteArray =
        JSONObject()
            .put("format", FORMAT)
            .put("version", version)
            .put("createdAt", createdAt)
            .put("appVersion", appVersion)
            .put("appVersionCode", appVersionCode)
            .put(
                "scopes",
                JSONArray().apply {
                    scopes.forEach { scope ->
                        put(JSONObject().put("id", scope.id).put("roots", JSONArray(scope.roots)))
                    }
                },
            )
            .put(
                "files",
                JSONArray().apply {
                    files.forEach { file ->
                        put(
                            JSONObject()
                                .put("path", file.path)
                                .put("size", file.size)
                                .put("sha256", file.sha256)
                                .apply { file.ownerExecutable?.let { put("ownerExecutable", it) } },
                        )
                    }
                },
            )
            .toString()
            .toByteArray(Charsets.UTF_8)

    companion object {
        const val FILE_NAME = "dsha-backup.json"
        const val FORMAT = "dsha-local-backup"
        const val CURRENT_VERSION = 2

        internal fun decode(bytes: ByteArray, maxEntries: Int): BackupManifest {
            val text =
                Charsets.UTF_8.newDecoder()
                    .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                    .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
                    .decode(java.nio.ByteBuffer.wrap(bytes))
                    .toString()
            val value = JSONObject(text)
            require(value.strictString("format") == FORMAT) { "不是 DSHA 本机备份" }
            val version = value.strictLong("version")
            require(version == CURRENT_VERSION.toLong()) { "不支持此备份格式版本" }
            val scopes = value.getJSONArray("scopes")
            require(scopes.length() in 1..3) { "备份范围无效" }
            val files = value.getJSONArray("files")
            require(files.length() <= maxEntries) { "备份文件数量超出限制" }
            val appVersion = value.strictString("appVersion")
            require(appVersion.length <= 80) { "备份应用版本无效" }
            val code = value.strictLong("appVersionCode")
            require(code <= Int.MAX_VALUE) { "备份应用版本无效" }
            return BackupManifest(
                version.toInt(),
                value.strictLong("createdAt"),
                appVersion,
                code.toInt(),
                (0 until scopes.length()).map { index ->
                    val scope = scopes.getJSONObject(index)
                    val roots = scope.getJSONArray("roots")
                    require(roots.length() in 1..32) { "备份范围根路径无效" }
                    BackupArchiveScope(
                        scope.strictString("id"),
                        (0 until roots.length()).map { root ->
                            (roots.get(root) as? String) ?: error("备份范围根路径格式无效")
                        },
                    )
                },
                (0 until files.length()).map { index ->
                    val file = files.getJSONObject(index)
                    val sha = file.strictString("sha256")
                    require(sha.matches(Regex("[a-f0-9]{64}"))) { "备份摘要格式无效" }
                    val path = file.strictString("path")
                    val executable =
                        if (file.has("ownerExecutable")) {
                            require(BackupWorkspaceMode.accepts(path)) { "执行位元数据超出用户工作区范围" }
                            file.get("ownerExecutable") as? Boolean ?: error("执行位元数据必须为布尔值")
                        } else null
                    BackupArchiveEntry(path, file.strictLong("size"), sha, executable)
                },
            )
        }

        private fun JSONObject.strictString(name: String): String =
            (get(name) as? String) ?: error("备份清单字段格式无效：$name")

        private fun JSONObject.strictLong(name: String): Long {
            val raw = get(name)
            require(raw is Number && raw.toString().matches(Regex("0|[1-9][0-9]*"))) {
                "备份清单数字格式无效：$name"
            }
            return raw.toString().toLongOrNull() ?: error("备份清单数字超出范围")
        }
    }
}

/** Exactly one immutable staged source must be supplied. Live databases are never sources here. */
internal data class BackupArchiveSource(
    val path: String,
    val file: File? = null,
    val bytes: ByteArray? = null,
)

internal data class BackupArchiveLimits(
    val archiveBytes: Long = 2L * 1024 * 1024 * 1024,
    val totalBytes: Long = 4L * 1024 * 1024 * 1024,
    val fileBytes: Long = 1024L * 1024 * 1024,
    val maxEntries: Int = 50_000,
    val manifestBytes: Long = 8L * 1024 * 1024,
    val keyJsonBytes: Long = 32L * 1024 * 1024,
)

internal data class BackupArchivePreview(
    val manifest: BackupManifest,
    val staging: File,
    val legacy: Boolean,
    val archiveSha256: String,
)
