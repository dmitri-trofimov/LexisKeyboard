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
| Bottom language space bar, active auto-correction center pill, top-bar quick-paste capsule, `✨` undo badge & inline autofill chips | `#1F2E4D` | `#17233B` | `#B0C7F5` (primary suggestion & autofill title `#F0F2F6`, `«…»` literal keep & subtitle `#9EB2D6`, capsule border `#2A3F6B`) |
| Modifier keys (`Shift`, `Backspace`, `#1?`, `ABC`, `Globe`, `12/34`, `=\<`, numpad space, panel close/clear), top-bar icons & pinned autofill action chips | `#1D2026` | `#15181D` | `#9EB2D6` |
| `Enter` action key & active voice microphone button | `#4169E1` | `#3154C2` | `#FFFFFF` |
| Voice & `✨` AI proofread pulse halos (outer / inner) | `#264169E1` / `#4D4169E1` | — | — |
| Voice error status caption | — | — | `#FF8A80` |
| Secondary corner hint & voice secondary caption | — | — | `#959CAB` |
| Tap preview bubble & long-press popup background / border | `#323439` / `#1D2026` | — | `#F0F2F6` |
| Long-press popup active/selected cell | `#2A3F6B` | — | `#F0F2F6` |

### Top Toolbar & Adaptive 5-Row Geometry
- **Adaptive form-factor baselines & height presets:** Total keyboard height stays constant across all IME modes (keypad, clipboard history, and voice dictation) so host app content never shifts when switching panels or copying text, while adapting automatically to device form factor and the user's **Keyboard height** preset (**Compact** `0.90×` row height, **Normal** `1.00×` default, **Tall** `1.12×` row height):
  - **Phone (`< 600 dp` smallest width, *Normal* default):** `328.4 dp` total (`304.3 dp` *Compact*, `357.3 dp` *Tall*), consisting of a permanent `43.4 dp` top toolbar (`34.0 dp` pills optically centered at `y = 24.0 dp` with equal `7.0 dp` top and bottom clearance) above the `285.0 dp` 5-row keypad (`4.6 dp` top/bottom outer padding, `47.2 dp` rows 1–4, `51.8 dp` bottom row, `8.8 dp` vertical row gap, `6.1 dp` key corner radius, `2.3 dp` side margin, and `3.6 dp`–`4.6 dp` horizontal key gaps).
  - **Tablet portrait (`>= 600 dp` smallest width, *Normal* default):** `386.6 dp` total (`357.1 dp` *Compact*, `422.0 dp` *Tall*), consisting of a `48.0 dp` top toolbar (`37.0 dp` pills with equal `8.2 dp` top and bottom clearance) above a `338.6 dp` 5-row keypad (`5.4 dp` top/bottom padding, `58.0 dp` rows 1–4, `63.0 dp` bottom row, `8.2 dp` vertical row gap, `7.8 dp` key corner radius, `6.0 dp` side margin, and `4.8 dp`–`5.8 dp` horizontal key gaps).
  - **Tablet landscape (`>= 600 dp` smallest width, *Normal* default):** `356.0 dp` total (`329.1 dp` *Compact*, `388.3 dp` *Tall*), consisting of a `46.0 dp` top toolbar (`36.0 dp` pills with equal `7.5 dp` top and bottom clearance) above a `310.0 dp` 5-row keypad (`5.0 dp` top/bottom padding, `52.8 dp` rows 1–4, `57.6 dp` bottom row, `7.8 dp` vertical row gap, `7.6 dp` key corner radius, `8.0 dp` side margin, and `5.2 dp`–`6.2 dp` horizontal key gaps) so keyboard plus navigation bar stay comfortably under half the screen height.
