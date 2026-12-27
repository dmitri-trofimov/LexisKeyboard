# Lexis Keyboard — Specification

## 1. Overview

**Lexis Keyboard** (`dev.vibecoder.lexiskeyboard`) is a standalone Android Input Method Editor (`InputMethodService`) with a pure Kotlin + Canvas keyboard engine (zero third-party UI dependencies in the IME) and a companion app built with Material 3 Expressive supporting both Light and Dark themes. The IME replicates the fixed dark visual style, permanent top toolbar, exact 5-row keypad geometry, English/Russian layouts, symbol pages, numpad, long-press popups, system inline autofill, clipboard quick-paste/history, and voice dictation of the user's Yandex Keyboard configuration, powered by Gemini Live Transcription without word predictions or autocorrection.

## 2. Visual Palette & Geometry

### Fixed Dark Theme
The keyboard always renders in its fixed dark theme regardless of Android system light/dark mode, and colors the system navigation bar beneath the keyboard `#121212`.

| Element | Default Color | Pressed Color | Label / Icon Color |
| :--- | :--- | :--- | :--- |
| Keyboard canvas & system navigation bar | `#121212` | — | — |
| Primary character, symbol, and numpad digit keys | `#323439` | `#26282C` | `#F0F2F6` |
| Top digit row (`1–0`) and numpad top symbol row | `#25272B` | `#1C1E21` | `#BEC4D0` |
| Punctuation (`,`, `.`) and numpad operator (`+`, `-`, `*`, `/`, `=`) keys | `#272A30` | `#1D2025` | `#D5DAE4` |
| Bottom language space bar, top-bar quick-paste capsule & inline autofill chips | `#1F2E4D` | `#17233B` | `#B0C7F5` (autofill title `#F0F2F6`, subtitle `#9EB2D6`, space mic `#8AA5DF`, capsule border `#2A3F6B`) |
| Modifier keys (`Shift`, `Backspace`, `#1?`, `ABC`, `Globe`, `12/34`, `=\<`, numpad space, panel close/clear), top-bar icons & pinned autofill action chips | `#1D2026` | `#15181D` | `#9EB2D6` |
| `Enter` action key & active voice microphone button | `#4169E1` | `#3154C2` | `#FFFFFF` |
| Voice microphone amplitude pulse halos (outer / inner) | `#264169E1` / `#4D4169E1` | — | — |
| Voice error status caption | — | — | `#FF8A80` |
| Secondary corner hint & voice secondary caption | — | — | `#959CAB` |
| Tap preview bubble & long-press popup background / border | `#323439` / `#1D2026` | — | `#F0F2F6` |
| Long-press popup active/selected cell | `#2A3F6B` | — | `#F0F2F6` |

### Top Toolbar & 5-Row Geometry
- Total keyboard height in portrait: `328.4 dp` across all modes (keypad, clipboard history, and voice dictation), consisting of a permanent `43.4 dp` top toolbar above the `285.0 dp` 5-row keypad (matching the exact 5-row key coordinates from the bottom edge on a `420 dpi` display so host app content never shifts when switching modes or copying text).
- Keypad top and bottom outer padding: `4.6 dp` each (with row 1 positioned directly below the `43.4 dp` top toolbar).
- Row heights: rows 1–4 are `47.2 dp`; row 5 (bottom row) is `51.8 dp`.
- Vertical gap between rows: `8.8 dp`.
- Key corner radius: `6.1 dp`; top-bar quick-paste capsule height `30.0 dp` with full `15.0 dp` pill rounding.
- Horizontal side margin: `2.3 dp` (except English row 3 `a–l`, which is inset `22.5 dp` on both sides).
- Horizontal gap between keys: `3.8 dp`–`4.6 dp` (wider `8.0 dp` flanking gap next to Shift/Backspace on English row 4).
- Touch hit-testing strictly isolates the `43.4 dp` top toolbar from row 1 digits below, while partitioning the full width and height of all 5 key rows between neighboring keys so the keypad contains zero dead zones.
- Typography scale (density-based `dp`, calibrated to match Yandex Keyboard at `110%` font scale for both English and Russian): lowercase letters `27.5 dp`, uppercase letters `26.0 dp`, digits `25.3 dp`, numpad digits `30.0 dp`, modifier text (`#1?`, `ABC`, `=\<`) `18.5 dp`, space bar label `15.5 dp`, clipboard history item `14.2 dp`, quick-paste capsule label `13.8 dp`, medium-weight corner hints `13.8 dp` (`15.6 dp` for compact punctuation hints such as `:`, `;`, quotes, and dashes).
- Display density is read dynamically and geometry is recalculated on configuration changes so switching displays (e.g., connecting/disconnecting Android Auto) cannot freeze stale metrics.

