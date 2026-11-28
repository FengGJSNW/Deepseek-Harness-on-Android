# DSHA development

Deepseek Harness on Android (DSHA) is an Android host for a pinned DeepSeekHarness runtime.
Read the user's current request, `SOURCE-MAP.md`, `CODE-STYLE.md`, and the relevant module before editing.
The current architecture and validation entry point are in `docs/DEVELOPMENT.md`.

- Preserve unrelated working-tree changes. Keep adaptations in `web/` and Android modules; do not edit `upstream/` or generated bundles directly.
- Keep task execution mode, capability permissions, workspace ownership and Sandbox selection as separate checks. A model prompt or a hidden tool is not an enforcement boundary.
- Planning and review modes may update task metadata, but must not execute commands, project writes, mutation hooks, external plugins or delegated work.
- Every file mutation must preserve the selected workspace and actor. Exact edits require the hash of the full original file; stale or ambiguous edits fail without a write.
- Cancellation must propagate. Interrupted tasks and verification commands must never be restored as successful. Keep observed verification separate from Agent-reported progress.
- Reuse DSHA's typography, continuous shapes, icon system and custom slider/switch components. Do not replace the user's accepted UI with a new visual system during backend work.
- Add focused tests for changed behavior and failure boundaries. `npm run verify:web` checks the bundled Harness; `npm run verify` adds native unit tests, APK compilation and lint. `npm run verify:release` also builds and verifies the existing release signature.
- Keep secrets, signing keys, SDK paths, caches and device data out of source. Report what was actually run; compiling instrumentation tests is not a device test.
- Installation, publishing and external communication follow the user's authorization. Verification scripts do not perform those actions.
