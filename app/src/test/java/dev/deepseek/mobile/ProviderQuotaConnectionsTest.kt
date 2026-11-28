package dev.deepseek.mobile

import java.net.URI
import org.junit.Assert.*
import org.junit.Test

class ProviderQuotaConnectionsTest {
    @Test
    fun knowledgeHostsResolveToOfficialProviderPortals() {
        val official =
            mapOf(
                "api.deepseek.com" to "deepseek",
                "api.openai.com" to "openai",
                "api.anthropic.com" to "claude",
                "api.moonshot.cn" to "kimi",
                "api.moonshot.ai" to "kimi",
                "api.x.ai" to "grok",
                "dashscope.aliyuncs.com" to "qwen",
                "dashscope-intl.aliyuncs.com" to "qwen",
                "dashscope-us.aliyuncs.com" to "qwen",
                "ark.cn-beijing.volces.com" to "ark",
                "generativelanguage.googleapis.com" to "gemini",
                "open.bigmodel.cn" to "glm",
                "api.minimax.io" to "minimax",
                "api.minimax.chat" to "minimax",
                "api.minimaxi.com" to "minimax",
                "api.minimax.cn" to "minimax",
                "api.mistral.ai" to "mistral",
                "openrouter.ai" to "openrouter",
                "api.siliconflow.cn" to "siliconflow",
                "api.siliconflow.com" to "siliconflow",
                "qianfan.baidubce.com" to "baidu_ai_search",
                "api.jina.ai" to "jina",
                "api.cohere.com" to "cohere",
                "api.cohere.ai" to "cohere",
                "api.voyageai.com" to "voyage",
            )
        val portalIds = rechargeProviders.map { it.id }.toSet()
        official.forEach { (host, provider) ->
            assertEquals(provider, quotaProviderForHost("https://$host/v1/embeddings"))
            assertEquals(
                provider,
                quotaProviderForHost("https://${host.uppercase(java.util.Locale.ROOT)}:443/v1"),
            )
            assertTrue("Missing official portal: $provider", provider in portalIds)
        }
    }

    @Test
    fun knowledgeHostRoutingRejectsLookalikesAndCredentialBearingUrls() {
        for (address in
            listOf(
                "http://api.jina.ai/v1/embeddings",
                "https://api.jina.ai:8443/v1/embeddings",
                "https://api.jina.ai.evil.invalid/v1",
                "https://api.jina.ai./v1",
                "https://evil.invalid/api.jina.ai/v1",
                "https://api.jina.ai@evil.invalid/v1",
                "https://user:secret@api.jina.ai/v1",
                "https://api.jina.ai/v1?key=secret",
                "https://api.jina.ai/v1#secret",
                "https://api.jina.ai\\@evil.invalid/v1",
                "file:///api.jina.ai",
                "not a URL",
                "",
            )) assertNull(address, quotaProviderForHost(address))
    }

    @Test
    fun rechargeCatalogHasUniquePublicHttpsPortalsAndExpectedCoverage() {
        val expected =
            setOf(
                "deepseek",
                "openai",
                "claude",
                "kimi",
                "grok",
                "qwen",
                "ark",
                "gemini",
                "glm",
                "minimax",
                "mistral",
                "openrouter",
                "siliconflow",
                "tavily",
                "baidu_ai_search",
                "bocha",
                "brave",
                "firecrawl",
                "exa",
                "jina",
                "cohere",
                "voyage",
            )
        assertEquals(22, rechargeProviders.size)
        assertEquals(expected, rechargeProviders.map { it.id }.toSet())
        assertEquals(22, rechargeProviders.map { it.url }.toSet().size)
        rechargeProviders.forEach { portal ->
            val uri = URI(portal.url)
            assertEquals("https", uri.scheme)
            assertNotNull(uri.host)
            assertNull(uri.rawUserInfo)
            assertNull(uri.rawQuery)
            assertNull(uri.rawFragment)
            assertTrue(uri.port == -1 || uri.port == 443)
            assertTrue(portal.title.isNotBlank())
        }
    }

    @Test
    fun onlyFiveCatalogProvidersHaveOrdinaryKeyQuotaRoutes() {
        val supported = setOf("deepseek", "kimi", "openrouter", "tavily", "firecrawl")
        val actual = rechargeProviders.filter { ProviderQuota.spec(it.id, "") != null }
        assertEquals(supported, actual.map { it.id }.toSet())
        actual.forEach { portal ->
            val spec = requireNotNull(ProviderQuota.spec(portal.id, ""))
            val uri = URI(spec.endpoint)
            assertEquals("https", uri.scheme)
            assertNull(uri.rawUserInfo)
            assertNull(uri.rawQuery)
            assertNull(uri.rawFragment)
        }
        for (portal in rechargeProviders.filterNot { it.id in supported }) {
            assertNull(portal.id, ProviderQuota.spec(portal.id, ""))
            assertNull(portal.id, ProviderQuota.spec(portal.id, "https://api.deepseek.com"))
        }
        assertNull(ProviderQuota.spec("custom", "https://api.deepseek.com"))
    }

    @Test
    fun knowledgeQuotaRoutesKeepConfiguredOfficialRegionAndNeverUseCustomHost() {
        val chinese = "https://api.moonshot.cn/v1/embeddings"
        val global = "https://api.moonshot.ai/v1/embeddings"
        assertEquals(
            "kimi-cn",
            ProviderQuota.spec(requireNotNull(quotaProviderForHost(chinese)), chinese)?.id,
        )
        assertEquals(
            "kimi-global",
            ProviderQuota.spec(requireNotNull(quotaProviderForHost(global)), global)?.id,
        )
        assertNull(ProviderQuota.spec("kimi", "https://gateway.example.invalid/v1"))
        assertNull(ProviderQuota.spec("jina", "https://api.jina.ai/v1/embeddings"))
        assertNull(ProviderQuota.spec("cohere", "https://api.cohere.com/v2/embed"))
        assertNull(ProviderQuota.spec("voyage", "https://api.voyageai.com/v1/embeddings"))
    }
}
