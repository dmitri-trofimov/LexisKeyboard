<div align="center">

<img src="docs/assets/logo.svg" width="96" height="96" alt="Lexis Keyboard logo" />

# Lexis Keyboard

**A pure-Canvas Android keyboard with an on-device DAWG + INT8 neural language model, bilingual English + "Lazy Estonian" auto-diacritics, Russian ЙЦУКЕН, and optional BYOK Gemini AI.**

[![CI](https://github.com/dmitri-trofimov/LexisKeyboard/actions/workflows/ci.yml/badge.svg)](https://github.com/dmitri-trofimov/LexisKeyboard/actions/workflows/ci.yml)
[![Latest Release](https://img.shields.io/github/v/release/dmitri-trofimov/LexisKeyboard?label=release&color=4169E1)](https://github.com/dmitri-trofimov/LexisKeyboard/releases)
[![Android](https://img.shields.io/badge/Android-8.0%2B%20(API%2026)-3DDC84?logo=android&logoColor=white)](app/build.gradle.kts)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.2-7F52FF?logo=kotlin&logoColor=white)](build.gradle.kts)
[![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg)](LICENSE)

<br />

<img src="docs/assets/keyboard-showcase.png" alt="Lexis Keyboard EN + Lazy Estonian and Russian ЙЦУКЕН showcase" width="100%" />

</div>

---

## Why Lexis Keyboard?

Most Android keyboards trade away responsiveness, privacy, or multilingual ergonomics. Lexis Keyboard was engineered from scratch around three constraints:

1. **Zero UI framework overhead in the IME.** The entire keyboard, suggestion strip, clipboard history, long-press popups, and voice panel render on a pure Kotlin + Android `Canvas` — zero Jetpack Compose or Material views in the typing hot path (enforced automatically by Gradle).
2. **Three languages on two layouts.** English (`QWERTY`) serves both English and **"Lazy Estonian"** simultaneously — type plain ASCII (`sunnipaev`, `aitah`, `oismae`) and diacritics restore automatically, while English homographs (`too`, `room`, `tool`) stay protected until Estonian context appears. One tap on `Globe` switches to Russian (`ЙЦУКЕН`).
3. **Offline-first intelligence, optional BYOK cloud AI.** Predictions, spatial autocorrection, morphological completion, and next-word ranking run 100% on-device. Bringing your own Google AI Studio key unlocks Gemini Live streaming voice dictation, pause-triggered phrase continuations, and one-tap `✨` proofreading — encrypted via Android Keystore (`AES-256-GCM`).

---

## Engineering Highlights

### Pure-Canvas IME & Adaptive Ergonomics
- **7 custom layouts:** English `QWERTY`, Russian `ЙЦУКЕН`, localized Symbols Pages 1 & 2 (`#1?`, `=\<`), Numpad (`12/34`), and a `2×8` punctuation grid on `.` long-press.
- **Zero dead touch zones & adaptive geometry:** Every pixel inside a key row maps deterministically to a key. Metrics adapt dynamically across phones (`< 600 dp`), portrait tablets, landscape tablets, and 3 height presets (*Compact* `0.90×`, *Normal* `1.00×`, *Tall* `1.12×`) with optical `x-height` glyph centering.
- **Overlay Glide top toolbar:** A permanent right-anchored tools capsule (`⚙`, `✨`, Clipboard History, `🎙`) collapses to a `( ‹ )` pill while typing or showing system autofill, and glides leftward with Material 3 Emphasized easing without losing composing state.
- **Yandex-style 3-slot suggestion strip:** Center-outward ranking (`[ 2nd | 1st | 3rd ]`), zero raw-prefix echo during normal typing, Sapphire center pill + `«typed»` literal escape on auto-correct, phantom space absorption, and 1-tap `Backspace` revert.

### 3-Layer Hybrid Prediction & On-Device Neural LM
- **Layer 1 — Memory-mapped two-tier `LEX1` lexicons:**
  - *Tier 1 Frequency Core:* `150k` Russian, `110k` English, and `110k` Estonian words with A*-pruned Trie, word bigrams/trigrams, and a mid/tail character 3-gram rescue index.
  - *Tier 2 Morphological Surface DAWG:* Minimized surface automaton covering millions of inflected, compound, technical, and colloquial forms (OpenCorpora/Zaliznyak paradigms, multi-stage Hunspell PFX+SFX, Wiktionary).
  - *Early-Typo Immunity & OOV Guard:* Combines continuous 2D `(x, y)` spatial touch-distance costs with full-word Damerau-Levenshtein search (no first-letter lock-in — recovers `калвиату → клавиатура`, `лвиатур → клавиатура`, `оаботает → работает`) and a character 4-gram phonotactic OOV guard so cleanly tapped novel words are not overwritten.
- **Layer 2 — On-device `INT8` Weight-Tied GRU (`MLM1`):**
  - Hybrid vocabulary `V = 32,768` (`24,576` whole words + `8,192` Unigram-Viterbi subwords & grammatical endings, `D = 160`, `H = 256`) trained with dual-view subword dropout in [`tools/build_language_assets.py`](tools/build_language_assets.py) so rare/OOV stems still predict inflected continuations instead of collapsing to `<UNK>`.
- **Layer 3 — Optional BYOK Gemini AI:**
  - **Voice Dictation:** Streams `16 kHz` mono `PCM16` frames (`40 ms`) over WebSocket to `gemini-transcribe-live-1` (`Smart` or `Verbatim` modes) with `2.0 s` pre-handshake audio buffering and live composing hypotheses.
  - **Pause Continuations:** `380 ms` idle debounce queries `gemini-3.1-flash-lite` (`thinkingLevel: minimal`), cancelled immediately on any keypress or cursor move.
  - **`✨` One-Tap Proofread:** Fixes typos, punctuation, Russian `ё`, and Estonian diacritics via `gemini-3.6-flash` with single-tap `↶` / `Backspace` undo.

### System Integration, Security & Companion App
- **Direct Boot aware (`directBootAware="true"`):** Works on the lock screen before first unlock using Device-Protected preferences, then seamlessly attaches credential-encrypted preferences, personal dictionary memory, and clipboard on `ACTION_USER_UNLOCKED`.
- **Android 11+ Inline Autofill & RAM-Only Clipboard:** Renders system password/passkey/OTP autofill chips cleanly alongside the Quick-Paste capsule; Mini-Clipboard History keeps up to 10 items in process RAM only and skips `EXTRA_IS_SENSITIVE` clips.
- **Strict 3-permission surface:** Only `VIBRATE`, `INTERNET`, and `RECORD_AUDIO` — verified in CI.
- **Material 3 Expressive Companion App:** Jetpack Compose UI supporting Light & Dark themes, Dynamic Color (Android 12+), edge-to-edge bars, height presets, and an integrated `Test` bottom sheet.

---

## Architecture

```mermaid
flowchart LR
    Touch["Touch Input (x, y)"] --> Layout["LayoutEngine & SpatialTouchModel"]
    Layout --> Session["TypingSessionController"]

    subgraph Offline["On-Device Engine (Background Loaded, mmap)"]
        L1["LEX1: Tier-1 Trie + N-grams\n+ Tier-2 Morphological DAWG\n+ 4-gram Phonotactic Guard"]
        L2["MLM1: INT8 Weight-Tied GRU\n(24.5k words + 8.2k subwords)"]
        PD["PersonalDictionary\n(2nd-use promotion + bigrams)"]
    end

    subgraph Cloud["Optional BYOK Gemini (Keystore AES-GCM)"]
        G1["gemini-3.1-flash-lite\n(380 ms continuations)"]
        G2["gemini-3.6-flash\n(✨ proofread)"]
        G3["gemini-transcribe-live-1\n(WebSocket PCM16 voice)"]
    end

    Session --> Offline
    Session -. "Eligible & non-incognito" .-> Cloud
    Offline --> Strip["3-Slot Suggestion Strip & Auto-Correct"]
    Cloud --> Strip
    Strip --> Canvas["Pure-Canvas KeyboardView + ImeRootView"]
    Autofill["Android 11+ Inline Autofill"] --> Canvas
    Clip["RAM ClipboardController"] --> Canvas
```

---

## By the Numbers

| Metric | Value |
| :--- | :--- |
| **App code + Compose M3 UI + resources (R8 release)** | **~1.5 MB** (`58.2 MB` total APK incl. 6 uncompressed mmap `.bin` packs) |
| **Offline language assets (`app/src/main/assets`)** | `lexicon_{en,et,ru}.bin` (`39.6 MB`) + `minilm_{en,et,ru}.bin` (`17.2 MB`) |
| **Core Kotlin files (IME + Companion)** | `26` files (`0` Compose/Material imports in IME core) |
| **Deterministic JVM unit tests** | `57` tests across `8` test suites |
| **Automated Gradle invariant gates** | `5` custom checks (`verify` task) |
| **Manifest permissions** | `3` (`VIBRATE`, `INTERNET`, `RECORD_AUDIO`) |

---

## Spec-Driven Verification & Guardrails

Every change is gated by a single command that runs unit tests, zero-warnings Android Lint, APK assembly, and five custom architectural invariant tasks defined in [`app/build.gradle.kts`](app/build.gradle.kts):

```bash
./gradlew verify
```

| Verification Gate | What It Enforces |
| :--- | :--- |
| `testDebugUnitTest` | All 57 deterministic JVM tests (layout, spatial autocorrect, DAWG/GRU prediction, Lazy Estonian, Direct Boot, clipboard, voice/AI lifecycles) |
| `lintDebug` | Android Lint with `warningsAsErrors = true` |
| `checkImeUiIsolation` | Zero `androidx.compose.*` or `com.google.android.material.*` imports across all 23 IME core files |
| `checkManifestPermissions` | Fails the build if any permission outside `VIBRATE`, `INTERNET`, `RECORD_AUDIO` is declared |
| `checkImeMetadata` | Verifies `supportsInlineSuggestions="true"` and `directBootAware="true"` |
| `checkAppThemeInvariants` | Verifies Material 3 Expressive (`MaterialExpressiveTheme`, `MotionScheme.expressive()`) + Light/Dark dynamic color support |
| `checkSpecHygiene` | Keeps [`SPEC.md`](SPEC.md) current-state only and free of leaked internal Kotlin symbol names |

---

## Build & Run

### Prerequisites
- JDK 17+
- Android SDK (`compileSdk 37`, `minSdk 26`)

### Quick Start

```bash
git clone https://github.com/dmitri-trofimov/LexisKeyboard.git
cd LexisKeyboard

# Run full verification suite + build debug APK
./gradlew verify

# Install on a connected Android device
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Prebuilt offline dictionaries and `INT8` GRU models are committed under `app/src/main/assets/` so the project compiles and runs out of the box.

### Release Build (R8 + Optional Signing)

```bash
# Unsigned R8-shrunk release APK
./gradlew :app:assembleRelease

# Signed release APK (provide keystore via environment variables)
LEXIS_KEYSTORE_PATH=/path/to/release.jks \
LEXIS_KEYSTORE_PASSWORD=... \
LEXIS_KEY_ALIAS=... \
LEXIS_KEY_PASSWORD=... \
./gradlew :app:assembleRelease
```

### Rebuilding Offline Language Packs (Optional)

The full linguistic compilation & PyTorch `INT8` quantization pipeline lives in [`tools/build_language_assets.py`](tools/build_language_assets.py):

```bash
pip install -r tools/requirements.txt
# Place open linguistic corpora in build/corpora/ (or set LEXIS_CORPORA_DIR)
python tools/build_language_assets.py
```

---

## Documentation & Attribution

- **[SPEC.md](SPEC.md)** — Complete behavioral, visual, layout, and engine specification
- **[AGENTS.md](AGENTS.md)** — Engineering invariants and verification checklist
- **[THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)** — Open-source libraries and linguistic corpus attributions
- **[LICENSE](LICENSE)** — MIT License