- **Proportional row stagger & zero dead zones:** English row 3 (`a–l`) insets proportionally to keyboard width (`~5.46%` on each side, equal to `22.5 dp` on a `411.4 dp` phone and `~45.1 dp` on an `824.5 dp` portrait tablet) so all 9 keys stagger cleanly by half a key pitch across phones, foldables, and tablets. Touch hit-testing strictly isolates the top toolbar from row 1 digits below, while partitioning the full width and height of all 5 key rows between neighboring keys with zero dead zones.
- **Optical vertical glyph centering & typography:** Full-height uppercase letters (`Shift` / `Caps Lock`), digits, modifiers, and symbol pages center directly on the key midpoint (`0 dp` vertical offset), while lowercase letters apply a `1.6 dp` upward optical `x-height` offset so the main lowercase body and descenders sit visually balanced between top and bottom key borders. Phone *Normal* typography uses `27.5 dp` lowercase letters (`29.5 dp` tablet portrait, `28.5 dp` tablet landscape), `26.0 dp` uppercase letters (`28.0 dp` / `27.0 dp` tablet), `25.3 dp` digits (`27.0 dp` / `26.2 dp` tablet), `30.0 dp` numpad digits, `18.5 dp` modifier text, `15.5 dp` space bar label, `15.2 dp`–`14.0 dp` top-bar word suggestions (`16.2 dp`–`14.8 dp` tablet portrait, never truncating with ellipsis), and medium-weight top-right corner hints (`13.8 dp` / `15.6 dp` compact punctuation on phone, `14.6 dp` / `16.4 dp` inset cleanly inside the wider corner arc on tablet).
- Display density, window dimensions, and height preset are resolved dynamically and geometry is recalculated on configuration and preference changes so rotating a tablet or switching displays cannot freeze stale metrics.

## 3. Layouts & Symbols

### Default Language, Direct Boot & Switching
- Registers a single universal ASCII-capable IME subtype (`mul`, `overridesImplicitlyEnabledSubtype="true"`) so Android's input method picker shows one clean **Lexis Keyboard** entry without per-language duplicates while remaining eligible for password/ASCII fields, and declares Direct Boot awareness (`android:directBootAware="true"`) on the IME service so Android can start the keyboard on the lock screen before first unlock after reboot.
- Before first unlock, non-sensitive typing preferences are served from Device-Protected storage (mirrored automatically whenever preferences are read or updated while unlocked), while credential-encrypted data (Gemini API key, personal dictionary, voice dictation, and companion settings screens) stays isolated and learning/cloud features remain suppressed until the system broadcasts user unlock (`ACTION_USER_UNLOCKED`), at which point credential-encrypted preferences, personal dictionary memory, and clipboard state attach seamlessly in place.
- Default language on service initialization is **English** (`QWERTY`).
- Tapping the left-hand **Globe** key toggles in one tap between **English** (`QWERTY`, serving both English and Estonian text prediction) and **Russian** (`ЙЦУКЕН`) and stays in letter mode.
- The space bar displays the centered active language name (`English` or `Русский`).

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
- **Center-outward ranking, elastic widths & centered horizontal scroll:** Up to `3` candidates render inside the `43.4 dp` top toolbar's suggestion strip ordered **`[ 2nd best | 1st best (center) | 3rd best ]`** (`[ 2nd | 1st ]` when 2 candidates match; single centered candidate when 1 matches), separated by `1 dp` `#25272B` dividers. Slots size elastically to fit each candidate's full text without `…` truncation (distributing extra width across all visible slots when they fit, and stepping font size down from `15.2 dp` to at most `14.0 dp` when needed). When ultra-long candidates still exceed the strip width at `14.0 dp`, the strip scrolls horizontally with the primary center candidate positioned in view by default, rendering `14 dp` `#121212` edge fade gradients on whichever side has scrollable overflow and re-centering automatically on the next typed character.
- **No unfinished prefix echo:** During normal typing when Space will not replace the typed characters, **none** of the 3 slots ever echoes the unfinished raw prefix — all visible slots display whole dictionary completions or repairs.
- **Active auto-correction highlight & `«typed»` literal escape:** Whenever Space or sentence-closing punctuation will auto-correct the current composing word, the center slot renders inside a `34.0 dp` Sapphire pill (`#1F2E4D` fill, `#2A3F6B` `1 dp` border, `#F0F2F6` medium label), and the left slot displays **`«typed»`** in guillemets (`#9EB2D6`). Tapping `«typed»` commits the literal characters plus a trailing space and whitelists the word in the on-device personal dictionary so it is never overwritten again. Unknown words typed cleanly without triggering auto-correction enter a staging candidate buffer on first use (preventing one-off typos from polluting personal memory) and promote automatically into the personal dictionary upon a second use.
- **One-tap Backspace revert & phantom space absorption:**
  - Pressing `Backspace` immediately after an automatic Space/punctuation replacement (or suggestion tap on an unfinished word) reverts the replacement in a single tap, restoring the original typed characters with auto-correction suppressed for that word (pressing Space next commits and learns the literal word).
  - Tapping any suggestion slot commits the word plus a trailing phantom space and immediately displays next-word predictions; typing closing punctuation (`. , ! ? : ; … ) ] } » ”`) right after a suggestion tap automatically absorbs the phantom space (`"баба "` + `"!"` → `"баба!"`).
  - Pressing `Backspace` to delete whitespace or punctuation immediately after a committed word (or continuing to type at the end of one) re-attaches that trailing word for live completions and edits (e.g., `"чело"` → Space → `Backspace` → `"в"` continues `"челов"` → `"человек"`), without re-composing mid-word edits, cross-script words, or learning untouched words into the personal dictionary.
