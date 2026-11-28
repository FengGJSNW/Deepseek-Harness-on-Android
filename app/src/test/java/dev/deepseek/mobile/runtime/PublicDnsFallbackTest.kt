package dev.deepseek.mobile.runtime

import org.junit.Assert.*
import org.junit.Test

class PublicDnsFallbackTest {
    private fun ip(s: String) = requireNotNull(parseIpv4Literal(s))
    @Test fun syntheticOnlyAndPublicNames() {
        assertTrue(publicDnsFallbackEligible("github.com", listOf(ip("198.18.0.1"), ip("198.19.255.255"))))
        assertFalse(publicDnsFallbackEligible("github.com", emptyList()))
        assertFalse(publicDnsFallbackEligible("github.com", listOf(ip("198.18.0.1"), ByteArray(16))))
        assertFalse(publicDnsFallbackEligible("github.com", listOf(ip("198.18.0.1"), ip("8.8.8.8"))))
        assertFalse(publicDnsFallbackEligible("github.com", listOf(ip("10.0.0.1"))))
        assertFalse(publicDnsFallbackEligible("github.com", listOf(ip("127.0.0.1"))))
        assertFalse(publicDnsFallbackEligible("github.com", listOf(ip("192.0.2.1"))))
        for (host in listOf("host", "router.local", "service.internal", "box.home.arpa", "localhost", "192.168.1.1", "service.lan", "service.corp", "service.intranet"))
            assertFalse(host, publicDnsFallbackEligible(host, listOf(ip("198.18.1.1"))))
    }
    @Test fun acceptsOnlyCanonicalIpv4Literals() {
        assertNotNull(parseIpv4Literal("8.8.8.8"))
        for (value in listOf("localhost", "127.1", "1.2.3.256", "01.2.3.4", "1.2.3.-1", "::1")) assertNull(value, parseIpv4Literal(value))
    }
}
