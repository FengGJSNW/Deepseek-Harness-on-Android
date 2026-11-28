package dev.deepseek.mobile

import dev.deepseek.mobile.terminal.TerminalConnectionState
import dev.deepseek.mobile.terminal.TerminalLevel
import org.junit.Assert.*
import org.junit.Test

class TerminalUiChoicesTest {
    @Test
    fun rememberedGuardIsShownThroughTheSingleRootChoice() {
        for (key in listOf("app", "shell", "sandbox")) {
            assertEquals(
                TerminalLevel.ROOT_GUARDED,
                phoneTerminalChoices(key, "root_guarded").last(),
            )
            assertEquals(TerminalLevel.ROOT, phoneTerminalChoices(key, "root").last())
            assertEquals(
                TerminalLevel.ROOT_GUARDED,
                phoneTerminalChoices(key, "unknown-policy").last(),
            )
        }
        assertEquals("APP", terminalOptionTitle(TerminalLevel.APP, null).text)
        assertEquals(
            "隔离不可用",
            terminalOptionTitle(
                    TerminalLevel.ROOT_GUARDED,
                    TerminalConnectionState("ready", uid = 0),
                )
                .status,
        )
        assertEquals(
            "",
            terminalOptionTitle(TerminalLevel.ROOT, TerminalConnectionState("ready", uid = 0))
                .status,
        )
    }

    @Test
    fun rootChoiceIsSingleAndKeepsAnExistingGuardedPolicy() {
        for (selected in TerminalLevel.entries) {
            val choices = phoneTerminalChoices(selected.key)
            assertEquals(listOf(TerminalLevel.APP, TerminalLevel.SHELL), choices.take(2))
            val root = choices.single { it.title == "ROOT" }
            assertEquals(
                if (selected == TerminalLevel.ROOT_GUARDED) TerminalLevel.ROOT_GUARDED
                else TerminalLevel.ROOT,
                root,
            )
        }
        assertEquals(TerminalLevel.ROOT_GUARDED, TerminalLevel.of("root_guarded"))
    }

    @Test
    fun rootAndShellCannotLookAuthorizedBeforeTheirExpectedUidIsVerified() {
        for (level in listOf(TerminalLevel.SHELL, TerminalLevel.ROOT, TerminalLevel.ROOT_GUARDED)) {
            for (state in
                listOf(
                    null,
                    TerminalConnectionState(),
                    TerminalConnectionState("denied"),
                    TerminalConnectionState("wrong_identity"),
                    TerminalConnectionState("ready"),
                )) {
                val title = terminalOptionTitle(level, state)
                assertEquals("未授权", title.status)
                assertTrue(title.unauthorized)
            }
            val uid = if (level == TerminalLevel.SHELL) 2000 else 0
            val valid =
                terminalOptionTitle(
                    level,
                    TerminalConnectionState("ready", uid = uid, guardAvailable = true),
                )
            assertFalse(valid.unauthorized)
            assertEquals("", valid.status)
            assertTrue(
                terminalOptionTitle(
                        level,
                        TerminalConnectionState("ready", uid = if (uid == 0) 2000 else 0),
                    )
                    .unauthorized,
            )
        }
    }

    @Test
    fun reconnectingAndDisconnectedTransportsKeepTheirActualStatus() {
        assertEquals(
            "连接中",
            terminalOptionTitle(
                    TerminalLevel.ROOT,
                    TerminalConnectionState("verifying"),
                )
                .status,
        )
        assertEquals(
            "未连接",
            terminalOptionTitle(
                    TerminalLevel.ROOT,
                    TerminalConnectionState("disconnected"),
                )
                .status,
        )
        assertEquals(
            "待连接",
            terminalOptionTitle(
                    TerminalLevel.SHELL,
                    TerminalConnectionState("available"),
                )
                .status,
        )
        assertEquals("", terminalOptionTitle(TerminalLevel.APP, null).status)
    }
}
