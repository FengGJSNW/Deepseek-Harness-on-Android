package dev.deepseek.mobile

import android.app.Application
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.util.concurrent.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

internal enum class BackupStartupPhase {
    CHECKING,
    RESTORING,
    READY,
    FAILED,
}

internal data class BackupStartupState(
    val phase: BackupStartupPhase = BackupStartupPhase.CHECKING,
    val message: String = "正在检查本机恢复状态…",
)

/**
 * One process-local gate; nothing opens Work/Chat data until recovery has completed or rolled back.
 */
internal object BackupStartup {
    private val gate = BackupStartupGate()
    val ready: Boolean
        get() = gate.ready

    val state: StateFlow<BackupStartupState>
        get() = gate.state

    fun begin(context: Context) = start(context, retry = false)

    fun retry(context: Context) = start(context, retry = true)

    fun requireReady() = gate.requireReady()

    /** Failure keeps the screen visible. An explicit successful retry releases the same waiters. */
    suspend fun awaitReady() = gate.awaitReady()

    private fun start(context: Context, retry: Boolean) {
        // A secondary Android process must never initiate a second restore or bypass this gate.
        if (Application.getProcessName() != context.packageName) return
        val app = context.applicationContext
        gate.start(
            retry = retry,
            background = {
                val transaction = File(app.filesDir, BackupFileTransaction.DIRECTORY)
                val staging = File(app.cacheDir.canonicalFile, "backup-staging")
                // Either directory can contain GiB of interrupted work, even without a journal.
                // Only absent transaction and staging directories take the synchronous no-op path.
                Files.exists(transaction.toPath(), NOFOLLOW_LINKS) ||
                    Files.exists(staging.toPath(), NOFOLLOW_LINKS)
            },
            dispatch = { operation -> CoroutineScope(Dispatchers.IO).launch { operation() } },
            recover = {
                BackupRecovery.recoverBeforeOpen(app)
                // Private cache cleanup cannot change a committed or rolled-back recovery outcome.
                runCatching { BackupFiles.cleanupAbandoned(app) }
                Unit
            },
        )
    }
}

/** Injectable execution boundary used by source-only state-machine regression tests. */
internal class BackupStartupGate {
    private val current = MutableStateFlow(BackupStartupState())
    val state: StateFlow<BackupStartupState> = current.asStateFlow()
    val ready: Boolean
        get() = current.value.phase == BackupStartupPhase.READY

    private var started = false
    private var running = false
    private var failure: Throwable? = null

    @Synchronized
    fun start(
        retry: Boolean,
        background: () -> Boolean,
        dispatch: (() -> Unit) -> Unit,
        recover: () -> Unit,
    ) {
        if (ready || running || (started && !retry)) return
        if (retry && current.value.phase != BackupStartupPhase.FAILED) return
        started = true
        running = true
        failure = null
        current.value = BackupStartupState()
        try {
            if (background()) {
                current.value =
                    BackupStartupState(
                        BackupStartupPhase.RESTORING,
                        "正在检查并完成本机恢复，请保持应用打开。",
                    )
                dispatch { runRecovery(recover) }
            } else runRecovery(recover)
        } catch (error: Throwable) {
            fail(error)
            if (error is CancellationException) throw error
        }
    }

    @Synchronized
    fun requireReady() {
        if (!ready) throw IllegalStateException("本机恢复检查尚未完成，暂不能打开聊天或任务数据", failure)
    }

    suspend fun awaitReady() {
        current.first { it.phase == BackupStartupPhase.READY }
    }

    private fun runRecovery(recover: () -> Unit) {
        try {
            recover()
            synchronized(this) {
                failure = null
                running = false
                current.value = BackupStartupState(BackupStartupPhase.READY, "恢复检查完成")
            }
        } catch (error: Throwable) {
            fail(error)
            if (error is CancellationException) throw error
        }
    }

    @Synchronized
    private fun fail(error: Throwable) {
        failure = error
        running = false
        current.value =
            BackupStartupState(
                BackupStartupPhase.FAILED,
                "恢复暂未完成，回退副本已保留。请释放存储空间后重启应用，或重试恢复检查。",
            )
    }
}

/**
 * Default Material typography only: no preference loads, custom fonts, database or service setup.
 */
@Composable
internal fun BackupStartupScreen(
    state: BackupStartupState = BackupStartup.state.collectAsState().value,
) {
    val context = LocalContext.current.applicationContext
    val quietHaptics = remember { UiHaptics(enabled = { false }, emit = { false }) }
    MaterialTheme(typography = PrismTypography.material) {
        CompositionLocalProvider(LocalUiHaptics provides quietHaptics) {
            Box(
                Modifier.fillMaxSize()
                    .background(DshaSurface.page)
                    .safeDrawingPadding()
                    .padding(24.dp)
                    .testTag("backup-startup-screen"),
                contentAlignment = Alignment.Center,
            ) {
                DshaCard(Modifier.widthIn(max = 480.dp)) {
                    Column(
                        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        Text(
                            if (state.phase == BackupStartupPhase.FAILED) "恢复需要处理" else "正在启动",
                            style = PrismTypography.pageTitle,
                        )
                        if (
                            state.phase in
                                setOf(BackupStartupPhase.CHECKING, BackupStartupPhase.RESTORING)
                        ) {
                            LinearProgressIndicator(
                                Modifier.fillMaxWidth().testTag("backup-startup-progress"),
                            )
                        }
                        Text(
                            state.message,
                            Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                            style = PrismTypography.body,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (state.phase == BackupStartupPhase.FAILED) {
                            DshaActionRow {
                                DshaTonalButton(
                                    onClick = { BackupStartup.retry(context) },
                                    modifier = Modifier.testTag("backup-startup-retry"),
                                ) {
                                    DshaButtonLabel("重试检查")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
