# KittyAgent v1.7.3 Release Notes

- **Version**: `1.7.3`
- **Version Code**: `31`
- **Package**: `com.kitty.agent`
- **Min SDK**: 26 (Android 8.0) / **Target SDK**: 35
- **Tag**: `1.7.3`
- **Previous release**: `1.7.2` (versionCode 30)

## Artifacts

| Artifact | File |
| --- | --- |
| Signed release APK | `KittyAgent_1.7.3_release_<timestamp>.apk` |

## Signing certificate

Unchanged from v1.7.1/v1.7.2 — the long-term release key shipped in `signing/release.jks`
(source archive only — never committed to the repository).

| Field | Value |
| --- | --- |
| Alias | `kittyagent` |
| SHA-1 | `F8:CF:12:35:79:4F:6D:83:46:9F:37:86:C9:EC:51:17:CB:71:5B:47` |
| SHA-256 | `F2:61:21:32:41:2F:38:47:A8:28:69:A1:2E:61:9F:3A:7E:A2:94:3E:38:44:6E:D2:73:2D:2A:86:3F:F8:BD:F2` |

## What changed in v1.7.3

### Context compression: "2+1" layered rebuild (S1 persistent / S2 request / S3 observation)

- **S1① persistent-layer externalization** (`HistoryExternalizer`): tool outputs leaving the
  protected window (current + previous round) are externalized **on the persisted history** —
  original text is written to `.kitty-context/` (SHA-256 content addressing, reversible via
  `read_file`), and the persisted message is replaced by a compact view + local path.
  Receipt-style outputs collapse to one line; bulky source outputs (read_file/web_search/
  web_fetch ≥ 1200 chars) become head/source-list views; JSON/code/log outputs are folded by
  content shape (`ContentAwareReducer`) with a must-keep guard for paths/error codes.
- **S1② high-water-mark summarization**: trigger moved to the persisted-history token
  accounting (≥ 70% of window, clamped 12k–64k, min interval 3 rounds; 88% escape valve).
  Koog `RecentPreserving(8)` summarizes older history; protected tool results are re-appended;
  evicted messages are archived to `history_archive` (recalled via `history_recall`).
- **S2 request layer**: system prompt is byte-stable across rounds (`PromptBuilder.buildStable`);
  dynamic context (time/todos/memory/budget notice) merges into the trailing user message —
  the structural prerequisite for provider KV-cache hits. Deterministic hard-budget trim only
  fires as a last-resort (≥ 90% window), keeps the last 4 messages, archives evictions.
- **S3 observation**: an okio-scanning interceptor reads `usage` frames from the SSE stream
  (OpenAI `cached_tokens` / DeepSeek `prompt_cache_hit_tokens`), so real cache-hit data now
  reaches the context viewer. Koog itself does not read `cached_tokens`.
- All layers degrade gracefully: any compression failure is logged and skipped, never fatal.
- Old L1–L4 layers mapped and merged into S1/S2; no more conflicting accounting scopes.

### Context viewer & trace page

- Context viewer redesigned as a **single-round view** with a `‹ n/N ›` round switcher
  (same interaction as the trace page): per-round composition card, session totals bar,
  one-and-only-one compression-stats section. Legend/flow chips fixed to wrap instead of
  vertical letter-stacking.
- Trace page round numbering now uses **session-cumulative numbering**, aligned with the
  context viewer (was per-message-file restart).

### Reliability

- **Stream-failure retry now actually works**: `LlmException` carries a `retryable` flag
  computed from the failure category (network/stall/5xx/rate-limit → retryable; hard
  duration limit and 4xx request errors → not). Previously the retry gate matched English
  keywords against localized messages, so stream interruptions terminated the whole task.
- **Memory distillation fixed against SSE-forcing gateways**: some OpenAI-compatible
  gateways answer non-streaming requests with an SSE body (`data: {...}`), which Koog
  cannot parse — every background distillation silently failed, so no memories were ever
  produced. `complete()` now detects this shape and falls back to stream collection.
  Planning/reflection/summary calls benefit from the same fallback.

### Skill market

- SkillHub skills with an `iconUrl` now render the real icon in the market list and detail
  hero (in-memory cache per session); puzzle placeholder remains the fallback (no icon /
  loading / failure). ClawHub and the installed-skills list are unchanged (platform exposes
  no icon field).

### Diagnostics

- Log cleanup dialog gains a **"keep newest log"** checkbox (default checked): checked keeps
  the newest file, unchecked deletes all log files. Entry/button text simplified to
  "清理日志 / Clear logs".

## Verification

- Unit tests: all green (`:agent:test` + `:app:testDebugUnitTest`).
- `lintDebug`: 0 errors.
- `assembleDebug` installable; signed `assembleRelease` passes `apksigner verify`.
- Manual flows re-checked: conversation, approval, file writes, memory distillation
  (memories now persist), skill market icons, log cleanup dialog.
