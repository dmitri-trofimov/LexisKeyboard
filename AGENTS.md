# AGENTS.md — Lexis Keyboard

## Workflow & Feature Pipeline

- **Pre-implementation review (`ponytail` `ultra` + mini-spec, non-trivial features):** Read [SPEC.md](SPEC.md) first, apply the global `ponytail` skill in `ultra` mode to challenge the request and push back on any part the need does not justify, and agree on a compact mini-spec (scope, behavior contract, edge cases, invariants) before editing code.
- **Implementation & post-pass (`ponytail` `full`):** Follow the global `ponytail` skill in `full` mode by default — smallest complete change, reuse existing codebase helpers and platform APIs, no unrequested abstractions or bloat. Before finishing, do a quick `ponytail` `full` trim pass over your diff to remove any leftover dead code, wrappers, or duplication.
- **Self code-review (`code-review` skill, non-trivial changes, max 1 pass):** Delegate review of non-trivial diffs to a fresh-context read-only subagent given only `git diff`, `SPEC.md`, and the global `code-review` skill to avoid confirmation bias:
  - Auto-fix all `Critical` and `Major` findings, plus `CONFIRMED` `Minor` findings when the fix is small and local.
  - Skip `PLAUSIBLE` `Minor` and `Nit` items (no defensive bloat; note any real residual risk in 1–2 lines at the end of the reply).
  - Re-run `.\gradlew.bat verify` after fixes and stop — do not enter multi-round review loops (only re-check touched lines if a `Critical`/`Major` fix was non-trivial).
- **Concurrency & async discipline:** Any change touching `Thread`, `Executor`, `WebSocket`, `AudioRecord`, `Handler`, or `ValueAnimator` must include a 1-line thread-ownership/release comment and at least one deterministic unit test for cancellation/race behavior (using injected clocks/posters, no real `Thread.sleep`).
- **Documentation language:** Keep `SPEC.md`, `AGENTS.md`, `README.md`, code comments, and commit messages in English.

## Commands

- **Full verification (required before finishing any change):**
  ```powershell
  .\gradlew.bat verify
  ```
  Runs JVM unit tests (`testDebugUnitTest`), Kotlin compilation with warnings-as-errors, Android Lint with warnings-as-errors (`lintDebug`), debug APK build (`assembleDebug`), manifest/IME/theme/UI-string/API-key checks, and `SPEC.md` hygiene check.
- **Unit tests only:** `.\gradlew.bat :app:testDebugUnitTest`
- **Instrumented smoke tests (connected device/tablet, non-destructive):** `$env:ANDROID_SERIAL="<serial>"; .\gradlew.bat deviceSmokeTest` (or `"-Pserial=<serial>"`; installs via `adb install -r`, runs `am instrument -w`, and uninstalls only `.test` so saved settings, Keystore API key, mic permission, and default IME are preserved — **never** run `connectedDebugAndroidTest` on a daily-driver device because Gradle UTP uninstalls the app on teardown).
- **Build debug APK:** `.\gradlew.bat :app:assembleDebug` -> `app/build/outputs/apk/debug/app-debug.apk`
- **Rebuild offline dictionaries & INT8 Mini-LM assets (only when lexicon/model format changes):** `python tools/build_language_assets.py` -> `app/src/main/assets/{lexicon,minilm}_{en,et,ru}.bin`
- **Auto-install on connected phone:** Whenever a debug APK build finishes (`verify` or `assembleDebug`) and a physical phone is reachable via ADB (including Wireless Debugging — wait 2 seconds and retry once if the ADB daemon just started), always install the APK automatically with `adb install -r app/build/outputs/apk/debug/app-debug.apk` without asking first.

## Non-Negotiable Invariants

1. **Pure Canvas IME (zero UI library overhead):** The input method service (`LexisKeyboardService`, `KeyboardView`, `KeyPopupOverlay`, layout/input engine, offline lexicon/neural prediction engine, Gemini text assistant, and voice dictation panel/transcriber) must stay pure Kotlin + Android SDK (`Canvas`, `View`, `PopupWindow`, `InputMethodService`) with zero Compose, Material, or keyboard library imports.
2. **Companion App UI — Material 3 Expressive + Light & Dark theme:** Every companion app screen (Setup, Settings, and any future screens) must use Jetpack Compose with **Material 3 Expressive** (`MaterialExpressiveTheme`, `MotionScheme.expressive()`, expressive typography/shapes/components) and support **both Light and Dark system themes** with edge-to-edge system bars.
3. **Strict permissions:** Only `android.permission.VIBRATE`, `android.permission.INTERNET`, and `android.permission.RECORD_AUDIO` are allowed in `AndroidManifest.xml`.
4. **Default language is English (with bilingual `EN + ET` suggestions):** Service always initializes to `EN` (`QWERTY`, serving both English and Lazy Estonian predictions) with `RU` (`ЙЦУКЕН`) available via 1-tap `Globe` (only 2 layouts on `Globe`).
5. **No dead touch zones & zero raw-prefix echo:** Every pixel inside a key row maps to a key, and normal typing never echoes the unfinished raw prefix in the 3-slot suggestion strip.
6. **Fixed dark IME & matching dark IME nav bar:** The keyboard canvas and system navigation bar beneath the IME stay in the selected fixed dark theme (`#121212` for Sapphire, `#29323D` for Slate) regardless of system light/dark mode.
7. **Spec sync:** Update `SPEC.md` in the same change whenever user-facing behavior, layouts, timings, or invariants change. Keep `SPEC.md` strictly current-state and free of internal Kotlin type names.

## Agent Semantic Verification Checklist

Before concluding a change, audit modified code against `SPEC.md`:
- Do all 7 layouts (`EN`, `RU`, `EN/RU #1?`, `EN/RU =\<`, `Numpad`) and the `.` `2×8` popup match the spec character-for-character?
- Does the 3-slot suggestion strip follow Yandex center-outward ranking (`[ 2nd | 1st | 3rd ]`), hide remote inline autofill surfaces whenever word suggestions are shown, avoid echoing unfinished raw prefixes, show `«typed»` + Sapphire center pill when auto-correcting, recover early-word typos, and protect English words (`too`, `room`, `tool`) from Estonian diacritics until Estonian sentence context is present?
- Does multi-touch cleanly commit the prior held key when a second pointer goes down, without leaving stuck pressed visuals or dangling popups?
- Are long-press timers, Backspace repeat callbacks, `380 ms` cloud continuation timers/HTTP calls, `✨` proofread calls/animators, voice pulse animators, microphone capture, and WebSocket sessions reliably cancelled/closed on key taps, `ACTION_UP`, `ACTION_CANCEL`, window detach, field switch, and IME dismissal — finalizing any active composing text cleanly?
- Are word suggestions, cloud continuations, `✨` proofreading, and toolbar voice input suppressed on password fields and Numpad (plus email/URI/`NO_SUGGESTIONS` for predictions and `IME_FLAG_NO_PERSONALIZED_LEARNING` for learning/cloud)?
- Does `Backspace` revert 1-tap `✨` proofread / Space autocorrection cleanly and delete surrogate pairs / emojis without leaving unpaired surrogates?
- Do all companion app screens follow exact Material 3 Expressive component, color-role, shape, and motion-spring mappings (`m3-expressive` skill references) and render legibly in both Light and Dark themes (verified proactively against the M3 references and a live device screenshot when connected)?
- Are unit tests deterministic (no real `Thread.sleep` or wall-clock dependencies)?
