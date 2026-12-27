# Lexis Keyboard — Specification

## 1. Overview

**Lexis Keyboard** (`dev.vibecoder.lexiskeyboard`) is a standalone Android Input Method Editor (`InputMethodService`) with a pure Kotlin + Canvas keyboard engine (zero third-party UI dependencies in the IME) and a companion app built with Material 3 Expressive supporting both Light and Dark themes. The IME combines the fixed dark visual style, permanent top toolbar, exact 5-row keypad geometry, English/Russian layouts, symbol pages, numpad, long-press popups, system inline autofill, clipboard quick-paste/history, and Gemini Live voice dictation with a 3-layer hybrid prediction, spatial autocorrection, bilingual English + Estonian ("Lazy Estonian") diacritic restoration, and Gemini online writing engine.

## 2. Visual Palette & Geometry

### Fixed Dark Theme
The keyboard always renders in its fixed dark theme regardless of Android system light/dark mode, and colors the system navigation bar beneath the keyboard `#121212`.

| Element | Default Color | Pressed Color | Label / Icon Color |
| :--- | :--- | :--- | :--- |
| Keyboard canvas & system navigation bar | `#121212` | — | — |
| Primary character, symbol, and numpad digit keys | `#323439` | `#26282C` | `#F0F2F6` |
| Top digit row (`1–0`), numpad top symbol row & suggestion slot dividers | `#25272B` | `#1C1E21` | `#BEC4D0` |
| Punctuation (`,`, `.`), numpad operator (`+`, `-`, `*`, `/`, `=`) keys & flanking suggestion candidates | `#272A30` | `#1D2025` | `#D5DAE4` |
| Bottom language space bar, active auto-correction center pill, top-bar quick-paste capsule, `✨` undo badge & inline autofill chips | `#1F2E4D` | `#17233B` | `#B0C7F5` (primary suggestion & autofill title `#F0F2F6`, `«…»` literal keep & subtitle `#9EB2D6`, space mic `#8AA5DF`, capsule border `#2A3F6B`) |
| Modifier keys (`Shift`, `Backspace`, `#1?`, `ABC`, `Globe`, `12/34`, `=\<`, numpad space, panel close/clear), top-bar icons & pinned autofill action chips | `#1D2026` | `#15181D` | `#9EB2D6` |
| `Enter` action key & active voice microphone button | `#4169E1` | `#3154C2` | `#FFFFFF` |
| Voice & `✨` AI proofread pulse halos (outer / inner) | `#264169E1` / `#4D4169E1` | — | — |
| Voice error status caption | — | — | `#FF8A80` |
| Secondary corner hint & voice secondary caption | — | — | `#959CAB` |
| Tap preview bubble & long-press popup background / border | `#323439` / `#1D2026` | — | `#F0F2F6` |
| Long-press popup active/selected cell | `#2A3F6B` | — | `#F0F2F6` |

### Top Toolbar & 5-Row Geometry
- Total keyboard height in portrait: `328.4 dp` across all modes (keypad, clipboard history, and voice dictation), consisting of a permanent `43.4 dp` top toolbar above the `285.0 dp` 5-row keypad (matching the exact 5-row key coordinates from the bottom edge on a `420 dpi` display so host app content never shifts when switching modes or copying text).
- Keypad top and bottom outer padding: `4.6 dp` each (with row 1 positioned directly below the `43.4 dp` top toolbar).
- Row heights: rows 1–4 are `47.2 dp`; row 5 (bottom row) is `51.8 dp`.
- Vertical gap between rows: `8.8 dp`.
- Key corner radius: `6.1 dp`; top-bar pill height `30.0 dp` (`9.5 dp` rounded pill on active auto-correction highlight; `15.0 dp` full capsule on quick-paste).
- Horizontal side margin: `2.3 dp` (except English row 3 `a–l`, which is inset `22.5 dp` on both sides).
- Horizontal gap between keys: `3.8 dp`–`4.6 dp` (wider `8.0 dp` flanking gap next to Shift/Backspace on English row 4).
- Touch hit-testing strictly isolates the `43.4 dp` top toolbar from row 1 digits below, while partitioning the full width and height of all 5 key rows between neighboring keys so the keypad contains zero dead zones.
- Typography scale (density-based `dp`, calibrated to match Yandex Keyboard at `110%` font scale for both English and Russian): lowercase letters `27.5 dp`, uppercase letters `26.0 dp`, digits `25.3 dp`, numpad digits `30.0 dp`, modifier text (`#1?`, `ABC`, `=\<`) `18.5 dp`, space bar label `15.5 dp`, top-bar word suggestions `15.2 dp` (stepping down to at most `14.0 dp` before horizontal scrolling, never truncating with ellipsis), clipboard history item `14.2 dp`, quick-paste capsule label `13.8 dp`, medium-weight corner hints `13.8 dp` (`15.6 dp` for compact punctuation hints such as `:`, `;`, quotes, and dashes).
- Display density is read dynamically and geometry is recalculated on configuration changes so switching displays (e.g., connecting/disconnecting Android Auto) cannot freeze stale metrics.

