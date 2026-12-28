# Third-Party Notices & Data Attribution

Lexis Keyboard's source code is licensed under the [MIT License](LICENSE).
The project also relies on the following open-source libraries and linguistic datasets used to compile the offline language packs (`app/src/main/assets/{lexicon,minilm}_{en,et,ru}.bin`).

## Runtime Libraries

- **AndroidX Jetpack Compose & Material 3** — Apache License 2.0
- **Kotlin Standard Library** — Apache License 2.0
- **OkHttp** (Square, Inc.) — Apache License 2.0

## Offline Language Pack Training & Lexicon Sources

The offline dictionaries (`LEX1` DAWG + Trie + N-gram tables) and quantized `INT8` GRU models (`MLM1`) are built by [`tools/build_language_assets.py`](tools/build_language_assets.py) from open linguistic resources:

- **OpenCorpora / pymorphy3** (Russian morphological analyzer and Zaliznyak paradigms) — CC BY-SA 3.0 / MIT
- **Universal Dependencies** (`UD_Russian-SynTagRus`, `UD_English-EWT`, `UD_Estonian-EDT`) — CC BY-SA 4.0 / CC BY-NC-SA 4.0
- **OPUS-100** (`en-ru`, `en-et` parallel corpora) — compiled from OPUS open-domain sources
- **Hunspell Dictionaries** (`en_US`, `ru_RU`, `et_EE`) — respective open-source dictionary licenses (LGPL / MPL / MIT)
- **Wiktionary** (`ruwiktionary`, `etwiktionary` title dumps) — CC BY-SA 4.0 / GFDL
- **FrequencyWords / OpenSubtitles** & **wordfreq** — MIT / CC BY-SA 4.0
