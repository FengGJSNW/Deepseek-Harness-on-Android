package dev.deepseek.mobile

/** Ephemeral UI state; the controller owns staging files and the restore transaction. */
internal enum class BackupRestorePhase {
    IDLE,
    VALIDATING,
    PREVIEW,
    WAITING_RESTART,
    RESTORING,
    ROLLING_BACK,
    COMPLETED,
    FAILED,
}

internal data class BackupScopePreview(
    val title: String = "",
    val files: Int = 0,
    val bytes: Long = 0,
    val strategy: String = "",
)

internal data class BackupRestorePreview(
    val version: Int = 0,
    val legacy: Boolean = false,
    val createdAt: String = "",
    val appVersion: String = "",
    val scopes: List<BackupScopePreview> = emptyList(),
    val warnings: List<String> = emptyList(),
)

internal data class BackupRestoreState(
    val phase: BackupRestorePhase = BackupRestorePhase.IDLE,
    val preview: BackupRestorePreview? = null,
    val message: String = "",
    val cancelAllowed: Boolean = false,
)
