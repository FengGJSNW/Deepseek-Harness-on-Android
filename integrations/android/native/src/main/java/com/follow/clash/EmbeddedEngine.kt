package com.follow.clash

import android.content.Context
import com.follow.clash.plugins.AppPlugin
import com.follow.clash.plugins.BatteryPlugin
import com.follow.clash.plugins.ServicePlugin
import com.follow.clash.plugins.TilePlugin
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.embedding.engine.dart.DartExecutor

/** One engine owns the original FlClash providers, whether its Activity is visible or not. */
object EmbeddedEngine {
    var leaveEmbeddedPage: (() -> Boolean)? = null
    var configure: ((FlutterEngine) -> Unit)? = null
    @Volatile var checkAgentRequest: ((String) -> Unit)? = null
    private var instance: FlutterEngine? = null

    val isPrepared
        get() = instance != null

    val isRunning
        get() = instance?.dartExecutor?.isExecutingDart == true

    fun authorize(requestId: String) {
        checkNotNull(checkAgentRequest) { "Agent bridge is unavailable" }.invoke(requestId)
    }

    /** Allocate the engine on the main thread. Register the proxy bridge and run Dart on demand. */
    fun prepare(context: Context): FlutterEngine {
        check(android.os.Looper.myLooper() == android.os.Looper.getMainLooper())
        return instance ?: FlutterEngine(context.applicationContext).also { instance = it }
    }

    fun get(context: Context): FlutterEngine {
        val engine = prepare(context)
        if (!engine.dartExecutor.isExecutingDart) {
            engine.plugins.add(AppPlugin())
            engine.plugins.add(BatteryPlugin())
            engine.plugins.add(ServicePlugin())
            engine.plugins.add(TilePlugin())
            ServiceState.attachFlutterEngine(engine)
            configure?.invoke(engine)
            engine.dartExecutor.executeDartEntrypoint(DartExecutor.DartEntrypoint.createDefault())
        }
        return engine
    }
}
