package dev.deepseek.mobile

import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ProviderQuotaTest {
    private fun spec(provider: String) = requireNotNull(ProviderQuota.spec(provider, ""))

    private fun values(provider: String, json: String) =
        ProviderQuota.parse(spec(provider), JSONObject(json))

    @Test
    fun officialHostsOnlyAndConfiguredKimiRegionWins() {
        assertEquals(
            "https://api.deepseek.com/user/balance",
            ProviderQuota.spec("deepseek", "https://API.DEEPSEEK.COM:443/v1/chat/completions")
                ?.endpoint,
        )
        assertEquals(
            "https://api.moonshot.ai/v1/users/me/balance",
            ProviderQuota.spec("kimi", "https://api.moonshot.ai/v1")?.endpoint,
        )
        assertEquals("kimi-global", ProviderQuota.spec("kimi", "", international = true)?.id)
        for (address in
            listOf(
                "http://api.deepseek.com",
                "https://api.deepseek.com:8443/v1",
                "https://user@api.deepseek.com/v1",
                "https://api.deepseek.com?api_key=secret",
                "https://api.deepseek.com/v1#key",
                "https://api.deepseek.com.evil.invalid/v1",
                "https://evil.invalid/api.deepseek.com",
                "https://api.deepseek.com./v1",
                "https://api.deepseek.com\\@evil.invalid/v1",
                "https://api.moonshot.cn/v1",
            )) assertNull(address, ProviderQuota.spec("deepseek", address))
        assertNull(ProviderQuota.spec("openai", "https://api.deepseek.com"))
        assertNull(ProviderQuota.spec("siliconflow", "https://api.siliconflow.cn/v1"))
    }

    @Test
    fun deepSeekPreservesCurrenciesAndExactDecimalAmounts() {
        val rows =
            values(
                "deepseek",
                """
            {"is_available":true,"balance_infos":[
                {"currency":"CNY","total_balance":"1234567890.123456",
                 "granted_balance":"0.1000","topped_up_balance":"-2.50"},
                {"currency":"USD","total_balance":"4.25"}]}
        """,
            )
        assertTrue(rows.contains(ProviderQuotaValue("可用余额", "1234567890.123456 CNY")))
        assertTrue(rows.contains(ProviderQuotaValue("可用余额", "4.25 USD")))
        assertTrue(rows.contains(ProviderQuotaValue("赠送余额", "0.1 CNY")))
        assertTrue(rows.contains(ProviderQuotaValue("充值余额", "-2.5 CNY")))
    }

    @Test
    fun kimiUsesServerAvailableBalanceAndRejectsFailedEnvelope() {
        val json =
            """{"code":0,"status":true,"data":{
            "available_balance":3.25,"voucher_balance":3.25,"cash_balance":-7.25}}"""
        assertEquals(ProviderQuotaValue("可用余额", "3.25 CNY"), values("kimi", json).first())
        val global = requireNotNull(ProviderQuota.spec("kimi", "", international = true))
        assertEquals("3.25 USD", ProviderQuota.parse(global, JSONObject(json)).first().value)
        assertThrows(ProviderQuotaFailure::class.java) {
            values("kimi", json.replace("\"code\":0", "\"code\":400"))
        }
    }

    @Test
    fun openRouterNullMeansNoKeyCapNotAccountFunds() {
        val rows =
            values(
                "openrouter",
                """{"data":{
            "limit":null,"limit_remaining":null,"usage":0.25,"usage_monthly":0}}""",
            )
        assertEquals("未设限（不代表账户余额）", rows.first().value)
        assertFalse(rows.any { it.label.contains("剩余") || it.label.contains("账户余额") })
        assertTrue(rows.contains(ProviderQuotaValue("密钥本月用量", "0 USD")))
        val limited =
            values(
                "openrouter",
                """{"data":{
            "limit":5,"limit_remaining":1.25,"usage":3.75}}""",
            )
        assertTrue(limited.contains(ProviderQuotaValue("密钥剩余额度", "1.25 USD")))
    }

    @Test
    fun searchCreditsRemainDistinctFromMoney() {
        val tavily =
            values(
                "tavily",
                """{"key":{"usage":150,"limit":1000},
            "account":{"plan_usage":500,"plan_limit":15000,"paygo_usage":25,"paygo_limit":100}}
        """,
            )
        assertTrue(tavily.contains(ProviderQuotaValue("套餐上限", "15000 credits")))
        assertFalse(tavily.any { it.value.contains("USD") || it.label.contains("余额") })
        val firecrawl =
            values(
                "firecrawl",
                """{"success":true,
            "data":{"remainingCredits":1000,"planCredits":3000}}""",
            )
        assertEquals("1000 credits", firecrawl.first().value)
        assertThrows(ProviderQuotaFailure::class.java) {
            values("firecrawl", """{"success":false,"data":{"remainingCredits":1000}}""")
        }
    }

    @Test
    fun missingNullInvalidOrHugeNumbersNeverBecomeZero() {
        for (value in listOf("null", "true", "[]", "\"NaN\"", "\"1e999999\"", "\"secret\"")) {
            val failure =
                assertThrows(ProviderQuotaFailure::class.java) {
                    values("firecrawl", """{"success":true,"data":{"remainingCredits":$value}}""")
                }
            assertEquals("提供商返回的额度格式无法识别", failure.message)
            assertNull(failure.cause)
        }
        assertThrows(ProviderQuotaFailure::class.java) { values("openrouter", """{"data":{}}""") }
        val rows = values("tavily", """{"key":{"usage":1,"limit":null}}""")
        assertEquals(listOf(ProviderQuotaValue("密钥已用", "1 credits")), rows)
    }

    @Test
    fun transportIsBoundedReadOnlyAndRejectsForgedSpecBeforeOpening() = runBlocking {
        val connection = FakeConnection(body = """{"data":{"usage":1}}""".toByteArray())
        val result =
            ProviderQuota.fetchWithConnection(spec("openrouter"), "test-only-key") {
                connection
            }
        assertEquals("GET", connection.requestMethod)
        assertFalse(connection.instanceFollowRedirects)
        assertFalse(connection.useCaches)
        assertFalse(connection.doOutput)
        assertEquals(10000, connection.connectTimeout)
        assertEquals(10000, connection.readTimeout)
        assertEquals("Bearer test-only-key", connection.getRequestProperty("Authorization"))
        assertTrue(connection.disconnected)
        assertEquals("1 USD", result.single().value)
        var opened = false
        val forged = spec("openrouter").copy(endpoint = "https://evil.invalid/steal")
        val failure = runCatching {
            ProviderQuota.fetchWithConnection(forged, "test-only-key") {
                opened = true
                connection
            }
        }
            .exceptionOrNull()
        assertTrue(failure is ProviderQuotaFailure)
        assertFalse(opened)
    }

    @Test
    fun redirectsErrorsAndOversizedResponsesAreClosedWithoutLeaking() = runBlocking {
        for (status in listOf(302, 401, 403, 429, 500)) {
            val connection =
                FakeConnection(status = status, body = "secret-server-body".toByteArray())
            val failure = runCatching {
                ProviderQuota.fetchWithConnection(spec("deepseek"), "test-only-key") { connection }
            }
                .exceptionOrNull()
            assertTrue(failure is ProviderQuotaFailure)
            assertFalse(failure?.message.orEmpty().contains("secret"))
            assertFalse(connection.inputRead)
            assertTrue(connection.disconnected)
        }
        for (declared in listOf(-1L, 200_000L)) {
            val connection =
                FakeConnection(body = ByteArray(128 * 1024 + 1), declaredLength = declared)
            val failure = runCatching {
                ProviderQuota.fetchWithConnection(spec("openrouter"), "test-only-key") {
                    connection
                }
            }
                .exceptionOrNull()
            assertEquals("提供商返回的额度数据过大", failure?.message)
            assertTrue(connection.disconnected)
        }
        val invalid = FakeConnection(body = "secret invalid json".toByteArray())
        val invalidFailure = runCatching {
            ProviderQuota.fetchWithConnection(spec("openrouter"), "test-only-key") { invalid }
        }
            .exceptionOrNull()
        assertEquals("提供商返回的额度格式无法识别", invalidFailure?.message)
    }

    @Test
    fun networkExceptionDoesNotRetainItsSecretMessageOrCause() = runBlocking {
        val failure = runCatching {
            ProviderQuota.fetchWithConnection(spec("deepseek"), "test-only-key") {
                throw IOException("secret URL and headers")
            }
        }
            .exceptionOrNull()
        assertEquals("无法连接提供商，请检查网络后重试", failure?.message)
        // Coroutine stack recovery may wrap the sanitized error in another copy.
        // Every retained cause must still contain only the fixed, safe failure.
        val chain = generateSequence(failure) { it.cause }.toList()
        assertTrue(chain.all { it is ProviderQuotaFailure && it.message == failure?.message })
        assertTrue(chain.all { it.suppressed.isEmpty() })
    }

    @Test
    fun cancellationDisconnectsBlockedReadAndDoesNotReturnSuccess() = runBlocking {
        val started = CountDownLatch(1)
        val released = CountDownLatch(1)
        val disconnects = AtomicInteger()
        val connection =
            object : FakeConnection() {
                override fun getInputStream(): InputStream =
                    object : InputStream() {
                        override fun read(): Int {
                            started.countDown()
                            if (!released.await(3, TimeUnit.SECONDS))
                                throw IOException("test blocked")
                            throw IOException("disconnected")
                        }
                    }

                override fun disconnect() {
                    disconnects.incrementAndGet()
                    released.countDown()
                    super.disconnect()
                }
            }
        val request = async {
            ProviderQuota.fetchWithConnection(spec("deepseek"), "test-only-key") { connection }
        }
        // Yield until the IO child enters its blocking read; never call a real endpoint.
        withTimeout(3000) {
            while (started.count > 0) kotlinx.coroutines.delay(5)
        }
        request.cancel()
        val failure = runCatching { request.await() }.exceptionOrNull()
        assertTrue(failure is CancellationException)
        assertTrue(released.await(1, TimeUnit.SECONDS))
        assertTrue(disconnects.get() > 0)
    }

    @Test
    fun totalDeadlineStopsAnEndlessSlowStreamAndReturnsFixedFailure() = runBlocking {
        val connection = SlowConnection()
        val failure = runCatching {
            withTimeout(5000) {
                ProviderQuota.fetchWithConnection(
                    spec("deepseek"),
                    "test-only-key",
                    totalTimeoutMs = 1000,
                ) {
                    connection
                }
            }
        }
            .exceptionOrNull()
        assertTrue(connection.readCalls.get() > 0)
        assertTrue(connection.disconnected)
        assertTrue(failure is ProviderQuotaFailure)
        assertEquals("额度查询超时，请稍后重试", failure?.message)
        // Coroutine stack recovery may wrap the sanitized error in another copy.
        // Every retained cause must still contain only the fixed, safe failure.
        val chain = generateSequence(failure) { it.cause }.toList()
        assertTrue(chain.all { it is ProviderQuotaFailure && it.message == failure?.message })
        assertTrue(chain.all { it.suppressed.isEmpty() })
        assertTrue(currentCoroutineContext().isActive)
    }

    @Test
    fun parentDeadlineRemainsCancellationInsteadOfQuotaError() = runBlocking {
        val connection = SlowConnection()
        val failure = runCatching {
            withTimeout(1000) {
                ProviderQuota.fetchWithConnection(
                    spec("deepseek"),
                    "test-only-key",
                    totalTimeoutMs = 5000,
                ) {
                    connection
                }
            }
        }
            .exceptionOrNull()
        assertTrue(connection.disconnected)
        assertTrue(failure is TimeoutCancellationException)
        assertFalse(failure is ProviderQuotaFailure)
        assertTrue(currentCoroutineContext().isActive)
    }

    /** Emits data below the socket read timeout, never EOF, until disconnect is called. */
    private class SlowConnection : FakeConnection() {
        val readCalls = AtomicInteger()
        private val stopped = CountDownLatch(1)

        override fun getInputStream(): InputStream =
            object : InputStream() {
                override fun read(): Int {
                    if (stopped.await(10, TimeUnit.MILLISECONDS)) throw IOException("disconnected")
                    readCalls.incrementAndGet()
                    return ' '.code
                }

                override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                    if (length == 0) return 0
                    buffer[offset] = read().toByte()
                    return 1
                }
            }

        override fun disconnect() {
            super.disconnect()
            stopped.countDown()
        }
    }

    private open class FakeConnection(
        private val status: Int = 200,
        private val body: ByteArray = byteArrayOf(),
        private val declaredLength: Long = -1L,
    ) : HttpURLConnection(URL("https://api.deepseek.com/user/balance")) {
        var disconnected = false
        var inputRead = false

        override fun getResponseCode() = status

        override fun getContentLengthLong() = declaredLength

        override fun getInputStream(): InputStream {
            inputRead = true
            return ByteArrayInputStream(body)
        }

        override fun connect() = Unit

        override fun disconnect() {
            disconnected = true
        }

        override fun usingProxy() = false
    }
}