## 3. Layouts & Symbols

### Default Language & Switching
- Registers a single universal ASCII-capable IME subtype (`mul`, `overridesImplicitlyEnabledSubtype="true"`) so Android's input method picker shows one clean **Lexis Keyboard** entry without per-language duplicates while remaining eligible for password/ASCII fields.
- Default language on service initialization is **English** (`QWERTY`).
- Tapping the left-hand **Globe** key (which displays a subtle top-right corner gear hint in `#959CAB`) toggles in one tap between **English** (`QWERTY`, serving both English and Estonian text prediction) and **Russian** (`ЙЦУКЕН`) and stays in letter mode; holding **Globe** for `250 ms` triggers long-press haptics and unfurls an icon action picker directly above the key (activating on release, matching character alternate popups). **Settings** (`⚙`) is always anchored directly over **Globe**, while any top-bar tools currently hidden due to suggestion width overflow (**Clipboard History** and/or **`✨` AI Proofread**) dynamically fan out to the right so hidden actions remain reachable.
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

## 4. 3-Layer Autocompletion, Spatial Autocorrection, Lazy Estonian & AI Writing Engine

### Yandex-Style 3-Slot Suggestion Strip (Zero Raw-Prefix Echo)
- **Center-outward ranking, elastic widths & centered horizontal scroll:** Up to `3` candidates render inside the `43.4 dp` top toolbar's suggestion strip ordered **`[ 2nd best | 1st best (center) | 3rd best ]`** (`[ 2nd | 1st ]` when 2 candidates match; single centered candidate when 1 matches), separated by `1 dp` `#25272B` dividers. Slots size elastically to fit each candidate's full text without `…` truncation (distributing extra width across all visible slots when they fit, and stepping font size down from `15.2 dp` to at most `14.0 dp` only after collapsible toolbar icons have yielded space). When ultra-long candidates still exceed the strip width at `14.0 dp`, the strip scrolls horizontally with the primary center candidate positioned in view by default, rendering `14 dp` `#121212` edge fade gradients on whichever side has scrollable overflow and re-centering automatically on the next typed character.
- **No unfinished prefix echo:** During normal typing when Space will not replace the typed characters, **none** of the 3 slots ever echoes the unfinished raw prefix — all visible slots display whole dictionary completions or repairs.
- **Active auto-correction highlight & `«typed»` literal escape:** Whenever Space or sentence-closing punctuation will auto-correct the current composing word, the center slot renders inside a `30.0 dp` Sapphire pill (`#1F2E4D` fill, `#2A3F6B` `1 dp` border, `#F0F2F6` medium label), and the left slot displays **`«typed»`** in guillemets (`#9EB2D6`). Tapping `«typed»` commits the literal characters plus a trailing space and whitelists the word in the on-device personal dictionary so it is never overwritten again. Unknown words typed cleanly without triggering auto-correction enter a staging candidate buffer on first use (preventing one-off typos from polluting personal memory) and promote automatically into the personal dictionary upon a second use.
- **One-tap Backspace revert & phantom space absorption:**
  - Pressing `Backspace` immediately after an automatic Space/punctuation replacement (or suggestion tap on an unfinished word) reverts the replacement in a single tap, restoring the original typed characters with auto-correction suppressed for that word (pressing Space next commits and learns the literal word).
  - Tapping any suggestion slot commits the word plus a trailing phantom space and immediately displays next-word predictions; typing closing punctuation (`. , ! ? : ; … ) ] } » ”`) right after a suggestion tap automatically absorbs the phantom space (`"баба "` + `"!"` → `"баба!"`).
  - Pressing `Backspace` to delete whitespace or punctuation immediately after a committed word (or continuing to type at the end of one) re-attaches that trailing word for live completions and edits (e.g., `"чело"` → Space → `Backspace` → `"в"` continues `"челов"` → `"человек"`), without re-composing mid-word edits, cross-script words, or learning untouched words into the personal dictionary.
