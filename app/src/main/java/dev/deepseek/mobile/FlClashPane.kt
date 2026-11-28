package dev.deepseek.mobile

import android.app.Activity
import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.doOnAttach
import androidx.core.view.doOnPreDraw
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.follow.clash.EmbeddedEngine
import io.flutter.FlutterInjector
import io.flutter.embedding.android.ExclusiveAppComponent
import io.flutter.embedding.android.FlutterTextureView
import io.flutter.embedding.android.FlutterView
import io.flutter.embedding.engine.renderer.FlutterUiDisplayListener
import io.flutter.plugin.platform.PlatformPlugin
import kotlin.coroutines.resume
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.suspendCancellableCoroutine

private fun whenFlutterLoaded(context: Context, ready: () -> Unit) {
    val app = context.applicationContext
    val loader = FlutterInjector.instance().flutterLoader()
    if (loader.initialized()) {
        ready()
        return
    }
    loader.startInitialization(app)
    loader.ensureInitializationCompleteAsync(app, null, Handler(Looper.getMainLooper())) { ready() }
}

internal fun MainActivity.preloadFlClashAfterFirstFrame() {
    if (EmbeddedEngine.isPrepared) return
    window.decorView.doOnPreDraw { decor ->
        decor.post {
            if (isDestroyed || isFinishing) return@post
            whenFlutterLoaded(applicationContext) {
                Looper.myQueue().addIdleHandler {
                    if (
                        lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)
                    )
                        EmbeddedEngine.prepare(applicationContext)
                    false
                }
            }
        }
    }
}

/** Keep the existing Dart isolate and VPN service when entering or leaving the host card. */
internal class FlClashViewHost(
    private val activity: MainActivity,
    private val leave: () -> Unit,
    private val painted: () -> Unit,
) : ExclusiveAppComponent<Activity>, DefaultLifecycleObserver, FlutterUiDisplayListener {
    val engine = EmbeddedEngine.get(activity)
    val view = FlutterView(activity, FlutterTextureView(activity).apply { isOpaque = false })
    private val barIcons =
        android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
            android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
    private val hostBarAppearance = activity.window.insetsController?.systemBarsAppearance
    private var attached = true
    private val platform =
        PlatformPlugin(
            activity,
            engine.platformChannel,
            object : PlatformPlugin.PlatformPluginDelegate {
                override fun popSystemNavigator(): Boolean {
                    leave()
                    return true
                }
            },
        )

    private val layoutListener = android.view.ViewTreeObserver.OnGlobalLayoutListener(::syncWindowInsets)

    init {
        // Flutter draws the full window and places its own SafeArea around touch targets.
        view.setOnApplyWindowInsetsListener { v, dispatched ->
            v.onApplyWindowInsets(v.rootWindowInsets ?: dispatched)
        }
        // Compose may consume the first dispatch before the embedded view is placed.
        // Deliver the physical window metrics after placement and on inset/configuration changes.
        view.doOnAttach { it.viewTreeObserver.addOnGlobalLayoutListener(layoutListener) }
        view.doOnAttach { it.post { if (attached) syncWindowInsets() } }
        activity.flClashHost = this
        EmbeddedEngine.leaveEmbeddedPage = {
            leave()
            true
        }
        engine.activityControlSurface.attachToActivity(this, activity.lifecycle)
        view.addOnFirstFrameRenderedListener(this)
        view.attachToFlutterEngine(engine)
        activity.lifecycle.addObserver(this)
    }

    private var lastInsets: android.view.WindowInsets? = null
    private fun syncWindowInsets() {
        val insets = view.rootWindowInsets ?: return
        if (lastInsets != insets) {
            lastInsets = insets
            view.onApplyWindowInsets(insets)
        }
    }

    override fun getAppComponent(): Activity = activity

    override fun onFlutterUiDisplayed() = painted()

    override fun onFlutterUiNoLongerDisplayed() {}

    override fun onResume(owner: LifecycleOwner) {
        engine.lifecycleChannel.appIsResumed()
    }

    override fun onPause(owner: LifecycleOwner) {
        engine.lifecycleChannel.appIsInactive()
    }

    override fun onStop(owner: LifecycleOwner) {
        engine.lifecycleChannel.appIsPaused()
    }

    override fun detachFromFlutterEngine() {
        if (!attached) return
        attached = false
        activity.lifecycle.removeObserver(this)
        // Leaving this pane does not stop the host Activity. Pause the retained Dart UI
        // before releasing its surface; the next host replays ON_RESUME when attached.
        engine.lifecycleChannel.appIsPaused()
        view.removeOnFirstFrameRenderedListener(this)
        if (view.viewTreeObserver.isAlive) view.viewTreeObserver.removeOnGlobalLayoutListener(layoutListener)
        view.detachFromFlutterEngine()
        engine.activityControlSurface.detachFromActivity()
        platform.destroy()
        if (activity.flClashHost === this) {
            hostBarAppearance?.let {
                activity.window.insetsController?.setSystemBarsAppearance(it, barIcons)
            }
            activity.flClashHost = null
            EmbeddedEngine.leaveEmbeddedPage = null
        }
    }
}

@Composable
internal fun FlClashPane(drawerOpen: Boolean, drawerSettled: () -> Boolean, leave: () -> Unit) {
    val activity = MainActivity.current ?: return
    val exit by rememberUpdatedState(leave)
    var mount by remember { mutableStateOf(EmbeddedEngine.isRunning) }
    LaunchedEffect(activity) {
        if (mount) return@LaunchedEffect
        suspendCancellableCoroutine<Unit> { wait ->
            whenFlutterLoaded(activity) { if (wait.isActive) wait.resume(Unit) }
        }
        snapshotFlow { drawerSettled() }.first { it }
        mount = true
    }
    var painted by remember { mutableStateOf(false) }
    var host by remember { mutableStateOf<FlClashViewHost?>(null) }
    Box(Modifier.fillMaxSize().background(DshaSurface.page).testTag("flclash-pane")) {
        if (mount)
            AndroidView(
                factory = {
                    FlClashViewHost(activity, { exit() }, { painted = true })
                        .also { host = it }
                        .view
                },
                modifier = Modifier.fillMaxSize(),
                onRelease = { host?.detachFromFlutterEngine() },
            )
        if (!painted)
            Box(
                Modifier.fillMaxSize().background(DshaSurface.page),
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator()
            }
    }
    BackHandler(!drawerOpen) {
        val current = host
        if (painted && current != null) current.engine.navigationChannel.popRoute() else exit()
    }
}
