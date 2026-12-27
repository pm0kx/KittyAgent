# KittyAgent v1.7.4 Release Notes

- **Version**: `1.7.4`
- **Version Code**: `32`
- **Package**: `com.kitty.agent`
- **Min SDK**: 26 (Android 8.0) / **Target SDK**: 35
- **Tag**: `1.7.4`
- **Previous release**: `1.7.3` (versionCode 31)

## Artifacts

| Artifact | File |
| --- | --- |
| Signed release APK | `KittyAgent_1.7.4_release_<timestamp>.apk` |

## Signing certificate

Unchanged from v1.7.3 — the long-term release key shipped in `signing/release.jks`
(source archive only — never committed to the repository).

| Field | Value |
| --- | --- |
| Alias | `kittyagent` |
| SHA-1 | `F8:CF:12:35:79:4F:6D:83:46:9F:37:86:C9:EC:51:17:CB:71:5B:47` |
| SHA-256 | `F2:61:21:32:41:2F:38:47:A8:28:69:A1:2E:61:9F:3A:7E:A2:94:3E:38:44:6E:D2:73:2D:2A:86:3F:F8:BD:F2` |

## What changed in v1.7.4

### S1① cost-accounted batch externalization (P0-1)

- `HistoryExternalizer` now runs a **two-phase decision**: a dry-run pass predicts the reduced
  view of every eligible tool output without touching disk, then a single batch is selected by
  cost ledger and written to `.kitty-context/` once.
- Cache-friendly batching: at least 2 items / 400 saved tokens and net gain ≥ 25% of the
  invalidated KV-cache suffix; candidates are picked from newest to oldest so the invalidated
  suffix stays short. A single high-value, late-position candidate can still be externalized
  immediately.
- Peak guardrails: pending undeferred candidates ≥ 40% of the high-water mark, or
  ≥ 4 rounds since the last externalization, force one batch clear (trigger reason
  `single` / `batch` / `pressure` surfaced in diagnostics and the context viewer).
- Context viewer annotates batch/pressure externalization and keeps the dual-caliber
  (persisted history vs. actual request) accounting.

### Reliability: task finalization near the round limit

- When the runner is within 2 rounds of `maxRounds` with unfinished todos, a one-shot
  `[系统·收尾指令]` nudge is injected so the model wraps up instead of leaving the last todo
  hanging. A hard-stop hint also explains the round-limit termination when it still occurs.

### Observability: session statistics

- Session statistics now show all six context layers, sharing the exact color palette and
  additive accounting with the context viewer (system prompt, tool definitions, code context,
  tool output, conversation history, memory & knowledge).

### Context viewer & trace page navigation

- Both pages list turns/traces newest-first and open on the **latest item** with the counter
  showing `N/N`.
- The **left arrow (`‹`) moves to older data** and decrements the counter (`30/30 → 29/30 → … → 1/30`);
  the right arrow (`›`) moves back toward newer data and is disabled at the newest item.
- Cumulative session round numbering remains aligned between the two pages.

## Verification

- Unit tests: all green (`:agent:test` + `:app:testDebugUnitTest`).
- `lintDebug`: 0 errors.
- `assembleDebug` installable; signed `assembleRelease` passes `apksigner verify`.
