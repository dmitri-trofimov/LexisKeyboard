# AGENTS.md — Android Keyboard

## Commands

- **Full verification (required before finishing any change):**
  ```powershell
  .\gradlew.bat verify
  ```
  Runs JVM unit tests (`testDebugUnitTest`), Android Lint with warnings-as-errors (`lintDebug`), debug APK build (`assembleDebug`), manifest permission check, and `SPEC.md` hygiene check.
- **Unit tests only:** `.\gradlew.bat :app:testDebugUnitTest`
- **Build debug APK:** `.\gradlew.bat :app:assembleDebug` -> `app/build/outputs/apk/debug/app-debug.apk`

## Non-Negotiable Invariants

1. **Zero third-party UI dependencies:** Pure Kotlin + Android SDK (`Canvas`, `View`, `PopupWindow`, `InputMethodService`). Do not add Compose, AppCompat, Material, or keyboard libraries.
2. **Strict permissions:** Only `android.permission.VIBRATE` is allowed in `AndroidManifest.xml`.
3. **Default language is English:** Service always initializes to `EN` (`QWERTY`) with `RU` (`ЙЦУКЕН`) available via the Globe key.
4. **No dead touch zones:** Every pixel inside a key row maps to a key.
5. **Fixed dark theme & dark nav bar:** Keyboard background and system navigation bar stay `#121212` regardless of system light/dark mode.
6. **Spec sync:** Update `SPEC.md` in the same change whenever user-facing behavior, layouts, timings, or invariants change. Keep `SPEC.md` strictly current-state and free of internal Kotlin type names.

## Agent Semantic Verification Checklist

Before concluding a change, audit modified code against `SPEC.md`:
- Do all 7 layouts (`EN`, `RU`, `EN/RU #1?`, `EN/RU =\<`, `Numpad`) and the `.` `2×8` popup match the spec character-for-character?
- Does multi-touch cleanly commit the prior held key when a second pointer goes down, without leaving stuck pressed visuals or dangling popups?
- Are long-press timers and Backspace repeat callbacks reliably cancelled on `ACTION_UP`, `ACTION_CANCEL`, window detach, and layout switches?
- Does `Backspace` delete surrogate pairs / emojis cleanly without leaving unpaired surrogates?
- Are unit tests deterministic (no real `Thread.sleep` or wall-clock dependencies)?
