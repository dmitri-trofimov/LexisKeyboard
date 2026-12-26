# Lexis Keyboard — Specification

## 1. Overview

**Lexis Keyboard** (`dev.vibecoder.lexiskeyboard`) is a standalone Android Input Method Editor (`InputMethodService`) with a pure Kotlin + Canvas keyboard engine (zero third-party UI dependencies in the IME) and a companion app built with Material 3 Expressive supporting both Light and Dark themes. The IME replicates the fixed dark visual style, exact 5-row geometry, English/Russian layouts, symbol pages, numpad, and long-press popups of the user's Yandex Keyboard configuration, without a top bar, suggestions, autocorrection, or voice input.

## 2. Visual Palette & Geometry

### Fixed Dark Theme
The keyboard always renders in its fixed dark theme regardless of Android system light/dark mode, and colors the system navigation bar beneath the keyboard `#121212`.

| Element | Default Color | Pressed Color | Label / Icon Color |
| :--- | :--- | :--- | :--- |
| Keyboard canvas & system navigation bar | `#121212` | — | — |
| Primary character, symbol, and numpad digit keys | `#323439` | `#26282C` | `#F0F2F6` |
| Top digit row (`1–0`) and numpad top symbol row | `#25272B` | `#1C1E21` | `#BEC4D0` |
| Punctuation (`,`, `.`) and numpad operator (`+`, `-`, `*`, `/`, `=`) keys | `#272A30` | `#1D2025` | `#D5DAE4` |
| Bottom language space bar | `#1F2E4D` | `#17233B` | `#B0C7F5` |
| Modifier keys (`Shift`, `Backspace`, `#1?`, `ABC`, `Globe`, `12/34`, `=\<`, numpad space) | `#1D2026` | `#15181D` | `#9EB2D6` |
| `Enter` action key | `#4169E1` | `#3154C2` | `#FFFFFF` |
| Secondary corner hint label | — | — | `#7C818C` |
| Tap preview bubble & long-press popup background / border | `#323439` / `#1D2026` | — | `#F0F2F6` |
| Long-press popup active/selected cell | `#2A3F6B` | — | `#F0F2F6` |

### 5-Row Geometry (No Top Bar)
- Total keyboard height in portrait: `285 dp` (matching the 5-row keypad height on a `420 dpi` display without the `43.4 dp` top bar, keeping all 5 key rows at the exact same vertical coordinates from the bottom edge).
- Top and bottom outer padding: `4.6 dp` each.
- Row heights: rows 1–4 are `47.2 dp`; row 5 (bottom row) is `51.8 dp`.
- Vertical gap between rows: `8.8 dp`.
- Key corner radius: `6.1 dp`.
- Horizontal side margin: `2.3 dp` (except English row 3 `a–l`, which is inset `22.5 dp` on both sides).
- Horizontal gap between keys: `3.8 dp`–`4.6 dp` (wider `8.0 dp` flanking gap next to Shift/Backspace on English row 4).
- Key hit-testing partitions the full width and height of each row between neighboring keys so gaps between keys contain zero dead zones.
- Typography scale (density-based `dp`, calibrated to match Yandex Keyboard at `110%` font scale for both English and Russian): lowercase letters `27.5 dp`, uppercase letters `26.0 dp`, digits `25.3 dp`, numpad digits `30.0 dp`, modifier text (`#1?`, `ABC`, `=\<`) `18.5 dp`, space bar label `15.5 dp`, corner hints `12.5 dp`.
- Display density is read dynamically and geometry is recalculated on configuration changes so switching displays (e.g., connecting/disconnecting Android Auto) cannot freeze stale metrics.

## 3. Layouts & Symbols

### Default Language & Switching
- Registers a single universal ASCII-capable IME subtype (`mul`, `overridesImplicitlyEnabledSubtype="true"`) so Android's input method picker shows one clean **Lexis Keyboard** entry without per-language duplicates while remaining eligible for password/ASCII fields.
- Default language on service initialization is **English** (`QWERTY`).
- Tapping the left-hand **Globe** key toggles between **English** and **Russian** (`ЙЦУКЕН`) and stays in letter mode.
- The space bar displays the active language name (`English` or `Русский`) with no microphone icon.

