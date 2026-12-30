<div align="center">

<img src="docs/assets/flowlite_banner.jpg" alt="FlowLite — Offline-First Android Voice Dictation" width="100%" />

# FlowLite v3.1

**A native, offline-first Android voice dictation app inspired by Wispr Flow.**  
Built in **Kotlin + Material 3** with on-device **Whisper (`sherpa-onnx` int8)**, a **`TYPE_ACCESSIBILITY_OVERLAY` floating bubble**, automatic pause detection, and a **10-stage deterministic cleanup pipeline**.

[![Platform](https://img.shields.io/badge/Android-API%2026–35-3DDC84?style=for-the-badge&logo=android&logoColor=white)](https://developer.android.com)
[![Language](https://img.shields.io/badge/Kotlin-Native-7F52FF?style=for-the-badge&logo=kotlin&logoColor=white)](https://kotlinlang.org)
[![Engine](https://img.shields.io/badge/Whisper-sherpa--onnx%202.0.4-0EA5E9?style=for-the-badge)](https://github.com/k2-fsa/sherpa-onnx)
[![Privacy](https://img.shields.io/badge/Strict%20Offline-Zero%20Cloud%20Default-10B981?style=for-the-badge)](#privacy--security)
[![ABI](https://img.shields.io/badge/ABI-arm64--v8a-6366F1?style=for-the-badge)](#build--adb-install)
[![Tests](https://img.shields.io/badge/Unit%20Tests-26%2F26%20Passing-22C55E?style=for-the-badge)](#verification)

</div>

---

## Screenshots (Live Android 15 · `arm64-v8a`)

| Flow Home & Dashboard | Live Floating Bubble | Cleanup Studio |
| :---: | :---: | :---: |
| <img src="docs/assets/screen_flow_hero.png" width="240" alt="FlowLite Home" /> | <img src="docs/assets/screen_floating_bubble.png" width="240" alt="FlowLite Floating Bubble" /> | <img src="docs/assets/screen_cleanup_studio.png" width="240" alt="FlowLite Cleanup Studio" /> |
| **Offline Model Manager** | **Per-App Tone Profiles** | **Privacy & Engine Settings** |
| <img src="docs/assets/screen_models.png" width="240" alt="FlowLite Models" /> | <img src="docs/assets/screen_styles.png" width="240" alt="FlowLite Styles" /> | <img src="docs/assets/screen_settings.png" width="240" alt="FlowLite Settings" /> |

> *Captured live on Android 15 (`redroid15_arm64`, API 35, `720×1280`) with zero crashes. Hero banner generated with Nano Banana 3.*

---

## Architecture

```mermaid
flowchart LR
    A["Microphone (16 kHz PCM)"] --> B["AudioChunker<br/>(≤28 s silence split)"]
    B --> C["VoiceAutoStopDetector<br/>(1.0s / 1.6s / 2.0s pause)"]
    C --> D["EngineRouter"]
    D --> D1["Whisper Offline<br/>(sherpa-onnx int8)"]
    D --> D2["Android SpeechRecognizer<br/>(Fallback)"]
    D --> D3["Optional Cloud STT<br/>(OFF by default)"]
    D1 & D2 & D3 --> E["DictationProcessor<br/>(10-stage cleanup)"]
    E --> F["FlowAccessibilityService<br/>(ACTION_SET_TEXT / safe paste)"]
```

---

## Key Features

| Module | What It Does |
| :--- | :--- |
| **Floating Bubble** | Native `TYPE_ACCESSIBILITY_OVERLAY` (**no `SYSTEM_ALERT_WINDOW` permission required**). Tap orb to start, **✓** to insert, **✕** to discard, drag + snap, long-press to cycle engine, optional **Hold-to-Talk**, and **auto-stop after pause** (`1.0s` / `1.6s` / `2.0s`). |
| **Secondary Keyboard** | Full `FlowImeService` input method wired to the same `EngineRouter`, with clipboard fallback if `commitText()` returns `false`. |
| **Speech Engines** | **Whisper Offline (`sherpa-onnx` 2.0.4 int8)** default · **Android `SpeechRecognizer`** automatic fallback · **Optional OpenAI-compatible Cloud** (AES-256-GCM Keystore encrypted, **OFF by default**). |
| **Model Manager** | On-demand download with **SHA-256 verification** & resumable `.part` files: `whisper-base-int8` (~153 MB, EN) and `whisper-small-int8` (~358 MB, EN + Kannada). Zero model weights bundled in the APK. |
| **10-Stage Cleanup** | Guarded backtrack/self-correction (`"three thirty pm no actually 4 pm"` → `"4 pm"`), filler & stutter removal, spoken punctuation (`"trial period"` preserved), lists, **numbers as digits** (years, times, phones, decimals), personal dictionary, voice snippets, Kannada-English pass-through, and **Command Mode**. |
| **Tone Profiles** | **Balanced**, **Casual**, **Professional**, and **Developer** (preserves code casing, `snake_case`, `camelCase`, `kebab-case`). |
| **Safety & Lifecycle** | Blocks password/PIN/OTP fields & banking/UPI apps (rechecked at insert time), discards audio if focused app changes mid-dictation, handles calls, audio focus loss, BT mic routing, screen-off cancel, and low memory. |

---

## Privacy & Security

- **Strict Offline Switch:** Single `NetworkGuard` gate blocks every outbound socket (model downloads, cloud STT, cloud Command Mode).
- **Zero Secrets in Repo:** Signing keystores (`keystore/`, `*.jks`, `keystore.properties`) and `local.properties` are gitignored. User cloud API keys live in **Android Keystore (`AES-256-GCM`)**.
- **Safe Clipboard Restore:** Uses a unique `FlowLite-<nanotime>` clip label and only restores the previous clipboard if the user did not copy something else during paste.
- **Minimal Permissions:** `RECORD_AUDIO`, `VIBRATE`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_MICROPHONE`, `POST_NOTIFICATIONS`, `INTERNET` (gated by `NetworkGuard`). **`SYSTEM_ALERT_WINDOW` removed in v3.1.**

---

## Build & ADB Install

> **Target Device:** Redmi Note 14 Pro+ 5G (Android 14/15, Xiaomi HyperOS, `arm64-v8a`)  
> **Personal Use via ADB:** On Android 14/15 in India, Google Play Protect's Enhanced Fraud Protection blocks file-manager sideloads containing `BIND_ACCESSIBILITY_SERVICE`. Install over **ADB** instead.

```bash
# 1. Run unit tests & build signed release APK
gradle testDebugUnitTest assembleRelease --no-daemon

# 2. Install over USB or Wireless Debugging
adb install -r app/build/outputs/apk/release/app-release.apk
```

### On-Phone HyperOS Setup
1. Open **FlowLite** → complete the onboarding checklist (**Microphone**, **Notifications**, **Accessibility**).
2. Set **Battery Saver → Unrestricted** and enable **HyperOS Autostart** so Xiaomi keeps the bubble alive.
3. Open **Models** → download **Whisper Base (int8)** for English and **Whisper Small (int8)** for Kannada.
4. *(Optional)* To enable Cloud STT/Cleanup: open **Set**, turn off **Strict Offline**, enter an HTTPS OpenAI-compatible base URL + API key, and toggle on.

---

## Verification

| Check | Result |
| :--- | :--- |
| **Unit Tests** | **26/26 passed** (`0` failures, `0.259 s`) — includes 35 must-not-change idioms, 5 number idioms, 2× 60s `AudioChunker` tests, `StrictOfflineException`, 4 `VoiceAutoStopDetector` tests, and spoken-time backtrack regression test |
| **APK Build & Signing** | `BUILD SUCCESSFUL` · **28 MB** signed release APK (`v2: true`, `v3: true`, `arm64-v8a`) |
| **Android 15 Live Check** | All 6 tabs, live `TYPE_ACCESSIBILITY_OVERLAY` bubble, `FlowOverlayService` (`types=0x80`), `FlowImeService`, Dict add, Style persistence, Strict Offline toggle — **0 crashes**, **~84.3 MB PSS** |
| **Physical Device (`UNVERIFIED`)** | Real mic room-noise pause timing, Snapdragon 7s Gen 3 stop-to-insert latency (`< 1.5s` target), WhatsApp/Gmail/Chrome/Notes real-app insertion, Kannada real voice, BT mic, incoming call, and HyperOS 3 Autostart survival |

---

## Project Structure

```text
FlowLiteAndroid/
├── app/
│   ├── libs/sherpa-onnx-static-link-onnxruntime-2.0.4.aar   # Official k2-fsa v2.0.4 (arm64-v8a)
│   └── src/
│       ├── main/java/com/flowlite/app/
│       │   ├── engine/       # DictationProcessor, NumberFormatter, CommandMode
│       │   ├── security/     # NetworkGuard, SecretVault (AES-256-GCM)
│       │   ├── service/      # FlowAccessibilityService, FlowOverlayService, FlowImeService
│       │   ├── speech/       # WhisperOfflineEngine, AudioChunker, VoiceAutoStopDetector, ModelManager
│       │   ├── data/         # FlowStore, models, dictionary & snippets
│       │   └── ui/           # MainActivity (Material 3 dark UI, 6-tab pill nav)
│       └── test/java/com/flowlite/app/
│           └── DictationProcessorTest.kt
└── docs/assets/              # Nano Banana 3 hero banner + live Android 15 screenshots
```

---

## Known Limits

- `sherpa-onnx` Whisper is an encoder-decoder model; live partials run via periodic windowed decoding (tail 10s), not true token-level streaming. You can turn live partials off in Settings for the fastest stop-to-insert.
- `whisper-small-int8` gives noticeably better Kannada accuracy than `base`, but CPU latency on mid-range `arm64` chips may exceed `1.5s` on longer clips.
- Official `sherpa-onnx-static-link-onnxruntime-2.0.4.aar` SHA-256: `0a8a733aeec4da28f0a22375606ee1c7d8b9c7125babd707a9a0d4e3a3975087`.

---

<div align="center">
  <sub>Personal local-first Android tool · Native Kotlin · Zero web wrappers · Built with ❤️</sub>
</div>
