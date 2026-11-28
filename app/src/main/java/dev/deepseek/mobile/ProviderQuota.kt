package dev.deepseek.mobile

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.math.BigDecimal
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URL
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject

internal data class ProviderQuotaSpec(val id: String, val endpoint: String, val label: String)

internal data class ProviderQuotaValue(val label: String, val value: String)

/**
 * Read-only, manually refreshed quota APIs. Credentials never follow configured proxies/redirects.
 */
internal object ProviderQuota {
    private const val MAX_RESPONSE_BYTES = 128 * 1024
    private const val FORMAT_ERROR = "提供商返回的额度格式无法识别"
    private val endpoints =
        listOf(
                ProviderQuotaSpec("deepseek", "https://api.deepseek.com/user/balance", "账户余额"),
                ProviderQuotaSpec("kimi-cn", "https://api.moonshot.cn/v1/users/me/balance", "账户余额"),
                ProviderQuotaSpec(
                    "kimi-global",
                    "https://api.moonshot.ai/v1/users/me/balance",
                    "账户余额",
                ),
                ProviderQuotaSpec("openrouter", "https://openrouter.ai/api/v1/key", "密钥额度"),
                ProviderQuotaSpec("tavily", "https://api.tavily.com/usage", "搜索额度"),
                ProviderQuotaSpec(
                    "firecrawl",
                    "https://api.firecrawl.dev/v2/team/credit-usage",
                    "团队额度",
                ),
            )
            .associateBy { it.id }

    // Explicitly exclude SiliconFlow: /user/info was retired on 2026-08-14.
    // Sources: api-docs.deepseek.com/api/get-user-balance; platform.kimi.{com,ai}/docs/api/balance;
    // openrouter.ai/docs/api/api-reference/api-keys/get-current-api-key;
    // docs.tavily.com/documentation/api-reference/endpoint/usage;
    // docs.firecrawl.dev/api-reference/endpoint/credit-usage.
    fun spec(
        provider: String,
        address: String,
        international: Boolean = false,
    ): ProviderQuotaSpec? {
        val normalized = provider.lowercase(Locale.ROOT)
        val defaultId =
            if (normalized == "kimi") {
                if (international) "kimi-global" else "kimi-cn"
            } else normalized
        val default = endpoints[defaultId] ?: return null
        val uri =
            try {
                URI(address.ifBlank { default.endpoint })
            } catch (_: Exception) {
                return null
            }
        if (
            !uri.scheme.equals("https", ignoreCase = true) ||
                uri.rawUserInfo != null ||
                uri.rawQuery != null ||
                uri.rawFragment != null ||
                uri.port !in setOf(-1, 443) ||
                uri.host == null ||
                uri.isOpaque
        )
            return null
        // Configured region takes precedence over the fallback regional flag.
        val id =
            when (normalized) {
                "kimi" ->
                    when (uri.host.lowercase(Locale.ROOT)) {
                        "api.moonshot.cn" -> "kimi-cn"
                        "api.moonshot.ai" -> "kimi-global"
                        else -> return null
                    }
                else -> defaultId
            }
        val candidate = endpoints.getValue(id)
        if (!uri.host.equals(URI(candidate.endpoint).host, ignoreCase = true)) return null
        // Never use a caller's path for the authenticated quota request.
        return candidate
    }

    fun parse(spec: ProviderQuotaSpec, json: JSONObject): List<ProviderQuotaValue> {
        requireKnown(spec)
        return try {
            when (spec.id) {
                "deepseek" -> deepSeek(json)
                "kimi-cn",
                "kimi-global" -> kimi(spec, json)
                "openrouter" -> openRouter(json)
                "tavily" -> tavily(json)
                "firecrawl" -> firecrawl(json)
                else -> error(FORMAT_ERROR)
            }.also { require(it.isNotEmpty()) }
        } catch (_: Exception) {
            throw ProviderQuotaFailure(FORMAT_ERROR)
        }
    }

    suspend fun fetch(spec: ProviderQuotaSpec, secret: String): List<ProviderQuotaValue> =
        fetchWithConnection(spec, secret) { url -> url.openConnection() as HttpURLConnection }