- **Field & privacy suppression:** Word composition, suggestions, auto-correction, cloud continuations, and `✨` proofreading are strictly disabled on Numpad, non-text input classes, `TYPE_TEXT_FLAG_NO_SUGGESTIONS`, passwords, email addresses, URIs, filters, and phonetic fields. When a host app sets `IME_FLAG_NO_PERSONALIZED_LEARNING` (incognito mode), offline lexicon predictions remain active while personal dictionary learning and all Gemini cloud text requests are suppressed.

### Layer 1 + Layer 2 Offline Hybrid Engine (Morphological Coverage, Early-Typo Immunity & Subword Neural LM)
- **Bundled two-tier uncompressed assets:** Uncompressed memory-mapped two-tier binary dictionaries — combining a high-speed frequency core (`150,000` Russian, `110,000` English, and `110,000` Estonian forms with word N-grams and fuzzy rescue indices) with a minimized morphological surface DAWG covering millions of inflected, technical, compound, and colloquial forms (full Russian Zaliznyak / OpenCorpora paradigms + Wiktionary colloquial vocabulary, two-stage `5M+` Estonian inflections, and expanded English morphology) — alongside quantized `INT8` Weight-Tied GRU hybrid word + subword language models (`V = 32,768`: `24,576` whole words + `8,192` Unigram-Viterbi morphemes and inflectional endings, `D = 160`, `H = 256`) load asynchronously on a background thread at service startup so `onCreate` never blocks the main thread.
- **Productive compounds & OOV guard:** Recognizes and completes productive Russian prefixed compounds (`гидро-`, `электро-`, `авто-`, `нейро-`, `видео-`, `крипто-`, etc. + known stems) and two-stem Estonian compounds on the fly. For completely novel words absent from all tiers, a combined spatial tap-center precision check and character 4-gram phonotactic model suppresses unwanted Space auto-correction when keys were struck cleanly near their centers, while still auto-correcting fat-finger slips and fast two-thumb adjacent transpositions.
- **Early-typo immunity:** Combines continuous 2D `(x, y)` touch-coordinate key-distance substitution costs across the 5-row keypad with a full-word Damerau-Levenshtein fuzzy Trie search (with **no** first-letter lock-in, supporting 1st-character substitutions, skipped opening letters, and position `0–1` transpositions) plus a mid/tail character 3-gram rescue index (`pos >= 1`), recovering words such as `калвиату → клавиатура`, `лвиатур → клавиатура`, `слобщен → сообщение`, `оаботает → работает`, and `прдложени → предложение`.
- **Contextual next-word & inflectional prediction:** Combines personal user bigrams, pruned word bigrams/trigrams, and the on-device `INT8` GRU language model after every committed word + Space (e.g., `жили были дед да ` → `баба`, `доброе ` → `утро`), and decomposes rare or out-of-vocabulary words into stems, grammatical endings, and end-of-word boundaries so case and verb inflections rank contextually without collapsing to `<UNK>`.
- **Bilingual `EN + ET` ("Lazy Estonian") on the English layout:**
  - Queries both **English** and **Estonian** lexicons and neural models simultaneously on the `English` (`QWERTY`) layout without adding a third language to the `Globe` toggle, folding ASCII letters (`a→ä`, `o→õ/ö`, `u→ü`, `s→š`, `z→ž`) and including Estonian/Tallinn proper nouns (`Tallinn`, `Padriku`, `Pirita`, `Ülemiste`, `Õismäe`, `Mustamäe`, `Lasnamäe`, `Põhja-Tallinn`, `Tõnismägi`, `Tartu`, `Pärnu`).
  - Unambiguous ASCII-typed Estonian words absent in English (`aitah → aitäh`, `sunnipaev → sünnipäev`, `oismae → Õismäe`, `ulemiste → Ülemiste`) auto-restore diacritics and capitalization on Space.
  - English/Estonian homographs (`too` vs `töö`, `room` vs `rõõm`, `tool` vs `tööl`) default strictly to English in neutral or English sentences (`That is too` never turns into `töö`), and automatically shift priority to Estonian once preceding words in the active sentence establish Estonian context (`Ma olen tool` → `tööl`).
