package dev.deepseek.mobile

import org.junit.Assert.*
import org.junit.Test

class SandboxManagementStateTest {
    @Test
    fun onlyPreparationCanBeCancelledAndCleanupStaysBusy() {
        val preparing = sandboxLifecycleActions("initializing", "启动中", false)
        assertTrue(preparing.cancel)
        assertFalse(preparing.start)
        assertFalse(preparing.stop)
        assertFalse(preparing.delete)
        for (label in listOf(null, "取消中", "停止中", "重启中", "删除中")) {
            assertFalse(sandboxLifecycleActions("initializing", label, false).cancel)
        }
        val cleaning = sandboxLifecycleActions("interrupted", "取消中", false)
        assertFalse(cleaning.start)
        assertFalse(cleaning.restart)
        assertFalse(cleaning.delete)
        assertFalse(sandboxLifecycleActions("initializing", "启动中", true).cancel)
    }

    @Test
    fun activeLifecycleOperationDisablesEveryDestructiveAction() {
        for (phase in listOf(null, "broken", "ready", "running", "saving", "suspended")) {
            val actions = sandboxLifecycleActions(phase, "正在保存", false)
            assertFalse(actions.start)
            assertFalse(actions.stop)
            assertFalse(actions.restart)
            assertFalse(actions.delete)
        }
    }

    @Test
    fun interruptedInstanceCanRetryButCannotStopAnAbsentVm() {
        for (phase in listOf("broken", "interrupted")) {
            val actions = sandboxLifecycleActions(phase, null, false)
            assertTrue(actions.retry)
            assertTrue(actions.start)
            assertTrue(actions.restart)
            assertFalse(actions.stop)
        }
    }

    @Test
    fun deletingInstanceOnlyOffersCleanupRetry() {
        val actions = sandboxLifecycleActions("broken", null, true)
        assertFalse(actions.start)
        assertFalse(actions.stop)
        assertFalse(actions.restart)
        assertTrue(actions.delete)
    }

    @Test
    fun transientRuntimePhasesDoNotOfferConcurrentInitialization() {
        for (phase in listOf("initializing", "saving")) {
            val actions = sandboxLifecycleActions(phase, null, false)
            assertFalse(actions.start)
            assertFalse(actions.restart)
        }
        val running = sandboxLifecycleActions("running", null, false)
        assertFalse(running.start)
        assertTrue(running.stop)
    }
}