## 3. Layouts & Symbols

### Default Language & Switching
- Registers a single universal ASCII-capable IME subtype (`mul`, `overridesImplicitlyEnabledSubtype="true"`) so Android's input method picker shows one clean **Lexis Keyboard** entry without per-language duplicates while remaining eligible for password/ASCII fields.
- Default language on service initialization is **English** (`QWERTY`).
- Tapping the left-hand **Globe** key toggles between **English** and **Russian** (`ЙЦУКЕН`) and stays in letter mode.
- The space bar displays the centered active language name (`English` or `Русский`) and, when voice input is enabled on non-password letter/symbol pages, a Yandex-style capsule microphone icon inside its right edge.

### English Letters (`QWERTY`)
- Row 1 (10): `1(¹, ½, ⅓, ¼, ⅛)` `2(², ⅔)` `3(³, ¾, ⅜)` `4(⁴)` `5(⁵, ⅝)` `6(⁶)` `7(⁷, ⅞)` `8(⁸, ∞)` `9(⁹)` `0(⁰, ⁿ, ∅, °)` (clean digit keycaps without corner hints; superscripts and fractions appear on long-press across letter and symbol pages)
- Row 2 (10): `q` `w(ŵ)` `e(é, è, ê, ë, ē, ė, ę, ě)` `r(ř, ŕ, ŗ)` `t(ť, ț, ţ, þ, ŧ)` `y(ý, ÿ, ŷ)` `u(ü, ú, ù, û, ū, ů, ű, ų)` `i(í, ì, î, ï, ī, į, ı)` `o(ö, õ, ó, ò, ô, œ, ø, ō, ő)` `p`
- Row 3 (9): `a(@; ä, á, à, â, ã, å, æ, ā, ą)` `s(#; š, ß, ś, ş, ș)` `d($; €, ₽, £, ¥, ď, đ, ð)` `f(%; ‰)` `g(&; ğ, ģ, ġ, ĝ)` `h(-; —, –, _, ĥ, ħ)` `j(+; ±, ĵ)` `k((; [, {, <, ķ)` `l(); ], }, >, ł, ļ, ľ, ĺ)`
- Row 4 (9): `[Shift]` `z(*; ž, ź, ż)` `x("; “, ”, „, «, »)` `c('; ’, ‘, `, ç, č, ć)` `v(:)` `b(;)` `n(!; ñ, ń, ň, ņ, ŋ, ¡)` `m(?; ¿)` `[Backspace]`
- Row 5 (6): `[#1?]` `[Globe]` `[,]` `[English]` `[.]` `[Enter]`

### Russian Letters (`ЙЦУКЕН`)
- Row 1 (10): `1 2 3 4 5 6 7 8 9 0` (same superscript & fraction long-press alternates as English)
- Row 2 (11): `й` `ц` `у(ў, ү, ұ)` `к(қ, ќ)` `е(ё; є, ѣ, é)` `н(ң, њ)` `г(ґ, ғ, ѓ)` `ш` `щ` `з` `х(ҳ)`
- Row 3 (11): `ф(@)` `ы(#; №)` `в(₽; $, €, £, ¥, ₴, ₸, ₿)` `а(%; ‰, ә)` `п(&; §)` `р(-; —, –, _)` `о(+; ±, ө)` `л((; «, [, {, <)` `д(); », ], }, >)` `ж(/; \, |)` `э(~; `, є)`
- Row 4 (11): `[Shift]` `я(*; …)` `ч("; «, », „, “, ”)` `с('; ’, ‘, `)` `м(:)` `и(;; і, ї)` `т(!; ¡)` `ь(ъ)` `б(?; ¿)` `ю(_; —, –)` `[Backspace]`
- Row 5 (6): `[#1?]` `[Globe]` `[,]` `[Русский]` `[.]` `[Enter]`

### Symbols Page 1 (`#1?`)
- Row 1 (10): `1 2 3 4 5 6 7 8 9 0` (same superscript & fraction long-press alternates)
- Row 2 (10): `\(|, /)` `<(≤, ‹, «)` `>(≥, ›, »)` `«(‹, “, „)` `»(›, ”)` `{([, ()` `}(], ))` `[({, ()` `](}, ))` `=(≠, ≈, ≡, ∞)`
- Row 3 (10): `&(§; ¶)` `#(№)` `$(₽)`/`₽($)` `(€, £, ¥, ¢, ₿, ₴, ₸)` `%(‰; ‱)` `_(-; —, –)` `-(—; –, _, •)` `+(±)` `((‹; [, {, <)` `)(›; ], }, >)` `/(\; |, ÷)` (currency primary is `$` in English and `₽` in Russian, with the full currency list on long-press)
- Row 4 (10): `[=\<]` `@(~; `)` `*(…; †, ‡, ★, ×)` `"(“; ”, „, «, »)` `'(’; ‘, ‚, `, ‹, ›)` `:({; [)` `;(}; ])` `!(¡; ‼)` `?(¿; ‽)` `[Backspace]`
- Row 5 (6): `[ABC]` `[12/34]` `[,]` `[English/Русский]` `[.]` `[Enter]`

