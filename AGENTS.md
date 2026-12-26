# AGENTS.md — Lexis Keyboard

## Commands

- **Full verification (required before finishing any change):**
  ```powershell
  .\gradlew.bat verify
  ```
  Runs JVM unit tests (`testDebugUnitTest`), Android Lint with warnings-as-errors (`lintDebug`), debug APK build (`assembleDebug`), manifest permission check, IME UI isolation check, M3 Expressive light/dark theme invariant check, and `SPEC.md` hygiene check.
- **Unit tests only:** `.\gradlew.bat :app:testDebugUnitTest`
- **Build debug APK:** `.\gradlew.bat :app:assembleDebug` -> `app/build/outputs/apk/debug/app-debug.apk`
- **Auto-install on connected phone:** Whenever a debug APK build finishes (`verify` or `assembleDebug`) and a physical phone is reachable via ADB (including Wireless Debugging — wait 2 seconds and retry once if the ADB daemon just started), always install the APK automatically with `adb install -r app/build/outputs/apk/debug/app-debug.apk` without asking first.

## Non-Negotiable Invariants

1. **Pure Canvas IME (zero UI library overhead):** The input method service (`LexisKeyboardService`, `KeyboardView`, `KeyPopupOverlay`, layout/input engine, and voice dictation panel/transcriber) must stay pure Kotlin + Android SDK (`Canvas`, `View`, `PopupWindow`, `InputMethodService`) with zero Compose, Material, or keyboard library imports.
2. **Companion App UI — Material 3 Expressive + Light & Dark theme:** Every companion app screen (Setup, Settings, and any future screens) must use Jetpack Compose with **Material 3 Expressive** (`MaterialExpressiveTheme`, `MotionScheme.expressive()`, expressive typography/shapes/components) and support **both Light and Dark system themes** with edge-to-edge system bars.
3. **Strict permissions:** Only `android.permission.VIBRATE`, `android.permission.INTERNET`, and `android.permission.RECORD_AUDIO` are allowed in `AndroidManifest.xml`.
4. **Default language is English:** Service always initializes to `EN` (`QWERTY`) with `RU` (`ЙЦУКЕН`) available via the Globe key.
5. **No dead touch zones:** Every pixel inside a key row maps to a key.
6. **Fixed dark IME & dark IME nav bar:** The keyboard canvas and system navigation bar beneath the IME stay `#121212` regardless of system light/dark mode.
7. **Spec sync:** Update `SPEC.md` in the same change whenever user-facing behavior, layouts, timings, or invariants change. Keep `SPEC.md` strictly current-state and free of internal Kotlin type names.

## Agent Semantic Verification Checklist

Before concluding a change, audit modified code against `SPEC.md`:
- Do all 7 layouts (`EN`, `RU`, `EN/RU #1?`, `EN/RU =\<`, `Numpad`) and the `.` `2×8` popup match the spec character-for-character?
- Does multi-touch cleanly commit the prior held key when a second pointer goes down, without leaving stuck pressed visuals, dangling popups, or unintended voice activation?
- Are long-press timers, Backspace repeat callbacks, voice pulse animators, microphone capture, and WebSocket sessions reliably cancelled/closed on `ACTION_UP`, `ACTION_CANCEL`, window detach, field switch, and IME dismissal — finalizing any active composing text cleanly?
- Is space-bar voice input hidden and disabled on password fields, Numpad, and when toggled off in Settings?
- Does `Backspace` delete surrogate pairs / emojis cleanly without leaving unpaired surrogates?
- Do all companion app screens follow exact Material 3 Expressive component, color-role, shape, and motion-spring mappings (`m3-expressive` skill references) and render legibly in both Light and Dark themes (verified proactively against the M3 references and a live device screenshot when connected)?
- Are unit tests deterministic (no real `Thread.sleep` or wall-clock dependencies)?
