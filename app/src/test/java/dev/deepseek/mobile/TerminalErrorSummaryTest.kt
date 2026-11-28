package dev.deepseek.mobile

import dev.deepseek.mobile.terminal.terminalErrorDetail
import org.junit.Assert.assertEquals
import org.junit.Test

class TerminalErrorSummaryTest {
    private val tail = "ERROR: No matching distribution found for example-package"

    @Test
    fun pipIndexFailurePreservesTailAndAddsOnlyObservedTransportEvidence() {
        val cases =
            listOf(
                "SSLEOFError: EOF occurred in violation of protocol" to "TLS 连接提前关闭",
                "SSLError: CERTIFICATE_VERIFY_FAILED" to "TLS 证书校验失败",
                "NameResolutionError: Temporary failure in name resolution" to "DNS 解析失败",
            )
        for ((evidence, reason) in cases) {
            val stderr = "WARNING: retrying: $evidence\n$tail\n"
            assertEquals(
                "$reason · $tail",
                terminalErrorDetail("python -m pip install example-package", stderr),
            )
            assertEquals(
                "$reason · $tail",
                terminalErrorDetail(
                    "echo PIP_WHEEL_DOWNLOAD\nmkdir -p /workspace/wheels && python3 -m pip download --dest /workspace/wheels idna==3.10",
                    stderr,
                ),
            )
        }
    }

    @Test
    fun ordinaryFailuresAndOtherProgramsKeepOriginalLastLine() {
        assertEquals(
            tail,
            terminalErrorDetail("pip install example-package", "No versions available\n$tail"),
        )
        assertEquals(
            "pip: not found",
            terminalErrorDetail("pip install example-package", "pip: not found"),
        )
        assertEquals(tail, terminalErrorDetail("other-program", "SSLEOFError\n$tail"))
        assertEquals(
            "ordinary error",
            terminalErrorDetail("pip install example-package", "SSLEOFError\nordinary error"),
        )
        assertEquals(tail, terminalErrorDetail("pip install example-package", "generic EOF\n$tail"))
    }
}
