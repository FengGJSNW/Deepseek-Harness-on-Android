package dev.deepseek.mobile

import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import dev.deepseek.mobile.runtime.SandboxDisk
import dev.deepseek.mobile.runtime.SandboxDisks
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Jobs belong to the whole management page, not a lazily composed card or selected tab. */
@Stable
internal class SandboxDiskUiState(val store: SandboxDisks, private val scope: CoroutineScope) {
    var creating by mutableStateOf(false)
    var deleting by mutableStateOf<SandboxDisk?>(null)
    var permissions by mutableStateOf("")
    var busy by mutableStateOf(false)
        private set

    var error by mutableStateOf("")
        private set

    var revision by mutableIntStateOf(0)
        private set

    private fun perform(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = ""
        scope.launch {
            try {
                action()
                revision++
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message ?: "操作失败，请重试"
            } finally {
                busy = false
            }
        }
    }

    fun clearError() {
        if (!busy) error = ""
    }

    fun create(name: String, capacityMb: Int, allSandboxes: Boolean) = perform {
        val disk = withContext(Dispatchers.IO) { store.create(name, capacityMb * 1048576L) }
        // Creation is complete even if the optional grant fails; never leave a duplicate-create
        // form.
        creating = false
        permissions = disk.id
        if (allSandboxes) store.change(disk.id) { it.copy(allSandboxes = true) }
    }

    fun delete() {
        val disk = deleting ?: return
        perform {
            store.delete(disk.id)
            deleting = null
            if (permissions == disk.id) permissions = ""
        }
    }

    fun change(id: String, transform: (SandboxDisk) -> SandboxDisk) = perform {
        store.change(id, transform)
    }
}

@Composable
internal fun rememberSandboxDiskUiState(): SandboxDiskUiState {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    return remember(context, scope) { SandboxDiskUiState(SandboxDisks.get(context), scope) }
}