- **Russian `ё` & micro-rules:** Unambiguous Russian `ё` words (`еще → ещё`) auto-restore by default (configurable in Settings), while ambiguous twins (`все` vs `всё`, `oli` vs `õli`) are offered in the suggestion strip rather than forced without strong contextual margin. Optional double-space period (`␣␣ → ". "`) is off by default and configurable in Settings.

### Layer 3 — Gemini Online AI Continuation & `✨` One-Tap Proofread
- **Pause-triggered cloud phrase continuation:** When a Gemini API key is configured and *Cloud phrase suggestions* is enabled (on by default), pausing for `380 ms` after Space in an eligible non-incognito field asynchronously queries `gemini-3.5-flash-lite` (`generateContent`, JSON array output) for up to `3` natural 1–2 word continuations matching the active sentence language (`RU`, `EN`, or `ET`) and merges them into the strip. Any key press, cursor move, or field switch immediately cancels the timer and in-flight HTTP call so the suggestion strip never jumps mid-tap.
- **Contextual top-left `✨` AI Proofread button:** Whenever a Gemini API key is configured, *AI proofread button (✨)* is enabled (on by default), and the current eligible field contains `2` or more words, the top-left `44 dp` toolbar slot displays **`✨` Sparkles** (and collapses cleanly to `0 dp` otherwise, since Settings lives permanently in the `Globe` long-press picker). When long word suggestions need extra width, `✨` is the first toolbar icon to hide from the top bar and appear inside the `Globe` long-press picker. Tapping `✨` (from either the top bar or the `Globe` picker) proofreads the message via `gemini-3.5-flash-lite` (animating a Sapphire pulse while loading) — fixing typos, grammar, missing commas, Russian `ё`, and missing Estonian diacritics/capitalization without translating or altering tone — and pins an **`↶` Undo** badge in the top-left slot so either tapping `↶` or pressing `Backspace` once restores the exact pre-proofread text.

## 5. Top Toolbar Coexistence, Inline Autofill, Clipboard, Input Behavior & Voice Dictation

