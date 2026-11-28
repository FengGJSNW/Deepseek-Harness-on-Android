package dev.deepseek.mobile

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalUriHandler
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlinx.coroutines.*
import org.json.JSONArray

internal const val DshaRepository = "https://github.com/FengGJSNW/Deepseek-Harness-on-Android"
internal const val DshaReleaseApi =
    "https://api.github.com/repos/FengGJSNW/Deepseek-Harness-on-Android/releases?per_page=100"

internal data class ReleaseVersion(val numbers: List<Int>, val preview: String?) :
    Comparable<ReleaseVersion> {
    override fun compareTo(other: ReleaseVersion): Int {
        for (i in 0 until maxOf(numbers.size, other.numbers.size)) {
            val delta = (numbers.getOrNull(i) ?: 0).compareTo(other.numbers.getOrNull(i) ?: 0)
            if (delta != 0) return delta
        }
        if (preview == other.preview) return 0
        if (preview == null) return 1
        if (other.preview == null) return -1
        val left = preview.split('.')
        val right = other.preview.split('.')
        for (i in 0 until maxOf(left.size, right.size)) {
            val a = left.getOrNull(i) ?: return -1
            val b = right.getOrNull(i) ?: return 1
            val an = a.toLongOrNull()
            val bn = b.toLongOrNull()
            val c =
                when {
                    an != null && bn != null -> an.compareTo(bn)
                    an != null -> -1
                    bn != null -> 1
                    else -> a.compareTo(b)
                }
            if (c != 0) return c
        }
        return 0
    }

    companion object {
        fun parse(raw: String): ReleaseVersion? {
            val m =
                Regex("^[vV]?(\\d+(?:\\.\\d+){1,5})(?:-([0-9A-Za-z.-]+))?(?:\\+[0-9A-Za-z.-]+)?$")
                    .matchEntire(raw.trim()) ?: return null
            val numbers = m.groupValues[1].split('.').map { it.toIntOrNull() ?: return null }
            return ReleaseVersion(numbers, m.groupValues[2].ifBlank { null })
        }
    }
}

internal fun newerRelease(raw: String, current: String): String? {
    val installed = requireNotNull(ReleaseVersion.parse(current))
    val releases = JSONArray(raw).completionObjects()
    val latest =
        releases
            .asSequence()
            .filter { !it.optBoolean("draft") && !it.optBoolean("prerelease") }
            .mapNotNull { item ->
                ReleaseVersion.parse(item.optString("tag_name"))?.let {
                    it to item.getString("tag_name")
                }
            }
            .filter { it.first > installed }
            .maxByOrNull { it.first } ?: return null
    return DshaRepository +
        "/releases/tag/" +
        URLEncoder.encode(latest.second, "UTF-8").replace("+", "%20")
}

@Composable
internal fun ReleaseUpdateRow() {
    val scope = rememberCoroutineScope()
    val uri = LocalUriHandler.current
    var status by remember { mutableStateOf("检查中…") }
    var release by remember { mutableStateOf<String?>(null) }
    var checking by remember { mutableStateOf(false) }
    suspend fun check() {
        if (checking) return
        checking = true
        status = "检查中…"
        try {
            release =
                withContext(Dispatchers.IO) {
                    val conn = URL(DshaReleaseApi).openConnection() as HttpURLConnection
                    try {
                        conn.connectTimeout = 8000
                        conn.readTimeout = 8000
                        conn.setRequestProperty("Accept", "application/vnd.github+json")
                        conn.setRequestProperty("User-Agent", "DSHA/${BuildConfig.VERSION_NAME}")
                        require(conn.responseCode == 200)
                        val raw =
                            conn.inputStream.use {
                                it.readApiBytes(2 * 1024 * 1024).toString(Charsets.UTF_8)
                            }
                        newerRelease(raw, BuildConfig.VERSION_NAME)
                    } finally {
                        conn.disconnect()
                    }
                }
            status = if (release == null) "最新版本" else "有更新"
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            release = null
            status = "检测失败"
        } finally {
            checking = false
        }
    }
    LaunchedEffect(Unit) { check() }
    DshaInteractiveRow(
        AppIcons.Download,
        "检查更新",
        "",
        trailing = {
            Text(
                status,
                style = PrismTypography.callout,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
    ) {
        val link = release
        if (link != null) uri.openUri(link) else if (!checking) scope.launch { check() }
    }
}