### Symbols Page 2 (`=\<`)
- Row 1 (10): `1 2 3 4 5 6 7 8 9 0` (same superscript & fraction long-press alternates)
- Row 2 (10): `&(§; ¶)` `#(№)` `$(₽)`/`₽($)` `(€, £, ¥, ¢, ₿, ₴, ₸)` `%(‰, ‱)` `_(-; —, –)` `"(«; », “, ”, „)` `'(»; «, ’, ‘, `)` `((‹; [, {, <)` `)(›; ], }, >)` `/(\; |, ÷)`
- Row 3 (10): `×(⋅, ∗)` `÷(∕)` `^(↑, ↓, ←, →)` `√(∛, ∜)` `Δ(Ω, Σ, Π, μ, β, λ)` `-(—; –, _, −)` `+(±)` `<(≤; ≪, ‹, «)` `>(≥; ≫, ›, »)` `=(≠; ≈, ≡, ∞)`
- Row 4 (10): `[#1?]` `α(π; β, γ, δ, μ, λ, σ, ω, Ω)` `°(∅; ′, ″, ℃, ℉)` `•(©; ®, ™, ♪, ♥, ♠, ♦, ♣)` `|(¦, \)` `{([, ()` `}(], ))` `[({, ()` `](}, ))` `[Backspace]`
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

## 4. Top Toolbar, Inline Autofill, Clipboard, Input Behavior & Voice Dictation

- **Permanent Top Toolbar, System Inline Autofill & Dynamic Quick-Paste Capsule:**
  - **Left slot:** Flat **Settings** gear icon button (`44 dp` touch slot) opening the companion Settings screen.
  - **Center strip:** Hosts system **Inline Autofill** suggestions (on Android 11+ / `API 30+` via the platform `UiVersions v1` bundle contract for passwords, passkeys, addresses, payment cards, and SMS one-time codes without third-party UI libraries; Android 8–10 uses the system autofill dropdown) together with the dynamic **Quick-Paste** capsule (`Paste` in English / `Вставить` in Russian with a clipboard icon, `30.0 dp` height, `15.0 dp` pill radius):
    - **Quick-Paste only:** Appears centered whenever the system clipboard holds fresh text copied within the last `3 min` (evaluated from `ClipDescription.getTimestamp()` and live clipboard change notifications) that has not yet been pasted via the capsule, compacting to an icon-only capsule if horizontal space is constrained. Normal typing does not dismiss the capsule prematurely; tapping it commits the clipboard text into the target field and immediately hides the capsule.
    - **Inline Autofill + Quick-Paste coexistence:** Up to `8` system inline autofill pills render in the Sapphire dark palette (`30.0 dp` height, `#1F2E4D` fill, `#2A3F6B` `1 dp` border). Whenever fresh unconsumed clipboard text is also available, unpinned autofill chips appear first followed immediately by the **Quick-Paste** capsule in the same horizontal strip — centered together when they fit within the center strip or smoothly horizontally scrollable when wider. Pinned autofill icon actions (`isPinned`, such as a password-manager vault shortcut) render as `30×30 dp` `#1D2026` pills docked at the right edge of the center strip whenever unpinned credential chips are present (or centered when standalone).
    - **Surface clipping, Z-order & lifecycle:** Remote autofill surfaces update `clipBounds` continuously on layout and horizontal scroll so chips never bleed over the left Settings button or right Clipboard/Mic buttons, temporarily drop below the IME window's `PopupWindow` layer (`setZOrderedOnTop(false)`) whenever a key tap-preview or long-press character picker is visible, hide while the Clipboard History or Voice Dictation panel is open (restoring on return to the keypad), and clear immediately when the input session finishes, when switching fields, or when the platform delivers an empty autofill response (falling back to the centered **Quick-Paste** capsule if fresh clipboard text remains unconsumed).
  - **Right slots:** **Clipboard History** toggle icon button and, on the far right whenever voice input is available, a one-tap **Microphone** icon button that starts hands-free voice dictation directly.
- **In-IME Mini-Clipboard History Panel:**
  - Tapping the top-bar Clipboard History icon replaces the 5 key rows below the top toolbar (inside the same `328.4 dp` frame) with a vertically scrollable Pure Canvas card list of up to `10` recent non-empty text clips (up to `4,000` characters per item, stored strictly in process RAM without disk persistence; re-copying an existing snippet bumps it to the top).
  - Each card displays a 1–2 line preview (with newlines rendered inline as `↵`) and a trailing `×` button to remove that item; tapping a card pastes its text and returns to the keypad. A bottom control row provides a left-hand keyboard-return button, item count indicator, and right-hand `Clear` / `Очистить` button (or a localized empty-state placeholder when history is empty).
  - **Sensitive clipboard protection:** Clips flagged by Android with `ClipDescription.EXTRA_IS_SENSITIVE` (such as passwords from password managers) are never read into or stored in Mini-Clipboard History, while still activating the preview-free Quick-Paste capsule so passwords can be pasted in one tap without exposing them on screen.
  - Switching input fields, dismissing the IME, or starting voice dictation automatically closes the Clipboard History panel.
- **Shift, Caps Lock & Auto-Capitalization:**
  - Single tap from lowercase enters one-shot uppercase (`Shift`), displayed as a filled white upward arrow; committing any letter automatically returns to lowercase.
  - Double-tapping `Shift` within `300 ms` (from lowercase or from an active auto-shift) locks `Caps Lock`, displayed as a filled white upward arrow with an underline bar; tapping `Shift` again returns to lowercase.
  - Uppercase letters render uppercase primary labels, uppercase letter hints (`Ё`, `Ъ`), and uppercase alphabetic long-press alternates (including `ß → ẞ` and `ı → İ`).
  - **Auto-capitalization** (enabled by default, configurable in Settings): when enabled, inspects the target field's `EditorInfo.inputType` capitalization flags (`TYPE_TEXT_FLAG_CAP_SENTENCES`, `TYPE_TEXT_FLAG_CAP_WORDS`, `TYPE_TEXT_FLAG_CAP_CHARACTERS`) while suppressing passwords, email addresses, URIs, filters, phonetic fields, and non-text fields. In sentence mode, one-shot `Shift` activates automatically at the start of a field, after a newline (`\n`), and after `.`, `!`, `?`, or `…` (optionally followed by closing quotes/brackets) plus at least one space, including after opening quotes/brackets at those boundaries. Auto-shift recalculates live on typing, voice commits, `Backspace`, cursor moves, language switches (`Globe` preserves active auto-shift), and returning from symbol pages; tapping `Shift` once dismisses auto-shift at the current cursor position, and `Caps Lock` is never downgraded automatically.
- **Voice Dictation (Space Bar Long-Press, Top-Bar Mic & Gemini Live Transcription):**
  - **Trigger & Suppression:** When voice input is enabled in Settings (on by default), holding anywhere on the language space bar (`English` / `Русский`) for `280 ms` (triggers long-press haptics and suppresses space insertion) or tapping the top-bar microphone icon enters hands-free voice dictation mode. Voice input, the top-bar microphone icon, and the space-bar microphone icon are hidden when disabled in Settings, on the Numpad, and on all password input types (`TYPE_TEXT_VARIATION_PASSWORD`, `VISIBLE_PASSWORD`, `WEB_PASSWORD`, `TYPE_NUMBER_VARIATION_PASSWORD`).
  - **Prerequisite Onboarding:** If no Gemini API key is configured, triggering voice input opens Settings directly focused on the API key field. If an API key is saved but `RECORD_AUDIO` has not yet been granted, a translucent system permission prompt appears over the host app and begins dictation automatically as soon as access is granted.
  - **In-IME Voice Panel (`328.4 dp` Canvas):** Replaces the toolbar and 5 key rows inside the exact same `328.4 dp` `#121212` frame so host app content never shifts. Displays a live status/error header, a central circular microphone button with dual concentric Sapphire amplitude-reactive pulse halos (tapping stops active dictation or retries on error), a bottom-left keyboard-return button, and bottom-right repeating `Backspace` and contextual `Enter` buttons (tapping `Enter` flushes active dictation, returns to the keypad, and executes the field's Enter/Send/Search action).
  - **Streaming Audio & Gemini Live Protocol:** Captures `16 kHz` mono `PCM16` microphone audio in `40 ms` (`1280 B`) frames (`VOICE_RECOGNITION` with `MIC` fallback and exclusive transient audio focus) and streams directly to `models/gemini-transcribe-live-1` over `wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent` (`responseModalities: ["TEXT"]`, `languageCodes` ordered by the active keyboard language `["ru-RU", "en-US"]` or `["en-US", "ru-RU"]`, and `mode` set to `SMART` or `VERBATIM`). Buffers up to `2.0 s` of early audio before `setupComplete` so opening words spoken right after the long-press haptic are never clipped.
  - **Live Insertion & Lifecycle:** Provisional `interimInputTranscription` hypotheses update inline via `InputConnection.setComposingText`, and finalized `inputTranscription` segments commit via `commitText` with automatic leading space insertion after existing words or closing punctuation. Stopping dictation immediately releases the microphone, sends `audioStreamEnd: true`, and drains trailing transcripts for up to `650 ms` (finalizing any remaining composing span on timeout, error, field switch, or IME dismissal). Hands-free dictation auto-stops after `10 s` of initial silence, `8 s` of post-speech silence, `9.5 min` continuous duration, or loss of audio focus.
- **No text rewriting or predictions on typed keys:** No double-space period, no `--` smart dash, no spacebar cursor movement, no swipe typing, no autocorrection, and no suggestion strip.
- **Multi-touch:** Pressing a second key with another finger while a first character or space key is still held down immediately commits the first key (cancelling any pending long-press timer) and activates the second key.
- **Popups:**
  - Pressing a character/digit key displays a floating preview bubble above the key.
  - Holding a key with alternate characters for `250 ms` smoothly unfurls the preview bubble (`135 ms` cubic ease-out, expanding rightward from left-edge keys, leftward from right-edge keys, and symmetrically from center keys) into an interactive 1-row (`≤ 5` alternates) or compact 2-row (`6+` alternates) character picker positioned so the primary default alternate sits directly above the pressed key and secondary alternates fan inward toward the center of the keyboard; initial selection stays locked against sub-slop touch jitter until the finger slides to highlight another cell, and lifting commits the highlighted character.
- **Backspace repeat:** Holding `Backspace` deletes immediately on press, waits `400 ms`, then repeats every `50 ms`, deleting whole Unicode grapheme/surrogate pairs cleanly (including emojis).
- **Contextual Enter:** Inspects `EditorInfo.imeOptions` and renders the appropriate icon (`Enter ↵`, `Search 🔍`, `Go/Next →`, `Send ➤`, `Done ✓`), invoking the editor action or inserting `\n` when multiline / `IME_FLAG_NO_ENTER_ACTION` is set.
- **Haptic feedback:** Triggers system keyboard tap vibration on key press (`ACTION_DOWN`) and long-press vibration on popup/voice activation. Sound is off.

## 5. Companion App, Settings & Permissions

### Companion App Design Invariants
- **Adaptive & Monochrome Launcher Icon:** Uses an adaptive vector launcher icon (`Enter-L` glyph combining an `#F0F2F6` `L`-shaped return arrow and three `#4169E1` Sapphire voice-wave bars on a `#121212` obsidian background) paired with a dedicated single-color monochrome vector stencil for Android Material You themed icons.
- **Material 3 Expressive:** All companion app screens use Material 3 Expressive (expressive motion physics, flexible top app bars, emphasized typography, segmented radio lists, and shape-morphing controls).
- **Light & Dark Theme Support:** All companion app screens automatically adapt to the Android system Light and Dark theme with edge-to-edge system bar styling, using Dynamic Color on Android 12+ (`API 31+`) and an accessible Sapphire-seeded Light/Dark static color scheme fallback on Android 8–11 (`API 26–30`).

### Unified Companion & Settings Screen
- Both the Android launcher icon and Android System Keyboard Settings (plus the IME's missing-API-key shortcut) open a single unified screen:
  - Displays a medium flexible top app bar titled *Lexis Keyboard* when launched from the app drawer/home screen (without a redundant back button) or *Settings* with a leading back navigation button when opened from System Keyboard Settings or the active IME.
  - **Auto-Hiding Activation Card:** Shown at the top **only** when Lexis Keyboard is not yet enabled in system input settings or not currently selected as the active input method (re-verified live on `onResume` and window focus changes). Presents a single primary action for the current missing step (*Enable Lexis Keyboard* → *Select Lexis Keyboard*) and disappears completely once the keyboard is active.
  - **Typing section:** **Auto-capitalization** toggle (*Capitalize the first letter of each sentence*, enabled by default, applied immediately to the active IME).
  - **Voice input section:**
    - **Voice input on space bar** toggle (*Hold the space bar to dictate text with Gemini*, enabled by default, immediately updates the space-bar microphone icon and gesture).
    - **Transcription mode** expressive segmented radio list exposing both **Smart** (default — removes filler words and self-corrections, formats punctuation) and **Verbatim** (word-for-word transcription with automatic punctuation) with highlighted selection and spatial corner morphing.
    - **Gemini API key** masked password field with a show/hide visibility toggle, persisted immediately and encrypted at rest via Android Keystore (`AES/GCM/NoPadding`, `256-bit`) with cloud/device backups disabled.
    - **Microphone access** status card showing live `RECORD_AUDIO` grant state and a *Grant microphone access* action button when permission is not yet granted.
  - **Floating Keyboard Test (`Test` Extended FAB):** Shown in the bottom-right corner whenever Lexis Keyboard is active (collapsing on scroll). Tapping it slides up a full-width modal bottom sheet (`28 dp` top corners, `surfaceContainerLow`, fading `scrim`) docked flush onto the top edge of the IME in a single continuous upward motion (sentence-capitalized live-preview field showing typed characters and live voice transcription, with *Clear* and *Close* actions) that glides back down and clears text when the keyboard closes, on scrim tap, or on system Back.

### Permissions Invariant
- Only `android.permission.VIBRATE`, `android.permission.INTERNET`, and `android.permission.RECORD_AUDIO` are declared. No storage, location, contact, or background service permissions are permitted.