- **Field & privacy suppression:** Word composition, suggestions, auto-correction, cloud continuations, and `✨` proofreading are strictly disabled on Numpad, non-text input classes, `TYPE_TEXT_FLAG_NO_SUGGESTIONS`, passwords, email addresses, URIs, filters, and phonetic fields. When a host app sets `IME_FLAG_NO_PERSONALIZED_LEARNING` (incognito mode), offline lexicon predictions remain active while personal dictionary learning and all Gemini cloud text requests are suppressed.

### Layer 1 + Layer 2 Offline Hybrid Engine (Morphological Coverage, Early-Typo Immunity & Subword Neural LM)
- **Bundled two-tier uncompressed assets:** Uncompressed memory-mapped two-tier binary dictionaries — combining a high-speed frequency core (`150,000` Russian, `110,000` English, and `110,000` Estonian forms with word N-grams and fuzzy rescue indices) with a minimized morphological surface DAWG covering millions of inflected, technical, compound, and colloquial forms (full Russian Zaliznyak / OpenCorpora paradigms + Wiktionary colloquial vocabulary, two-stage `5M+` Estonian inflections, and expanded English morphology) — alongside quantized `INT8` Weight-Tied GRU hybrid word + subword language models (`V = 32,768`: `24,576` whole words + `8,192` Unigram-Viterbi morphemes and inflectional endings, `D = 160`, `H = 256`) load asynchronously on a background thread at service startup so `onCreate` never blocks the main thread.
- **Productive compounds & OOV guard:** Recognizes and completes productive Russian prefixed compounds (`гидро-`, `электро-`, `авто-`, `нейро-`, `видео-`, `крипто-`, etc. + known stems) and two-stem Estonian compounds on the fly. For completely novel words absent from all tiers, a combined spatial tap-center precision check and character 4-gram phonotactic model suppresses unwanted Space auto-correction when keys were struck cleanly near their centers, while still auto-correcting fat-finger slips and fast two-thumb adjacent transpositions.
- **Early-typo immunity:** Combines continuous 2D `(x, y)` touch-coordinate key-distance substitution costs across the 5-row keypad (normalized across both keyboard width and active keypad height so phone, tablet, and height presets map identically) with a full-word Damerau-Levenshtein fuzzy Trie search (with **no** first-letter lock-in, supporting 1st-character substitutions, skipped opening letters, and position `0–1` transpositions) plus a mid/tail character 3-gram rescue index (`pos >= 1`), recovering words such as `калвиату → клавиатура`, `лвиатур → клавиатура`, `слобщен → сообщение`, `оаботает → работает`, and `прдложени → предложение`.
- **Contextual next-word & inflectional prediction:** Combines personal user bigrams, pruned word bigrams/trigrams, and the on-device `INT8` GRU language model after every committed word + Space (e.g., `жили были дед да ` → `баба`, `доброе ` → `утро`), and decomposes rare or out-of-vocabulary words into stems, grammatical endings, and end-of-word boundaries so case and verb inflections rank contextually without collapsing to `<UNK>`.
- **Bilingual `EN + ET` ("Lazy Estonian") on the English layout:**
  - Queries both **English** and **Estonian** lexicons and neural models simultaneously on the `English` (`QWERTY`) layout without adding a third language to the `Globe` toggle, folding ASCII letters (`a→ä`, `o→õ/ö`, `u→ü`, `s→š`, `z→ž`) and including Estonian/Tallinn proper nouns (`Tallinn`, `Kalamaja`, `Pirita`, `Ülemiste`, `Õismäe`, `Mustamäe`, `Lasnamäe`, `Põhja-Tallinn`, `Tõnismägi`, `Tartu`, `Pärnu`).
  - Unambiguous ASCII-typed Estonian words absent in English (`aitah → aitäh`, `sunnipaev → sünnipäev`, `oismae → Õismäe`, `ulemiste → Ülemiste`) auto-restore diacritics and capitalization on Space.
  - English/Estonian homographs (`too` vs `töö`, `room` vs `rõõm`, `tool` vs `tööl`) default strictly to English in neutral or English sentences (`That is too` never turns into `töö`), and automatically shift priority to Estonian once preceding words in the active sentence establish Estonian context (`Ma olen tool` → `tööl`).
