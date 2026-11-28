package dev.deepseek.mobile

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** A page-scoped invalidation signal; no observer, worker or background service lives here. */
internal object BackupRestoreEvents {
    private val mutableRevision = MutableStateFlow(0L)
    val revision: StateFlow<Long> = mutableRevision.asStateFlow()

    internal fun restored() {
        mutableRevision.value = mutableRevision.value + 1
    }
}