    // The factory is only a test seam; spec validation also protects direct calls to this overload.
    internal suspend fun fetchWithConnection(
        spec: ProviderQuotaSpec,
        secret: String,
        totalTimeoutMs: Long = 20_000,
        open: (URL) -> HttpURLConnection,
    ): List<ProviderQuotaValue> =
        try {
            withTimeout(totalTimeoutMs) {
                withContext(Dispatchers.IO) {
                    requireKnown(spec)
                    if (
                        secret.isBlank() ||
                            secret.length > 8192 ||
                            secret.any { it <= ' ' || it >= '\u007f' }
                    ) {
                        throw ProviderQuotaFailure("API Key 为空或格式无效")
                    }
                    suspendCancellableCoroutine { continuation ->
                        var connection: HttpURLConnection? = null
                        try {
                            val active = open(URL(spec.endpoint))
                            connection = active
                            active.requestMethod = "GET"
                            active.instanceFollowRedirects = false
                            active.connectTimeout = 10_000
                            active.readTimeout = 10_000
                            active.useCaches = false
                            active.setRequestProperty("Accept", "application/json")
                            active.setRequestProperty("Authorization", "Bearer $secret")
                            continuation.invokeOnCancellation {
                                runCatching { active.disconnect() }
                            }
                            if (!continuation.isActive) return@suspendCancellableCoroutine
                            val status = active.responseCode
                            if (status !in 200..299) throw ProviderQuotaFailure(httpError(status))
                            if (active.contentLengthLong > MAX_RESPONSE_BYTES) {
                                throw ProviderQuotaFailure("提供商返回的额度数据过大")
                            }
                            val bytes =
                                active.inputStream.use { input ->
                                    val output = ByteArrayOutputStream()
                                    val buffer = ByteArray(4096)
                                    while (true) {
                                        if (!continuation.isActive) throw CancellationException()
                                        val count = input.read(buffer)
                                        if (count < 0) break
                                        if (count > MAX_RESPONSE_BYTES - output.size()) {
                                            throw ProviderQuotaFailure("提供商返回的额度数据过大")
                                        }
                                        output.write(buffer, 0, count)
                                    }
                                    output.toByteArray()
                                }
                            val json =
                                try {
                                    JSONObject(String(bytes, Charsets.UTF_8))
                                } catch (_: Exception) {
                                    throw ProviderQuotaFailure(FORMAT_ERROR)
                                }
                            val result = parse(spec, json)
                            if (continuation.isActive) continuation.resume(result)
                        } catch (cancelled: CancellationException) {
                            continuation.cancel(cancelled)
                        } catch (error: Exception) {
                            val safe =
                                when (error) {
                                    is ProviderQuotaFailure -> error
                                    is SocketTimeoutException ->
                                        ProviderQuotaFailure("额度查询超时，请稍后重试")
                                    is IOException -> ProviderQuotaFailure("无法连接提供商，请检查网络后重试")
                                    else -> ProviderQuotaFailure("额度查询失败，请稍后重试")
                                }
                            if (continuation.isActive) continuation.resumeWithException(safe)
                        } finally {
                            runCatching { connection?.disconnect() }
                        }
                    }
                }
            }
        } catch (_: TimeoutCancellationException) {
            // Only our own request deadline becomes an error; caller cancellation must propagate.
            currentCoroutineContext().ensureActive()
            throw ProviderQuotaFailure("额度查询超时，请稍后重试")
        }

    private fun requireKnown(spec: ProviderQuotaSpec) {
        if (endpoints[spec.id] != spec) throw ProviderQuotaFailure("该连接不支持直接查询额度")
    }

    private fun httpError(status: Int): String =
        when (status) {
            401 -> "API Key 无效或已过期"
            403 -> "当前 API Key 无权查询额度，请在官网查看"
            404,
            405,
            410 -> "提供商暂不支持此额度接口，请在官网查看"
            429 -> "查询过于频繁，请稍后重试"
            in 300..399 -> "额度接口发生跳转，已停止查询，请在官网查看"
            in 500..599 -> "提供商服务暂时不可用，请稍后重试"
            else -> "额度查询失败，请在官网查看"
        }

