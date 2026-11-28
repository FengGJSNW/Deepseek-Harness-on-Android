package dev.deepseek.mobile.runtime

import org.junit.Assert.assertThrows
import org.junit.Test

class SandboxPackagePlanTest {
    private val paths = listOf("main/x86/nano-9.3-r0.apk")

    @Test
    fun permitsOnlyInstallationsCoveredByTheClosure() {
        checkCommonToolMigrationPlan("( 1/ 1) Installing nano (9.3-r0)\nOK: 24 packages", paths)
        assertThrows(IllegalStateException::class.java) {
            checkCommonToolMigrationPlan("(1/1) Installing python3-ndbm (3.14.10-r3)", paths)
        }
    }

    @Test
    fun preservesExistingPackagesWhenThePlanWouldChangeThem() {
        for (action in
            listOf(
                "Upgrading musl (1 -> 2)",
                "Purging git (1.2-r0)",
                "Downgrading nano (10 -> 9)",
            )) {
            assertThrows(IllegalStateException::class.java) {
                checkCommonToolMigrationPlan("(1/2) Installing nano (9.3-r0)\n(2/2) $action", paths)
            }
        }
        assertThrows(IllegalStateException::class.java) { checkCommonToolMigrationPlan("", paths) }
    }
}