- **Russian `ё` & micro-rules:** Unambiguous Russian `ё` words (`еще → ещё`) auto-restore by default (configurable in Settings), while ambiguous twins (`все` vs `всё`, `oli` vs `õli`) are offered in the suggestion strip rather than forced without strong contextual margin. Optional double-space period (`␣␣ → ". "`) is off by default and configurable in Settings.

### Layer 3 — Gemini Online AI Continuation & `✨` One-Tap Proofread
- **Pause-triggered cloud phrase continuation:** When a Gemini API key is configured and *Cloud phrase suggestions* is enabled (on by default), pausing for `380 ms` after Space in an eligible non-incognito field asynchronously queries `gemini-3.1-flash-lite` (`generateContent`, `thinkingLevel: minimal`, JSON array output) for up to `3` natural 1–2 word continuations matching the active sentence language (`RU`, `EN`, or `ET`) and merges them into the strip. Any key press, cursor move, or field switch immediately cancels the timer and in-flight HTTP call so the suggestion strip never jumps mid-tap.
- **Contextual `✨` AI Proofread tool:** Whenever a Gemini API key is configured, *AI proofread button (✨)* is enabled (on by default), and the current eligible field contains `2` or more words, **`✨` Sparkles** appears inside the right-anchored top-bar tools capsule (between **Settings** and **Clipboard History**). Tapping `✨` proofreads the message via `gemini-3.6-flash` (`generateContent`, `thinkingLevel: minimal`, animating a Sapphire pulse while loading; pinning on the far left when word suggestions are active) — fixing typos, grammar, missing commas, Russian `ё`, and missing Estonian diacritics/capitalization without translating or altering tone — and displays an **`↶` Undo** badge (pinned on the far left during suggestions, or inside the idle capsule) so either tapping `↶` or pressing `Backspace` once restores the exact pre-proofread text.

## 5. Top Toolbar Coexistence, Inline Autofill, Clipboard, Input Behavior & Voice Dictation

