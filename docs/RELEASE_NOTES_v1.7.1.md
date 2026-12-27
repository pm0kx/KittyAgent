# KittyAgent v1.7.1 Release Notes

- **Version**: `1.7.1`
- **Version Code**: `29`
- **Package**: `com.kitty.agent`
- **Min SDK**: 26 (Android 8.0) / **Target SDK**: 35
- **Tag**: `1.7.1`
- **Previous release**: `1.7.0` (versionCode 28)

## Artifacts

| Artifact | File |
| --- | --- |
| Signed release APK | `KittyAgent-release-1.7.1.apk` |
| Source archive (includes `signing/`) | `KittyAgent-source-v1.7.1.zip` |

## Signing certificate

The release APK is signed with the long-term release key shipped in `signing/release.jks`
(source archive only — never committed to the repository).

| Field | Value |
| --- | --- |
| Alias | `kittyagent` |
| Algorithm | `SHA384withRSA` |
| Valid from | 2026-12-20 |
| Valid until | 2054-05-07 |
| SHA-1 | `F8:CF:12:35:79:4F:6D:83:46:9F:37:86:C9:EC:51:17:CB:71:5B:47` |
| SHA-256 | `F2:61:21:32:41:2F:38:47:A8:28:69:A1:2E:61:9F:3A:7E:A2:94:3E:38:44:6E:D2:73:2D:2A:86:3F:F8:BD:F2` |

`signing/keystore.properties` holds the store/key password for reproducible builds.

## What changed in v1.7.1

### Terminal backend abstraction (carried over from v1.7.0, completed here)

- New `TerminalProvider` SPI plus an application-side `TerminalRegistry`: the terminal
  backend is now selected by id instead of a `termuxEnabled` boolean.
- Settings gains a **Terminal Management** page with a single-select list
  (built-in shell / Termux). Termux setup moved into a sub-page of it.
- Selecting a terminal that is not fully configured is **blocked**: the app asks for
  setup and only switches after the setup completes and the provider re-checks clean,
  so the UI never claims a backend that silently falls back.

### First-run guide: terminal and model are independent

- The guide now embeds the terminal picker itself instead of bouncing out to Settings;
  the same `TerminalManagerContent` component backs both screens.
- Model setup no longer gates the terminal step (and vice versa): the primary button
  turns into "Skip model setup" when the provider is incomplete, and the guide can be
  finished without a model — `activeProvider()` returning `null` is handled everywhere.
- Picking Termux in the guide opens the setup panel in place; the switch happens only
  after setup completes.

### Context: history archive and recall (from v1.7.0)

- L3/L4 eviction now archives evicted messages into `history_archive` (DB v4) instead of
  dropping them, and a read-only `history_recall` tool can pull them back by keyword.
  Compression behaviour itself is unchanged.

### Provider / model configuration (from v1.7.0)

- Settings reorganised into **Providers** and **Default Models** following the Kelivo
  layout; the transport layer is unified on Koog's `OpenAILLMClient`, and the custom
  `OpenAiClient` was removed.

## Verification

- Unit tests: **335 passed, 0 failed** (`:agent:test` + `:app:testDebugUnitTest`),
  including the terminal registry, history archive / recall, and provider configuration suites.
- `assembleDebug` and signed `assembleRelease` both succeed.
- Terminal switching was verified on an emulator with and without Termux installed:
  an unconfigured Termux is never activated, and commands fall back to the built-in shell.