### English Letters (`QWERTY`)
- Row 1 (10): `1 2 3 4 5 6 7 8 9 0`
- Row 2 (10): `q w e r t y u i o p`
- Row 3 (9): `a(@)` `s(#)` `d($; ₽)` `f(%)` `g(&)` `h(-)` `j(+)` `k(()` `l())`
- Row 4 (9): `[Shift]` `z(*)` `x(")` `c(')` `v(:)` `b(;)` `n(!)` `m(?)` `[Backspace]`
- Row 5 (6): `[#1?]` `[Globe]` `[,]` `[English]` `[.]` `[Enter]`

### Russian Letters (`ЙЦУКЕН`)
- Row 1 (10): `1 2 3 4 5 6 7 8 9 0`
- Row 2 (11): `й ц у к е(ё, é) н г ш щ з х`
- Row 3 (11): `ф(@)` `ы(#)` `в(₽; $)` `а(%)` `п(&)` `р(-)` `о(+)` `л(()` `д())` `ж(/)` `э(~)`
- Row 4 (11): `[Shift]` `я(*)` `ч(")` `с(')` `м(:)` `и(;)` `т(!)` `ь(ъ)` `б(?)` `ю(_)` `[Backspace]`
- Row 5 (6): `[#1?]` `[Globe]` `[,]` `[Русский]` `[.]` `[Enter]`

### Symbols Page 1 (`#1?`)
- Row 1 (10): `1 2 3 4 5 6 7 8 9 0`
- Row 2 (10): `\ < > « » { } [ ] =`
- Row 3 (10): `&(§)` `#(№)` `$(₽)`/`₽($)` `%(‰)` `_(-)` `-(—)` `+(±)` `((‹)` `)(›)` `/(\)` (currency primary is `$` in English and `₽` in Russian, with the other on long-press)
- Row 4 (10): `[=\<]` `@(~)` `*(…)` `"(“, ”)` `'(’, ‘, `)` `:({)` `;(})` `!(¡)` `?(¿)` `[Backspace]`
- Row 5 (6): `[ABC]` `[12/34]` `[,]` `[English/Русский]` `[.]` `[Enter]`

### Symbols Page 2 (`=\<`)
- Row 1 (10): `1 2 3 4 5 6 7 8 9 0`
- Row 2 (10): `&(§)` `#(№)` `$(₽)`/`₽($)` `%` `_(-)` `"(«)` `'(»)` `((‹)` `)(›)` `/(\)`
- Row 3 (10): `× ÷ ^ √ Δ -(—) +(±) <(≤) >(≥) =(≠)`
- Row 4 (10): `[#1?]` `α(π)` `°(∅)` `•(©, ®, ™)` `|` `{` `}` `[` `]` `[Backspace]`
- Row 5 (6): `[ABC]` `[12/34]` `[,]` `[English/Русский]` `[.]` `[Enter]`

### Numpad (`12/34`)
Accessible manually via the `12/34` key from Symbols pages, and selected automatically when an input field requests `TYPE_CLASS_NUMBER` or `TYPE_CLASS_PHONE`:
- Row 1 (8): `( ) < > ≈ ≠ % ‰`
- Row 2 (5): `+ [1] [2] [3] -`
- Row 3 (5): `* [4] [5] [6] [Space ␣]`
- Row 4 (5): `/ [7] [8] [9] [Backspace]`
- Row 5 (7): `[ABC] [#1?] [,] [0] [.] [=] [Enter]`

### Period Long-Press Grid
Long-pressing `.` opens a `2×8` popup grid directly above the key:
- Top row: `& % + " - : ' @`
- Bottom row: `; / ( ) # ! , ?`

## 4. Input Behavior & Touch Contracts

