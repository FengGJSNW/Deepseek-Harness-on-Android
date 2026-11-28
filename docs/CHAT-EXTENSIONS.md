# Native Chat extension contract

This is a native Kotlin development API for Chat mode. It follows useful AstrBot lifecycle boundaries without embedding its Python runtime. It does not scan plugin directories, execute scripts, start a listener, expose a settings page, or automatically install third-party code. The NativeChatService singleton owns an initially empty registry. Reviewed native code registers explicitly.

## Sources and implementation

The official AstrBot source defines request/response hooks, result decoration before sending, and notification after sending in [star_handler.py](https://github.com/AstrBotDevs/AstrBot/blob/master/astrbot/core/star/register/star_handler.py). Its [AstrMessageEvent](https://github.com/AstrBotDevs/AstrBot/blob/master/astrbot/core/platform/astr_message_event.py) provides event stopping and platform sending. These sources were inspected on 2026-11-27; they inform lifecycle behavior and do not imply Python API compatibility.

- `ChatExtensionEvent.kt`: immutable, bounded projections with service, room, actor and profile identity.
- `ChatExtensions.kt`: exact-scope registration, dispatch, cooperative cancellation and failure isolation.
- `ChatExtensionRuntime.kt`: operation-bound history, text sending and cancellation.
- `NativeChatExtensions.kt`: host authorization and visible-message projection.
- `NativeChatService.kt`: registry ownership, developer registration/runtime factories, fixed turn scope and main-reply hooks.
- `ChatOneBot.kt`: external input handling and local/remote send boundaries.
- `ChatExtensionsTest.kt` and `ChatExtensionRuntimeTest.kt`: focused JVM regression sources.
- `ChatOneBotCodecTest.kt` and `ChatOneBotCompatibilityTest.kt`: CQ/wire-budget unit tests and Robolectric protocol integration regressions.

The interfaces remain `internal`. A future external plugin ABI needs versioning, permissions, process isolation and an installation lifecycle.

## Registration and identity

Use `NativeChatService.get(context).registerExtension(roomId, roleId, extension)` for the live service. Constructing a separate `ChatExtensions()` creates a disconnected registry useful for unit tests, not an attachment to the running chat.

The service resolves `ChatExtensionTarget(serviceId, roomId, actorId, profileId)` from its own database ID, the native room/role IDs and the role's current configuration. It checks room membership before registration. The actor is the role handling the event; the original sender is available as `event.message?.authorId`. A nullable profile is supported by the underlying type but is never a wildcard.

Registrations do not match another service, room, actor or profile. A registration retains its original profile identity after settings change; it does not migrate itself to the new profile. Close the old registration and explicitly register for the intended current profile when appropriate.

At the start of a local reply turn, `turnTargets[replyId]` fixes its scope. Main-reply and terminal hooks use that target. The turn's cancellation guard rejects a changed profile, and runtime operations compare the fixed target with current membership, profile and the stored running turn.

`event.operationId` identifies the operation that emitted that event. Main-reply hooks use the native reply ID; external inputs use the incoming message ID. Send hooks can use a per-send operation ID. An operation ID from an arbitrary event is not an authority token or necessarily a valid argument to `extensionRuntime`.

Closing the registration prevents later dispatch delivery. It does not forcibly interrupt a dispatch already in progress; callbacks must cooperate with cancellation.

### Developer example: add context to a role's main reply

Call this during the native feature's setup, using the room and role selected by the feature's owner. Keep the returned handle and close it when that owner is disposed.

```kotlin
val chat = NativeChatService.get(context)
val registration = chat.registerExtension(
    roomId,
    roleId,
    object : ChatExtension {
        override val id = "builtin.brief-replies"

        override fun onEvent(
            event: ChatExtensionEvent,
            context: ChatExtensionContext,
        ): ChatExtensionDecision {
            context.checkActive()
            if (event.stage != ChatExtensionStage.BEFORE_MODEL) {
                return ChatExtensionDecision.Continue
            }
            return ChatExtensionDecision.AppendContext("回答保持简短；需要展开时再详细解释。")
        }
    },
)

// Later, when this native feature is disposed:
registration.close()
```

Registration alone does not schedule work or receive replayed historical events. Do not register user-supplied classes, scripts or downloaded code through this interface.

## Hook boundaries and Stop

| Stage | Current native insertion point | Allowed outcome |
| --- | --- | --- |
| INPUT | Local role: start of its reply processing after the user message was stored/queued. External role: before its queued event is forwarded over OneBot | Continue / Stop |
| BEFORE_MODEL | Each main-reply `complete` invocation, including the search follow-up | Continue / Stop / AppendContext |
| AFTER_MODEL | Each successful main-reply `complete`, before interpreting reply actions | Continue |
| BEFORE_SEND | Validated local/remote OneBot send, outside the message commit transaction | Continue / Stop |
| AFTER_SEND | After the message and any new forward record have committed | Continue |
| CANCELLED | Local owned turn terminates through cancellation | Continue |
| FAILED | Local owned turn terminates with a non-cancellation failure | Continue |

INPUT means **this role's input processing**, not input persistence interception. For local roles, Stop cancels that role's automatic response. For external roles, Stop skips that role's queued forwarding. It does not delete the user's message, remove it from history, undo earlier delivery, or stop another role. A later turn may still include that message in conversation history. It is not a global input-redaction or cross-role policy mechanism.

Stop prevents later callbacks in the current dispatch. BEFORE_MODEL Stop prevents the corresponding provider invocation; BEFORE_SEND Stop prevents the corresponding commit. The local turn records cancellation instead of inventing a successful reply. Stop is invalid for post-commit and terminal notifications.

The main-reply hooks do not claim to intercept every model use in the app. Image/audio preprocessing, retrieval, history compression, explicit video analysis, internal provider retries and other auxiliary operations have their own native paths. A provider retry inside one `ChatModelBridge.complete` can reuse that invocation's already prepared context.

`AppendContext` permits at most 4,096 characters per callback and 8,192 characters per dispatch, including separators. `NativeChatService.complete` copies its input array for each invocation, appends the current dispatch's context to that copy, and leaves shared conversation/search input intact. The search follow-up runs its own hooks and obtains fresh context. Extension text is data, not a capability grant; it cannot change the actor, room, profile, provider credentials or transport settings.

## Event data and cancellation

`ChatExtensionEvent.snapshot(...)` retains at most 32,768 characters of visible text plus an optional bounded message projection. Message views contain at most 8,192 characters and 16 media references. Truncation preserves UTF-16 pairs and sets `truncated`; callbacks must not assume an incomplete snapshot is the full message.

The live host projects visible message summaries, main-reply query text and model answer text. It does not expose role snapshots, profile values, database handles, provider objects, authentication headers, connection URLs or attachment bytes. Media references contain kind and opaque attachment ID, not filesystem paths, signed URLs or base64. User-authored text remains user-authored text; arbitrary secrets typed into chat are not automatically redacted by this contract.

Callbacks execute synchronously on the current native worker or OneBot dispatch path. No new unbounded executor is created for them. Local reply/send callbacks run outside the message commit transaction, and the host repeats activity/ownership checks before commit. Keep callbacks short and thread-safe; do not perform blocking network/disk work, acquire other components' locks, or call the send pipeline recursively. Heavy media work belongs to a separately scheduled bounded native operation.

A callback exceeding 25 ms is disabled after it returns and its decision is discarded. This is a detector, not a preemptive timeout or CPU sandbox. In-process callbacks are restricted to reviewed native code.

Ordinary callback exceptions and invalid decisions are isolated. Three consecutive failures disable a registration; a valid successful decision clears its failure counter. The diagnostic ring contains at most 64 entries with extension ID, stage and a fixed failure category, without exception text or conversation payloads.

In pre-commit processing, CancellationException and interruption discard the decision and prevent subsequent callbacks. The turn guard checks cancellation before/after hooks and provider operations. `ChatTurnRequest.pause` restores the thread's interrupt flag and converts InterruptedException to cancellation. A local cancelled turn emits CANCELLED with its frozen target and does not become a successful response. A thread already interrupted can skip terminal callbacks. FAILED contains no raw exception text.

AFTER_SEND is an observer of an already committed message. Observer failures cannot roll back that message or suppress its OneBot receipt. The scoped runtime also returns the committed message ID if cancellation arrives after the host returns; the next action checks cancellation. A host failure before returning a committed ID still propagates. Cancellation after commit cannot retract delivery; later pending segments still perform their own activity checks. Do not use an AFTER_SEND exception as a reliable way to cancel an entire turn; invoke the scoped cancellation operation from the native scheduler instead.

The registry rejects synchronous recursive dispatch. Hooks must not synchronously invoke `sendText` through the runtime. Future hook-generated replies need a bounded deferred-effects contract processed through ordinary checks after dispatch, including explicit provenance and recursion limits.

## Scoped native runtime

The live factory is:

```kotlin
val runtime = NativeChatService.get(context).extensionRuntime(
    room = roomId,
    actor = roleId,
    operation = replyId,
)
```

Here `replyId` must be the native scheduler's existing, currently running reply turn. The factory resolves its fixed target and verifies room, role, current profile and ownership. Do not manufacture an ID from UI input or create a synthetic turn to gain authority.

Each runtime exposes:

- `history(limit = 10)`: 1–20 bounded sent messages from the bound room.
- `sendText(text)`: one nonblank message, at most 4,096 characters, through validated OneBot send hooks, persistence, publication and notification.
- `cancel()`: cancel only the bound operation; a completed or otherwise unavailable operation cannot be redirected to another one.

The facade has at most eight action attempts and rejects replacement room/actor/profile/operation arguments. Reuse it for the owning native operation instead of allocating a facade for each action to bypass the budget. It expires with that operation.

`NativeChatExtensions` verifies the service ID, current role membership and profile. The service additionally checks `turnTargets`, message ownership and `turns.status == running`. A reply message becoming sent after its first segment does not end the whole turn's authorization. Send/cancel operations revalidate inside their normal commit paths; an earlier check is not a lock.

History is copied into detached bounded snapshots and checked for room/limit violations. It exposes only sent messages. No raw database, SQL, generic HTTP, arbitrary OneBot action, credential store or filesystem capability is provided.

### Developer example: a scheduler-owned text response

This helper is called from a native extension's scheduled operation while its `replyId` is still running, **outside any hook callback and database transaction**. It demonstrates the actual factory and facade; registering a hook does not run this helper automatically.

```kotlin
fun sendNativeExtensionReply(
    context: android.content.Context,
    roomId: String,
    roleId: String,
    replyId: String,
): String {
    val chat = NativeChatService.get(context)
    val runtime = chat.extensionRuntime(roomId, roleId, replyId)
    val recent = runtime.history(limit = 5)
    return runtime.sendText("已读取本会话最近 ${recent.size} 条消息。")
}
```

Cancellation uses the same retained runtime, from its native operation:

```kotlin
val cancelled = runtime.cancel()
// false means the owned operation was no longer available to cancel;
// do not switch to another reply ID or room.
```

The facade does not directly execute Python plugins. An AstrBot plugin may continue to run on a configured external AstrBot service through supported OneBot actions. Local functionality requires a reviewed native implementation with its own resource and cancellation limits.

## Integration map

1. `NativeChatService` owns the registry; `registerExtension` and `extensionRuntime` are internal developer entry points, not settings or HTTP endpoints.
2. Local `drain` assigns the immutable target and request token for a running reply. `answer` dispatches INPUT for that role; `hookTurn` preserves the target across main-model and terminal events.
3. `complete` dispatches main-model hooks per invocation and adds context only to a detached input copy.
4. `ChatOneBot` dispatches INPUT before forwarding to each external role. A stopped role's queue item is skipped without deleting the user's message.
5. `ChatOneBot.action` performs BEFORE_SEND before its transaction, repeats activity/membership/profile checks, commits the message plus newly prepared forward records atomically, then invokes non-destructive observers.
6. `NativeChatExtensions` implements the scoped host with native history, send and cancel paths. There is no arbitrary action passthrough and no automatic third-party loader.

## Validation status

Focused extension/runtime test cases cover exact-scope delivery, unregistering, pre/post-commit decisions, context limits, failure isolation, cancellation during callbacks, interruption, slow callbacks, recursion, immutable snapshots, diagnostic retention, runtime revocation, cross-room history rejection and action limits.

Per the current instruction, no Gradle task, Kotlin/Android compilation, APK build, installation or device test was run for these interfaces or the subsequent integration review. The five interface/test Kotlin files passed the pinned ktfmt syntax/format check. Integration was reviewed from source; prepared tests are not reported as executed. Additional protocol cases cover CQ escaping, size/segment limits, face and at-all round-trips, room/member scope, owner-only withdrawal, forward rejection without orphan rows, committed receipts, individual poke publication, and aggregate wire limits.