    private fun deepSeek(json: JSONObject): List<ProviderQuotaValue> = buildList {
        val available = json.get("is_available") as? Boolean ?: error(FORMAT_ERROR)
        add(ProviderQuotaValue("API 服务", if (available) "可用" else "余额不足或暂不可用"))
        val balances = json.getJSONArray("balance_infos")
        require(balances.length() in 1..8)
        for (index in 0 until balances.length()) {
            val row = balances.getJSONObject(index)
            val currency = row.getString("currency")
            require(currency in setOf("CNY", "USD"))
            add(value(row, "total_balance", "可用余额", currency))
            optional(row, "granted_balance", "赠送余额", currency)?.let(::add)
            optional(row, "topped_up_balance", "充值余额", currency)?.let(::add)
        }
    }

    private fun kimi(spec: ProviderQuotaSpec, json: JSONObject): List<ProviderQuotaValue> =
        buildList {
            require(decimal(json, "code").compareTo(BigDecimal.ZERO) == 0)
            require(json.get("status") == true)
            val data = json.getJSONObject("data")
            val unit = if (spec.id == "kimi-cn") "CNY" else "USD"
            add(value(data, "available_balance", "可用余额", unit))
            optional(data, "voucher_balance", "代金券余额", unit)?.let(::add)
            optional(data, "cash_balance", "现金余额", unit)?.let(::add)
        }

    private fun openRouter(json: JSONObject): List<ProviderQuotaValue> = buildList {
        val data = json.getJSONObject("data")
        // A null key limit is uncapped, not an infinite or zero account balance.
        if (data.has("limit") && data.isNull("limit")) {
            add(ProviderQuotaValue("密钥上限", "未设限（不代表账户余额）"))
        } else {
            optional(data, "limit", "密钥上限", "USD")?.let(::add)
            optional(data, "limit_remaining", "密钥剩余额度", "USD")?.let(::add)
        }
        optional(data, "usage", "密钥累计用量", "USD")?.let(::add)
        optional(data, "usage_monthly", "密钥本月用量", "USD")?.let(::add)
    }

    private fun tavily(json: JSONObject): List<ProviderQuotaValue> = buildList {
        val key = json.getJSONObject("key")
        add(value(key, "usage", "密钥已用", "credits"))
        optional(key, "limit", "密钥上限", "credits")?.let(::add)
        val account = json.optJSONObject("account")
        if (account != null) {
            optional(account, "plan_usage", "套餐已用", "credits")?.let(::add)
            optional(account, "plan_limit", "套餐上限", "credits")?.let(::add)
            optional(account, "paygo_usage", "按量已用", "credits")?.let(::add)
            optional(account, "paygo_limit", "按量上限", "credits")?.let(::add)
        }
    }

    private fun firecrawl(json: JSONObject): List<ProviderQuotaValue> = buildList {
        require(json.get("success") == true)
        val data = json.getJSONObject("data")
        add(value(data, "remainingCredits", "团队剩余", "credits"))
        optional(data, "planCredits", "套餐额度", "credits")?.let(::add)
    }

    private fun optional(json: JSONObject, key: String, label: String, unit: String) =
        if (!json.has(key) || json.isNull(key)) null else value(json, key, label, unit)

    private fun value(json: JSONObject, key: String, label: String, unit: String) =
        ProviderQuotaValue(
            label,
            "${decimal(json, key).stripTrailingZeros().toPlainString()} $unit",
        )

    private fun decimal(json: JSONObject, key: String): BigDecimal {
        val raw = json.get(key)
        require(raw is Number || raw is String)
        val text = raw.toString()
        require(text.length in 1..96 && text == text.trim())
        val number = BigDecimal(text)
        require(number.precision() <= 40 && number.scale() in -12..18)
        return number
    }
}

internal class ProviderQuotaFailure(message: String) : IllegalStateException(message)