- **Shift, Caps Lock & Auto-Capitalization:**
  - Single tap from lowercase enters one-shot uppercase (`Shift`), displayed as a filled white upward arrow; committing any letter automatically returns to lowercase.
  - Double-tapping `Shift` within `300 ms` (from lowercase or from an active auto-shift) locks `Caps Lock`, displayed as a filled white upward arrow with an underline bar; tapping `Shift` again returns to lowercase.
  - Uppercase letters render uppercase primary labels and uppercase letter hints (`Ё`, `Ъ`).
  - **Auto-capitalization** (enabled by default, configurable in Settings): when enabled, inspects the target field's `EditorInfo.inputType` capitalization flags (`TYPE_TEXT_FLAG_CAP_SENTENCES`, `TYPE_TEXT_FLAG_CAP_WORDS`, `TYPE_TEXT_FLAG_CAP_CHARACTERS`) while suppressing passwords, email addresses, URIs, filters, phonetic fields, and non-text fields. In sentence mode, one-shot `Shift` activates automatically at the start of a field, after a newline (`\n`), and after `.`, `!`, `?`, or `…` (optionally followed by closing quotes/brackets) plus at least one space, including after opening quotes/brackets at those boundaries. Auto-shift recalculates live on typing, `Backspace`, cursor moves, language switches (`Globe` preserves active auto-shift), and returning from symbol pages; tapping `Shift` once dismisses auto-shift at the current cursor position, and `Caps Lock` is never downgraded automatically.
- **No text rewriting or predictions:** No double-space period, no `--` smart dash, no spacebar cursor movement, no swipe typing, no autocorrection, and no suggestions.
- **Multi-touch:** Pressing a second key with another finger while a first character key is still held down immediately commits the first key and activates the second key.
- **Popups:**
  - Pressing a character/digit key displays a floating preview bubble above the key.
  - Holding a key with alternate characters for `280 ms` transitions the popup into an interactive character picker; sliding the finger selects the highlighted cell and lifting commits it.
- **Backspace repeat:** Holding `Backspace` deletes immediately on press, waits `400 ms`, then repeats every `50 ms`, deleting whole Unicode grapheme/surrogate pairs cleanly (including emojis).
- **Contextual Enter:** Inspects `EditorInfo.imeOptions` and renders the appropriate icon (`Enter ↵`, `Search 🔍`, `Go/Next →`, `Send ➤`, `Done ✓`), invoking the editor action or inserting `\n` when multiline / `IME_FLAG_NO_ENTER_ACTION` is set.
- **Haptic feedback:** Triggers system keyboard tap vibration on key press (`ACTION_DOWN`). Sound is off.

## 5. Companion App, Settings & Permissions

### Companion App Design Invariants
- **Material 3 Expressive:** All companion app screens use Material 3 Expressive (expressive motion physics, flexible top app bars, emphasized typography, and shape-morphing controls).
- **Light & Dark Theme Support:** All companion app screens automatically adapt to the Android system Light and Dark theme with edge-to-edge system bar styling, using Dynamic Color on Android 12+ (`API 31+`) and an accessible Sapphire-seeded Light/Dark static color scheme fallback on Android 8–11 (`API 26–30`).

### Launcher Setup Screen
- Displays a medium flexible top app bar titled *Lexis Keyboard* with a trailing filled-tonal **Settings** icon button that opens the Settings screen.
- Shows a live enabled/selected status card, *Enable Lexis Keyboard* (opens `ACTION_INPUT_METHOD_SETTINGS`) and *Select Lexis Keyboard* (opens the system IME picker) buttons, and a single sentence-capitalized test text input field.

### Settings Screen
- Accessible both from the setup screen's top app bar **Settings** button and from Android System Keyboard Settings (registered as the IME's `settingsActivity`).
- Displays a medium flexible top app bar titled *Settings* with a leading back navigation button and a **Typing** section containing the **Auto-capitalization** toggle (*Capitalize the first letter of each sentence*, enabled by default, persisted via `SharedPreferences` and applied immediately to the active IME).

### Permissions Invariant
- Only `android.permission.VIBRATE` is declared. No network, microphone, storage, or contact permissions are permitted.
