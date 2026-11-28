package dev.deepseek.mobile

internal data class SandboxLifecycleActions(
    val start: Boolean,
    val stop: Boolean,
    val restart: Boolean,
    val delete: Boolean,
    val retry: Boolean,
    val cancel: Boolean,
)

internal fun sandboxLifecycleActions(
    phase: String?,
    operation: String?,
    deleting: Boolean,
): SandboxLifecycleActions {
    val idle = operation == null
    return SandboxLifecycleActions(
        idle && !deleting && phase !in setOf("ready", "running", "initializing", "saving"),
        idle && !deleting && phase in setOf("ready", "running", "saving", "suspended"),
        idle && !deleting && phase !in setOf("initializing", "saving"),
        idle,
        phase in setOf("broken", "interrupted"),
        !deleting && operation == "启动中",
    )
}