- **Permanent Top Toolbar, Adaptive Overflow Priority, System Inline Autofill & Dynamic Quick-Paste:**
  - **Dedicated homes (no top-bar Settings or Microphone):** Settings lives permanently in the `Globe` long-press picker (signaled by `Globe`'s corner gear hint) and Voice Dictation lives on the language space bar (`280 ms` hold), freeing permanent horizontal room in the top toolbar.
  - **Priority & progressive overflow hiding:**
    1. **Quick-Paste (`Paste` / `Вставить`) — Priority 1:** Whenever an unconsumed clipboard clip copied within the last `3 min` exists, Quick-Paste renders with a distinct paste-arrow clipboard glyph inside a Sapphire pill (`30.0 dp` height, `#1F2E4D` fill, `#2A3F6B` `1 dp` border). When no word suggestions or inline autofill chips are active, it displays as a centered full capsule with localized label; whenever word suggestions are active, it stays pinned on the right side as a compact `36×30 dp` Sapphire paste-arrow icon pill so typing a prefix never hides 1-tap paste.
    2. **Clipboard History icon — Priority 2:** Displays on the far-right `44 dp` slot (using a list-lines clipboard glyph without a pill fill) while suggestions fit at full `15.2 dp`; yields space to long word suggestions by hiding from the top bar and appearing in the `Globe` long-press picker.
    3. **`✨` AI Proofread icon — Priority 3:** Displays on the far-left `44 dp` slot on eligible multi-word fields while suggestions fit at full `15.2 dp`; hides first (moving into the `Globe` long-press picker) when suggestions need extra width, while active loading and `↶` Undo states remain pinned on the left.
    4. **Anti-flicker composing latch:** Any toolbar icon hidden due to width overflow during an active composing word stays hidden until that word finishes (on Space, suggestion tap, punctuation, deletion to empty, or field reset).
  - **Center strip coexistence:**
    1. **Active word suggestions:** Whenever the user is actively composing a word (or viewing next-word suggestions when no system inline autofill chips are active and no newer clipboard copy just arrived while idle), the Pure Canvas suggestion strip owns the available strip width (alongside the compact `36×30 dp` Quick-Paste pill if an unconsumed recent clip exists) and hides remote autofill surfaces (`setZOrderedOnTop(false)`).
    2. **System Inline Autofill + Quick-Paste:** On Android 11+ (`API 30+` via `UiVersions v1`), up to `8` system inline autofill pills (`30.0 dp` height, `#1F2E4D` fill, `#2A3F6B` `1 dp` border) render for passwords, passkeys, addresses, payment cards, and one-time codes alongside the dynamic **Quick-Paste** capsule. Pinned autofill icon actions (`30×30 dp` `#1D2026` pills) dock at the right edge of the center strip when unpinned chips are present. Whenever a new system clipboard copy arrives while idle, **Quick-Paste** takes center-strip priority until pasted or typing resumes.
    3. **Surface clipping, Z-order & lifecycle:** Remote autofill surfaces update `clipBounds` continuously on layout and horizontal scroll, drop below key popups (`setZOrderedOnTop(false)`) whenever a tap-preview or long-press picker is visible, hide while word suggestions, Clipboard History, or Voice Dictation are active, and clear on field finish.
- **In-IME Mini-Clipboard History Panel:**
  - Tapping the top-bar Clipboard History icon replaces the 5 key rows below the top toolbar (inside the same `328.4 dp` frame) with a vertically scrollable Pure Canvas card list of up to `10` recent non-empty text clips (up to `4,000` characters per item, stored strictly in process RAM without disk persistence; re-copying an existing snippet bumps it to the top).
  - Each card displays a 1–2 line preview (with newlines rendered inline as `↵`) and a trailing `×` button to remove that item; tapping a card pastes its text and returns to the keypad. A bottom control row provides a left-hand keyboard-return button, item count indicator, and right-hand `Clear` / `Очистить` button (or a localized empty-state placeholder when history is empty).
  - **Sensitive clipboard protection:** Clips flagged by Android with `ClipDescription.EXTRA_IS_SENSITIVE` are never read into or stored in Mini-Clipboard History, while still activating the preview-free Quick-Paste capsule.
- **Shift, Caps Lock & Auto-Capitalization:**
  - Single tap from lowercase enters one-shot uppercase (`Shift`), displayed as a filled white upward arrow; committing any letter automatically returns to lowercase.
  - Double-tapping `Shift` within `300 ms` (from lowercase or from an active auto-shift) locks `Caps Lock`, displayed as a filled white upward arrow with an underline bar; tapping `Shift` again returns to lowercase.
  - Uppercase letters render uppercase primary labels, uppercase letter hints (`Ё`, `Ъ`), and uppercase alphabetic long-press alternates (including `ß → ẞ` and `ı → İ`).
  - **Auto-capitalization** (enabled by default, configurable in Settings): inspects `EditorInfo.inputType` capitalization flags (`CAP_SENTENCES`, `CAP_WORDS`, `CAP_CHARACTERS`) while suppressing passwords, email addresses, URIs, filters, phonetic fields, and non-text fields. One-shot `Shift` activates automatically at the start of a field, after `\n`, and after `.`, `!`, `?`, or `…` (including double-space periods and closing quotes/brackets) plus whitespace.
- **Voice Dictation (Space Bar Long-Press & Gemini Live Transcription):**
  - **Trigger & Suppression:** Holding the language space bar (`English` / `Русский`) for `280 ms` finalizes any active composing word and enters hands-free voice dictation mode (hidden when disabled in Settings, on Numpad, and on all password variations).
  - **Prerequisite Onboarding:** Missing Gemini API key opens Settings focused on the API key field; missing `RECORD_AUDIO` launches a translucent permission prompt and starts dictation automatically upon grant.
  - **Streaming Audio & Gemini Live Protocol:** Captures `16 kHz` mono `PCM16` microphone audio in `40 ms` (`1280 B`) frames and streams to `models/gemini-transcribe-live-1` over `wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent` (`SMART` or `VERBATIM`), buffering up to `2.0 s` of early audio before `setupComplete`, rendering live `setComposingText` hypotheses, and draining trailing speech up to `650 ms` on stop (auto-stopping after `10 s` initial silence, `8 s` post-speech silence, `9.5 min` max duration, or audio-focus loss).
- **Multi-touch, Popups, Backspace Repeat, Enter & Haptics:**
  - Pressing a second key while a first key is held immediately commits the first key (cancelling pending long-press timers) and activates the second key.
  - Holding a key with alternates for `250 ms` unfurls the tap preview (`135 ms` cubic ease-out) into an interactive 1- or 2-row picker anchored over the key.
  - Holding `Backspace` deletes immediately on press, waits `400 ms`, then repeats every `50 ms` with Unicode grapheme/emoji safety.
  - Contextual `Enter` renders `↵`, `Search`, `Go/Next`, `Send`, or `Done` from `EditorInfo.imeOptions`, finalizing active composing text before executing.
  - System keyboard tap haptics fire on `ACTION_DOWN` and long-press haptics on popup, voice, and `Globe` Settings activation; sound is off.

## 6. Companion App, Settings & Permissions

### Companion App Design Invariants
- **Adaptive & Monochrome Launcher Icon:** Adaptive `Enter-L` vector launcher icon paired with a monochrome vector stencil for Android Material You themed icons.
- **Material 3 Expressive + Light & Dark Theme:** All companion app screens use Material 3 Expressive (expressive motion springs, medium flexible top app bar, emphasized typography, segmented radio lists, and shape-morphing controls) and adapt automatically to Android system Light and Dark themes with edge-to-edge system bars (Dynamic Color on Android 12+ and Sapphire-seeded Light/Dark fallback on Android 8–11).

### Unified Companion & Settings Screen
- **Auto-Hiding Activation Card:** Shown at the top only until Lexis Keyboard is both enabled and selected as the active input method.
- **Typing & suggestions section:**
  - **Word suggestions** toggle (enabled by default).
  - **Auto-correction** toggle (enabled by default; dimmed when *Word suggestions* is off).
  - **Restore Russian «ё»** toggle (enabled by default; dimmed when *Word suggestions* is off).
  - **Auto-capitalization** toggle (enabled by default).
  - **Double-space period** toggle (disabled by default).
  - **Personal dictionary** status card displaying the live count of learned on-device words with a one-tap *Clear* button when non-empty.
- **Gemini AI & voice section:**
  - **Cloud phrase suggestions** toggle (enabled by default; dimmed when *Word suggestions* is off).
  - **AI proofread button (✨)** toggle (enabled by default; dimmed when *Word suggestions* is off).
  - **Voice input on space bar** toggle (enabled by default).
  - **Transcription mode** segmented radio list (**Smart** default / **Verbatim**) with spatial corner morphing.
  - **Gemini API key** masked field encrypted via Android Keystore (`AES/GCM/NoPadding`, `256-bit`) with cloud/device backups disabled, shared across voice dictation, cloud continuations, and `✨` proofreading.
  - **Microphone access** live `RECORD_AUDIO` status card.
- **Floating Keyboard Test (`Test` Extended FAB):** Slides up a `28 dp` modal bottom sheet docked flush onto the top edge of the IME for live typing, suggestion, autocorrection, and voice testing.

### Permissions Invariant
- Only `android.permission.VIBRATE`, `android.permission.INTERNET`, and `android.permission.RECORD_AUDIO` are declared. No storage, location, contact, or background service permissions are permitted.