- **Permanent Right-Anchored Tools Capsule, Overlay Glide Animation, System Inline Autofill & Dynamic Quick-Paste:**
  - **Idle toolbar (no active word suggestions and no inline autofill, or Clipboard History panel open):** All available tools sit together inside a single right-anchored `34.0 dp`-tall rounded capsule (`#1D2026` fill, `#25272B` `1 dp` border, `6 dp` right margin, `41 dp` per tool, optically centered with equal `7.0 dp` top and bottom clearance above the digit row) in consistent left-to-right order: **Settings (`⚙`)**, optional **`✨` AI Proofread**, **Clipboard History** (clipboard with circular bottom-right clock badge), and optional **Voice Dictation (`🎙`)** on the far right for one-handed thumb reach. Whenever an unconsumed recent clipboard copy (`< 3 min`) exists and Clipboard History is closed, a left-anchored localized Sapphire **Quick-Paste** capsule (`Paste` / `Вставить` with a clean Material clipboard icon, `34.0 dp` height, `#1F2E4D` fill, `#2A3F6B` `1 dp` border) sits at the left edge opposite the tools capsule.
  - **Typing & Inline Autofill (collapsible right capsule):** Whenever word suggestions or system inline autofill chips are active, the right-anchored tools capsule collapses to a compact `38×34 dp` **`( ‹ )`** pill on the right edge (`6 dp` margin), giving suggestions or autofill chips full horizontal room. During typing, any unconsumed recent clipboard copy stays pinned at the left edge as a compact `38×34 dp` Sapphire clean-clipboard icon pill, and active `✨` loading or `↶` Undo states pin at the far left.
  - **Overlay Glide expand/collapse (M3 Emphasized easing):** Tapping **`( ‹ )`** smoothly widens the right-anchored capsule leftward (`320 ms`, Material 3 Emphasized Decelerate `cubic-bezier(0.05, 0.7, 0.1, 1.0)`) with a soft `#121212` gradient backdrop and drop shadow, rotating the chevron `180°` (`‹ → ›`) in sync (`cubic-bezier(0.18, 0.0, 0.0, 1.0)` over the first `82%` of the expand window) as the tools (`⚙`, optional `✨`, clipboard-clock history, optional `🎙`) physically emerge out from behind the chevron through a soft `#1D2026` gradient fade lip while the suggestion strip beneath glides `14 dp` left and gently dims to `52%` opacity (during inline autofill, remote autofill surfaces hide cleanly while expanded). Tapping **`( › )`**, tapping back anywhere on the dimmed suggestions area, activating any tool, pressing any keypad key, or switching fields smoothly retracts the tools back underneath the chevron (`240 ms`, Emphasized Ease-In-Out `cubic-bezier(0.3, 0.0, 0.15, 1.0)`) without losing the active composing word or accidentally inserting a dimmed suggestion.
  - **Center strip coexistence:**
    1. **Active word suggestions:** Whenever the user is actively composing a word (or viewing next-word suggestions when no system inline autofill chips are active and no newer clipboard copy just arrived while idle), the Pure Canvas suggestion strip owns the left/center strip and hides remote autofill surfaces (`setZOrderedOnTop(false)`).
    2. **System Inline Autofill + Quick-Paste:** On Android 11+ (`API 30+` via `UiVersions v1`), up to `8` system inline autofill pills (`34.0 dp` height, `#1F2E4D` fill, `#2A3F6B` `1 dp` border) render inside the full left/center strip to the left of the collapsed `( ‹ )` capsule for passwords, passkeys, addresses, payment cards, and one-time codes alongside the dynamic **Quick-Paste** capsule. Pinned autofill icon actions (`34×34 dp` `#1D2026` pills) dock at the right edge of the strip when unpinned chips are present. Whenever a new system clipboard copy arrives while idle, **Quick-Paste** takes priority until pasted or typing resumes.
    3. **Surface clipping, Z-order & lifecycle:** Remote autofill surfaces update `clipBounds` continuously on layout and horizontal scroll, drop below key popups (`setZOrderedOnTop(false)`) whenever a tap-preview or long-press picker is visible, hide while word suggestions, the expanded tools capsule, Clipboard History, or Voice Dictation are active, and clear on field finish.
- **In-IME Mini-Clipboard History Panel:**
  - Tapping the top-bar Clipboard History icon replaces the 5 key rows below the top toolbar (inside the same active keyboard height) with a vertically scrollable Pure Canvas card list of up to `10` recent non-empty text clips (up to `4,000` characters per item, stored strictly in process RAM without disk persistence; re-copying an existing snippet bumps it to the top).
  - Each card displays a 1–2 line preview (with newlines rendered inline as `↵`) and a trailing `×` button to remove that item; tapping a card pastes its text and returns to the keypad. A bottom control row provides a left-hand keyboard-return button, item count indicator, and right-hand `Clear` / `Очистить` button (or a localized empty-state placeholder when history is empty).
  - **Sensitive clipboard protection:** Clips flagged by Android with `ClipDescription.EXTRA_IS_SENSITIVE` are never read into or stored in Mini-Clipboard History, while still activating the preview-free Quick-Paste capsule.
- **Shift, Caps Lock & Auto-Capitalization:**
  - Single tap from lowercase enters one-shot uppercase (`Shift`), displayed as a filled white upward arrow; committing any letter automatically returns to lowercase.
  - Double-tapping `Shift` within `300 ms` (from lowercase or from an active auto-shift) locks `Caps Lock`, displayed as a filled white upward arrow with an underline bar; tapping `Shift` again returns to lowercase.
  - Uppercase letters render uppercase primary labels, uppercase letter hints (`Ё`, `Ъ`), and uppercase alphabetic long-press alternates (including `ß → ẞ` and `ı → İ`).
  - **Auto-capitalization** (enabled by default, configurable in Settings): inspects `EditorInfo.inputType` capitalization flags (`CAP_SENTENCES`, `CAP_WORDS`, `CAP_CHARACTERS`) while suppressing passwords, email addresses, URIs, filters, phonetic fields, and non-text fields. One-shot `Shift` activates automatically at the start of a field, after `\n`, and after `.`, `!`, `?`, or `…` (including double-space periods and closing quotes/brackets) plus whitespace.
- **Voice Dictation (Top Toolbar Microphone & Gemini Live Transcription):**
  - **Trigger & Suppression:** Tapping the microphone icon in the right-anchored top-bar tools capsule (visible directly when idle, or after tapping `( ‹ )` while typing/autofilling) finalizes any active composing word and enters hands-free voice dictation mode (hidden when disabled in Settings, on Numpad, and on all password variations).
  - **Prerequisite Onboarding:** Missing Gemini API key opens Settings focused on the API key field; missing `RECORD_AUDIO` launches a translucent permission prompt and starts dictation automatically upon grant.
  - **Streaming Audio & Gemini Live Protocol:** Captures `16 kHz` mono `PCM16` microphone audio in `40 ms` (`1280 B`) frames and streams to `models/gemini-transcribe-live-1` over `wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent` (`SMART` or `VERBATIM`), buffering up to `2.0 s` of early audio before `setupComplete`, rendering live `setComposingText` hypotheses, and draining trailing speech up to `650 ms` on stop (auto-stopping after `10 s` initial silence, `8 s` post-speech silence, `9.5 min` max duration, or audio-focus loss).
- **Multi-touch, Popups, Backspace Repeat, Enter & Haptics:**
  - Pressing a second key while a first key is held immediately commits the first key (cancelling pending long-press timers) and activates the second key.
  - Holding a key with alternates for `250 ms` unfurls the tap preview (`135 ms` cubic ease-out) into an interactive 1- or 2-row picker anchored over the key.
  - Tapping `Backspace` deletes one grapheme cluster/emoji (or reverts a 1-tap `✨` proofread or auto-correction). Holding `Backspace` waits `350 ms` and then deletes character-by-character with smooth acceleration (`55 ms → 38 ms → 28 ms → 24 ms` up to `2` graphemes per tick) while preserving Unicode grapheme/emoji safety.
  - Swiping left from `Backspace` on letter and symbol pages (disabled on Numpad and password fields) highlights whole words backward in the editor with selection haptic ticks per word, pausing cleanly at newline boundaries; sliding back right shrinks or cancels the selection at `0` words, and lifting the finger deletes the highlighted span.
  - Sliding horizontally on the bottom space bar (`>= 11 dp`, `|dx| > |dy| × 1.35`) across letter and symbol pages (including password fields; disabled on Numpad) enters 1D cursor trackpad mode: any active composing word is finalized literally without auto-correction (preserving active `✨` undo), the space bar displays its pressed Sapphire fill (`#17233B`) with a `1 dp` `#2A3F6B` border and a clipped graduated ruler scale (`8.5 dp` tick pitch with taller accent ticks every `5` steps and soft edge fades) while all other keys remain stationary, and horizontal dragging steps the caret grapheme-by-grapheme (keeping surrogate pairs, regional flags, CRLF, and ZWJ emojis intact, collapsing active selections toward the drag direction on the first step, applying `2.8 dp` direction-reversal hysteresis, and falling back to horizontal D-pad events only when text exists in that direction so focus never leaves the field) with selection haptic ticks that stop cleanly along with the ruler at text start/end boundaries; secondary pointers are ignored while scrubbing, while multi-touch before activation still commits a normal space.
  - Contextual `Enter` renders `↵`, `Search`, `Go/Next`, `Send`, or `Done` from `EditorInfo.imeOptions`, finalizing active composing text before executing.
  - System keyboard tap haptics fire on `ACTION_DOWN` and long-press haptics on character/symbol popup activation; sound is off.

## 6. Companion App, Settings & Permissions

### Companion App Design Invariants
- **Adaptive & Monochrome Launcher Icon:** Adaptive `Enter-L` vector launcher icon paired with a monochrome vector stencil for Android Material You themed icons.
- **Material 3 Expressive + Light & Dark Theme:** All companion app screens use Material 3 Expressive (expressive motion springs, medium flexible top app bar, emphasized typography, segmented radio lists, and shape-morphing controls) and adapt automatically to Android system Light and Dark themes with edge-to-edge system bars (Dynamic Color on Android 12+ and Sapphire-seeded Light/Dark fallback on Android 8–11).

### Unified Companion & Settings Screen
- **Auto-Hiding Activation Card:** Shown at the top only until Lexis Keyboard is both enabled and selected as the active input method.
- **Typing & suggestions section:**
  - **Keyboard height** connected 3-option button group (**Compact** / **Normal** default / **Tall**) with spatial corner morphing, scaling row heights around the adaptive phone/tablet baseline and mirroring to Device-Protected storage for Direct Boot.
  - **Word suggestions** toggle (enabled by default).
  - **Auto-correction** toggle (enabled by default; dimmed when *Word suggestions* is off).
  - **Restore Russian «ё»** toggle (enabled by default; dimmed when *Word suggestions* is off).
  - **Auto-capitalization** toggle (enabled by default).
  - **Double-space period** toggle (disabled by default).
  - **Personal dictionary** status card displaying the live count of learned on-device words with a one-tap *Clear* button when non-empty.
- **Gemini AI & voice section:**
  - **Cloud phrase suggestions** toggle (enabled by default; dimmed when *Word suggestions* is off).
  - **AI proofread button (✨)** toggle (enabled by default; dimmed when *Word suggestions* is off).
  - **Voice input** toggle (enabled by default).
  - **Transcription mode** segmented radio list (**Smart** default / **Verbatim**) with spatial corner morphing.
  - **Gemini API key** masked field encrypted via Android Keystore (`AES/GCM/NoPadding`, `256-bit`) with cloud/device backups disabled, shared across voice dictation, cloud continuations, and `✨` proofreading.
  - **Microphone access** live `RECORD_AUDIO` status card.
- **Floating Keyboard Test (`Test` Extended FAB):** Slides up a `28 dp` modal bottom sheet docked flush onto the top edge of the IME for live typing, suggestion, autocorrection, and voice testing.

### Permissions Invariant
- Only `android.permission.VIBRATE`, `android.permission.INTERNET`, and `android.permission.RECORD_AUDIO` are declared. No storage, location, contact, or background service permissions are permitted.
