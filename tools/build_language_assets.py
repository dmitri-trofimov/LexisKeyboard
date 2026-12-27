#!/usr/bin/env python3
"""
Builds Lexis Keyboard offline language packs (LEX1 binary lexicons + MLM1 INT8 GRU neural LMs)
for English (EN), Estonian (ET), and Russian (RU) from open linguistic corpora.

Outputs to app/src/main/assets/:
  - lexicon_en.bin, lexicon_et.bin, lexicon_ru.bin  (LEX1 format)
  - minilm_en.bin,  minilm_et.bin,  minilm_ru.bin   (MLM1 format)
"""

import collections
import math
import os
import random
import re
import struct
import sys
import time
from pathlib import Path

import numpy as np
import pyarrow.parquet as pq
import torch
import torch.nn as nn
import torch.nn.functional as F

sys.stdout.reconfigure(encoding="utf-8")

SEED = 42
random.seed(SEED)
np.random.seed(SEED)
torch.manual_seed(SEED)

CORPORA_DIR = Path(
    os.environ.get(
        "LEXIS_CORPORA_DIR",
        r"C:\Users\dmitr\.gemini\antigravity\brain\441d42b5-7f57-40dd-8cd2-b755ecc8a364\scratch\ml\corpora",
    )
)
REPO_ROOT = Path(__file__).resolve().parent.parent
ASSETS_DIR = REPO_ROOT / "app" / "src" / "main" / "assets"

LANG_EN = 0
LANG_RU = 1
LANG_ET = 2

FLAG_PROPER_NOUN = 0x01
FLAG_HAS_FOLDED_CHARS = 0x02
FLAG_UNAMBIGUOUS_FOLD = 0x04

EN_ALPHABET = "abcdefghijklmnopqrstuvwxyz"
ET_ALPHABET = "abcdefghijklmnopqrstuvwxyz"
RU_ALPHABET = "абвгдежзийклмнопрстуфхцчшщъыьэюя"  # 'ё' folds to 'е' in trie key

ET_FOLD_MAP = str.maketrans({
    "ä": "a", "ö": "o", "õ": "o", "ü": "u", "š": "s", "ž": "z",
    "Ä": "a", "Ö": "o", "Õ": "o", "Ü": "u", "Š": "s", "Ž": "z",
})

EN_VALID_RE = re.compile(r"^[A-Za-z]+(?:'[A-Za-z]+)?$")
ET_VALID_RE = re.compile(r"^[A-Za-zÄÖÕÜŠŽäöõüšž]+(?:-[A-Za-zÄÖÕÜŠŽäöõüšž]+)?$")
RU_VALID_RE = re.compile(r"^[А-ЯЁа-яё]+(?:-[А-ЯЁа-яё]+)?$")

TOKEN_EN_RE = re.compile(r"[A-Za-z]+(?:'[A-Za-z]+)?")
TOKEN_ET_RE = re.compile(r"[A-Za-zÄÖÕÜŠŽäöõüšž]+(?:-[A-Za-zÄÖÕÜŠŽäöõüšž]+)?")
TOKEN_RU_RE = re.compile(r"[А-ЯЁа-яё]+")

# Authoritative English contractions & proper forms
EN_CANONICAL_OVERRIDES = {
    "i": ("I", True),
    "im": ("I'm", True),
    "ive": ("I've", True),
    "dont": ("don't", True),
    "doesnt": ("doesn't", True),
    "didnt": ("didn't", True),
    "cant": ("can't", True),
    "cannot": ("cannot", False),
    "wont": ("won't", True),
    "wouldnt": ("wouldn't", True),
    "couldnt": ("couldn't", True),
    "shouldnt": ("shouldn't", True),
    "isnt": ("isn't", True),
    "arent": ("aren't", True),
    "wasnt": ("wasn't", True),
    "werent": ("weren't", True),
    "havent": ("haven't", True),
    "hasnt": ("hasn't", True),
    "hadnt": ("hadn't", True),
    "youre": ("you're", True),
    "theyre": ("they're", True),
    "thats": ("that's", True),
    "theres": ("there's", True),
    "heres": ("here's", True),
    "whats": ("what's", True),
    "whos": ("who's", True),
    "aint": ("ain't", True),
}

# Known common typo strings that frequently appear in subtitle dumps and MUST NEVER be in dictionary
EN_TYPO_BLACKLIST = {
    "teh", "recieve", "beleive", "wierd", "thier", "definately", "seperate", "occured",
    "untill", "wich", "becuase", "adress", "alot", "begining", "enviroment", "goverment",
    "happier" if False else "happend", "knowlege", "neccessary", "occurence", "publically",
    "realy", "truely", "tommorow", "tonihgt", "freind", "lenght", "strenght", "heigth",
}

RU_TYPO_BLACKLIST = {
    "привте", "првиет", "калвиатура", "квлиатура", "слобщение", "оаботает", "вообщем",
    "ихний", "евоный", "зделать", "здеся", "симпотичный", "извени", "извените", "пожалуста",
    "координально", "экспрессо", "ложить", "попробывать", "придти", "будующее", "следущий",
}

# Curated Estonian & Tallinn proper nouns and high-frequency diacritic words
ET_CURATED_WORDS = [
    ("Tallinn", 250000), ("Tallinna", 240000), ("Tallinnas", 220000), ("Tallinnast", 120000),
    ("Tallinnasse", 110000), ("Eesti", 300000), ("Eestis", 240000), ("Eestisse", 110000),
    ("Padriku", 65000), ("Pirita", 95000), ("Pirital", 60000), ("Ülemiste", 140000),
    ("Õismäe", 120000), ("Väike-Õismäe", 75000), ("Mustamäe", 130000), ("Mustamäel", 80000),
    ("Lasnamäe", 135000), ("Lasnamäel", 85000), ("Kristiine", 115000), ("Põhja-Tallinn", 95000),
    ("Haabersti", 95000), ("Nõmme", 115000), ("Nõmmel", 75000), ("Kesklinn", 110000),
    ("Kesklinnas", 85000), ("Tõnismägi", 80000), ("Tõnismäe", 75000), ("Kadriorg", 95000),
    ("Kadrioru", 85000), ("Kalamaja", 105000), ("Telliskivi", 95000), ("Kopli", 85000),
    ("Kakumäe", 85000), ("Viimsi", 105000), ("Maardu", 80000), ("Peetri", 85000),
    ("Jüri", 85000), ("Laagri", 80000), ("Tabasalu", 75000), ("Keila", 80000),
    ("Saue", 70000), ("Saku", 70000), ("Tartu", 220000), ("Tartus", 160000),
    ("Pärnu", 180000), ("Pärnus", 130000), ("Narva", 140000), ("Viljandi", 110000),
    ("Rakvere", 105000), ("Kuressaare", 100000), ("Võru", 95000), ("Valga", 85000),
    ("Haapsalu", 95000), ("Jõhvi", 95000), ("Paide", 85000), ("Põlva", 80000),
    ("Rapla", 80000), ("Jõgeva", 80000), ("Kärdla", 70000), ("Kohtla-Järve", 85000),
    ("Saaremaa", 115000), ("Saaremaal", 80000), ("Hiiumaa", 90000), ("Järvevana", 85000),
    ("Sõpruse", 90000), ("Paldiski", 80000), ("Vabaduse", 95000), ("Viru", 100000),
    ("aitäh", 260000), ("tänan", 220000), ("tänu", 180000), ("palun", 260000),
    ("tere", 280000), ("tervist", 140000), ("sünnipäev", 130000), ("sünnipäeva", 135000),
    ("sünnipäevaks", 110000), ("pühapäev", 120000), ("pühapäeval", 115000),
    ("esmaspäev", 115000), ("esmaspäeval", 115000), ("teisipäev", 110000),
    ("kolmapäev", 110000), ("neljapäev", 110000), ("reede", 125000), ("reedel", 120000),
    ("laupäev", 120000), ("laupäeval", 115000), ("küsimus", 160000), ("küsimuse", 110000),
    ("töö", 240000), ("tööl", 185000), ("tööle", 190000), ("tööd", 200000),
    ("töölt", 115000), ("tööleping", 95000), ("töölepingu", 95000), ("õigus", 160000),
    ("täna", 250000), ("homme", 210000), ("ülehomme", 105000), ("üleeile", 90000),
    ("väga", 290000), ("hästi", 240000), ("kõik", 280000), ("võib", 220000),
    ("võimalik", 170000), ("järgmine", 150000), ("ühendus", 110000), ("ühistransport", 85000),
    ("õhtu", 150000), ("õhtust", 145000), ("õhtul", 165000), ("öö", 145000),
    ("ööd", 165000), ("päev", 180000), ("päeva", 195000), ("garaaž", 75000),
    ("šokolaad", 85000), ("šokolaadi", 80000), ("tšekk", 70000),
]

# Curated Russian folklore, idioms & everyday phrases to enrich conversational + literary priors
RU_SEED_SENTENCES = [
    "жили были дед да баба",
    "жили были старик со старухой",
    "жили были дед и баба и была у них курочка ряба",
    "с днём рождения желаю счастья здоровья и успехов",
    "доброе утро хорошего тебе дня",
    "добрый день подскажите пожалуйста",
    "добрый вечер как прошёл твой день",
    "спокойной ночи сладких снов",
    "большое спасибо за помощь",
    "пожалуйста дай знать когда освободишься",
    "я вчера купил зерновой кофе и забыл купить к нему молоко",
    "сварил утром крепкий кофе с молоком",
    "ни пуха ни пера к чёрту",
    "потому что это ещё не всё",
    "тем не менее всё идёт по плану",
    "к сожалению сегодня не получится встретиться",
    "давай созвонимся через десять минут",
    "отправил тебе сообщение и документы на почту",
] * 120

ET_SEED_SENTENCES = [
    "tere hommikust kuidas sul läheb",
    "tere päevast mul on üks küsimus",
    "tere õhtust suur tänu abi eest",
    "head ööd ja ilusaid unenägusid",
    "head aega näeme homme hommikul",
    "palju õnne sünnipäevaks",
    "ma olen täna tööl ja tulen õhtul koju",
    "mul on täna väga palju tööd",
    "kas sa oled juba kodus või veel tööl",
    "suur aitäh sulle kõige eest",
    "ma elan tallinnas pirita linnaosas",
    "kohtume homme ülemiste keskuses",
    "sõidan bussiga kesklinnast mustamäele",
] * 120

EN_SEED_SENTENCES = [
    "thank you very much for your help",
    "i am looking forward to hearing from you soon",
    "please let me know if you have any questions",
    "good morning hope you have a great day",
    "happy birthday wish you all the best",
    "that is too much work for one day",
    "i will be back in the room soon",
    "i don't know what to do about it",
    "it's a really nice place to live in tallinn",
] * 120


def normalize_key(word: str, lang: int) -> str:
    if lang == LANG_RU:
        return "".join(ch for ch in word.lower().replace("ё", "е") if "а" <= ch <= "я")
    elif lang == LANG_ET:
        folded = word.translate(ET_FOLD_MAP).lower()
        return "".join(ch for ch in folded if "a" <= ch <= "z")
    else:
        folded = word.lower().replace("'", "")
        return "".join(ch for ch in folded if "a" <= ch <= "z")


def decode_hunspell_bytes(raw: bytes, aff_raw: bytes) -> tuple[str, str]:
    enc = "utf-8"
    for line in aff_raw.splitlines()[:40]:
        s = line.decode("latin1", errors="ignore").strip()
        if s.upper().startswith("SET "):
            cand = s.split()[1].strip()
            if "KOI8" in cand.upper():
                enc = "koi8-r"
            elif "1251" in cand:
                enc = "cp1251"
            elif "8859-15" in cand:
                enc = "iso-8859-15"
            elif "8859-1" in cand:
                enc = "latin1"
            elif "UTF" in cand.upper():
                enc = "utf-8"
            break
    return raw.decode(enc, errors="ignore"), aff_raw.decode(enc, errors="ignore")


def expand_hunspell_simple(dic_path: Path, aff_path: Path, max_forms_per_stem: int = 28) -> set[str]:
    """Expands single-stage PFX/SFX Hunspell rules to gather authoritative inflected forms."""
    dic_txt, aff_txt = decode_hunspell_bytes(dic_path.read_bytes(), aff_path.read_bytes())
    flag_mode = "char"
    sfx_rules = collections.defaultdict(list)
    pfx_rules = collections.defaultdict(list)

    for line in aff_txt.splitlines():
        line = line.strip()
        if not line or line.startswith("#"):
            continue
        parts = line.split()
        if parts[0] == "FLAG" and len(parts) >= 2:
            if parts[1] == "long":
                flag_mode = "long"
            elif parts[1] == "num":
                flag_mode = "num"
        elif parts[0] in ("SFX", "PFX") and len(parts) >= 5 and parts[2] not in ("Y", "N"):
            kind, flag, strip, add_raw, cond = parts[0], parts[1], parts[2], parts[3], parts[4]
            strip = "" if strip == "0" else strip
            add = "" if add_raw == "0" else add_raw.split("/")[0]
            try:
                cond_re = None if cond == "." else re.compile(
                    (f".*{cond}$") if kind == "SFX" else (f"^{cond}.*")
                )
            except re.error:
                continue
            if kind == "SFX":
                sfx_rules[flag].append((strip, add, cond_re))
            else:
                pfx_rules[flag].append((strip, add, cond_re))

    def parse_flags(flag_str: str) -> list[str]:
        if not flag_str:
            return []
        if flag_mode == "long":
            return [flag_str[i:i + 2] for i in range(0, len(flag_str), 2)]
        elif flag_mode == "num":
            return flag_str.split(",")
        return list(flag_str)

    forms = set()
    lines = dic_txt.splitlines()
    for line in lines[1:]:
        line = line.strip()
        if not line or line.startswith("#") or line.startswith("/"):
            continue
        token = line.split()[0]
        if "/" in token:
            stem, fstr = token.split("/", 1)
        else:
            stem, fstr = token, ""
        if not stem or any(ch.isdigit() for ch in stem):
            continue
        forms.add(stem)
        count = 0
        for fl in parse_flags(fstr):
            for strip, add, cond_re in sfx_rules.get(fl, ()):
                if cond_re is not None and not cond_re.match(stem):
                    continue
                if strip and not stem.endswith(strip):
                    continue
                base = stem[:-len(strip)] if strip else stem
                forms.add(base + add)
                count += 1
                if count >= max_forms_per_stem:
                    break
            if count >= max_forms_per_stem:
                break
    return forms


def extract_conllu_sentences(paths: list[Path]) -> list[str]:
    sents = []
    for p in paths:
        if not p.exists():
            continue
        for line in p.read_text(encoding="utf-8", errors="ignore").splitlines():
            if line.startswith("# text = "):
                sents.append(line[9:].strip())
    return sents


def extract_opus_sentences(parquet_path: Path, lang_key: str, max_rows: int = 650_000) -> list[str]:
    if not parquet_path.exists():
        return []
    table = pq.read_table(parquet_path, columns=["translation"])
    col = table.column("translation").to_pylist()
    out = []
    for item in col[:max_rows]:
        if isinstance(item, dict):
            s = item.get(lang_key)
            if s and len(s) >= 4:
                out.append(s)
    return out


def load_freq_words(path: Path, max_lines: int = 300_000) -> dict[str, int]:
    freqs = {}
    for idx, line in enumerate(path.read_text(encoding="utf-8", errors="ignore").splitlines()):
        if idx >= max_lines:
            break
        parts = line.strip().split()
        if len(parts) == 2 and parts[1].isdigit():
            freqs[parts[0]] = int(parts[1])
    return freqs


def build_russian_vocab_and_corpus():
    print("\n=== [RU] Building Russian vocabulary & sentences ===", flush=True)
    t0 = time.time()
    hunspell_forms = expand_hunspell_simple(CORPORA_DIR / "ru_RU.dic", CORPORA_DIR / "ru_RU.aff")
    print(f"  Hunspell RU expanded forms: {len(hunspell_forms):,}", flush=True)

    # Map normalized 'е' form -> set of valid Hunspell forms (case-folded)
    yo_map = collections.defaultdict(set)
    valid_lower = set()
    proper_case = {}
    for f in hunspell_forms:
        if not RU_VALID_RE.match(f) or "-" in f:
            continue
        low = f.lower()
        valid_lower.add(low)
        no_yo = low.replace("ё", "е")
        yo_map[no_yo].add(low)
        if f[0].isupper() and low not in valid_lower:
            proper_case[low] = f

    # Also read SynTagRus (authoritative 'ё' usage!)
    syntagrus_sents = extract_conllu_sentences([
        CORPORA_DIR / "ru_syntagrus_a.conllu",
        CORPORA_DIR / "ru_syntagrus_b.conllu",
        CORPORA_DIR / "ru_syntagrus_c.conllu",
    ])
    syntagrus_counts = collections.Counter()
    for s in syntagrus_sents:
        for tok in TOKEN_RU_RE.findall(s):
            low = tok.lower()
            syntagrus_counts[low] += 1
            no_yo = low.replace("ё", "е")
            if "ё" in low:
                yo_map[no_yo].add(low)

    # Unambiguous 'ё' mapping: 'е'-only spelling is NOT in Hunspell (or <1% in SynTagRus while ё form >= 8)
    unambiguous_yo: dict[str, str] = {}
    for no_yo, variants in yo_map.items():
        yo_variants = [v for v in variants if "ё" in v]
        if len(yo_variants) == 1:
            yv = yo_variants[0]
            has_plain_e_in_hunspell = no_yo in variants
            e_cnt = syntagrus_counts[no_yo]
            yo_cnt = syntagrus_counts[yv]
            if not has_plain_e_in_hunspell or (yo_cnt >= 10 and e_cnt == 0):
                unambiguous_yo[no_yo] = yv

    # Guarantee high-value everyday unambiguous ё words
    guaranteed_unambiguous_yo = {
        "еще": "ещё", "елка": "ёлка", "елки": "ёлки", "елку": "ёлку", "ежик": "ёжик",
        "идет": "идёт", "придет": "придёт", "уйдет": "уйдёт", "найдет": "найдёт",
        "пойдет": "пойдёт", "пройдет": "пройдёт", "дойдет": "дойдёт", "зайдет": "зайдёт",
        "живет": "живёт", "ждет": "ждёт", "берет": "берёт", "дает": "даёт", "встает": "встаёт",
        "счет": "счёт", "счета": "счёта", "теплый": "тёплый", "теплая": "тёплая", "теплое": "тёплое",
        "ребенок": "ребёнок", "ребенка": "ребёнка", "ребенку": "ребёнку",
        "черный": "чёрный", "черная": "чёрная", "желтый": "жёлтый", "зеленый": "зелёный",
        "легкий": "лёгкий", "легкая": "лёгкая", "тяжелый": "тяжёлый", "серьезно": "серьёзно",
        "серьезный": "серьёзный", "вперед": "вперёд", "трех": "трёх", "четырех": "четырёх",
        "звезды": "звёзды", "слезы": "слёзы", "определенно": "определённо", "дешево": "дёшево",
        "дешевый": "дешёвый", "котенок": "котёнок", "самолет": "самолёт", "вертолет": "вертолёт",
        "ковер": "ковёр", "актер": "актёр", "режиссер": "режиссёр", "шофер": "шофёр",
        "моем" if False else "мое": "моё", "твое": "твоё", "свое": "своё", "нее": "неё", "ее": "её",
    }
    unambiguous_yo.update(guaranteed_unambiguous_yo)
    # Ensure ambiguous pairs stay BOTH valid and NEVER forced blindly
    ambiguous_pairs = [
        ("все", "всё"), ("узнаем", "узнаём"), ("небо", "нёбо"),
        ("совершенный", "совершённый"), ("совершенно", "совершённо"), ("мел", "мёл"), ("сел", "сёл"),
    ]
    for e_form, yo_form in ambiguous_pairs:
        unambiguous_yo.pop(e_form, None)

    opus_sents = extract_opus_sentences(CORPORA_DIR / "opus100_en-ru_0.parquet", "ru", max_rows=600_000)
    all_sents = syntagrus_sents + opus_sents + RU_SEED_SENTENCES
    print(f"  Total RU sentences: {len(all_sents):,}", flush=True)

    raw_freqs = load_freq_words(CORPORA_DIR / "ru_full.txt", max_lines=320_000)
    word_counts = collections.Counter()

    # Ingest FrequencyWords with unambiguous ё canonicalization & Hunspell/SynTagRus validation
    for w, cnt in raw_freqs.items():
        low = w.lower()
        if low in RU_TYPO_BLACKLIST or not RU_VALID_RE.match(low) or "-" in low:
            continue
        if len(low) == 1 and low not in ("я", "в", "и", "к", "о", "с", "у", "а"):
            continue
        canon = unambiguous_yo.get(low, low)
        if canon in valid_lower or canon in unambiguous_yo.values() or syntagrus_counts[canon] >= 2 or cnt >= 45:
            word_counts[canon] += cnt

    # Boost from tokenized corpus sentences & canonicalize unambiguous ё in sentences too
    tokenized_sents: list[list[str]] = []
    for s in all_sents:
        toks = []
        for raw_tok in TOKEN_RU_RE.findall(s):
            low = raw_tok.lower()
            if low in RU_TYPO_BLACKLIST:
                continue
            canon = unambiguous_yo.get(low, low)
            toks.append(canon)
            if len(canon) > 1 or canon in ("я", "в", "и", "к", "о", "с", "у", "а"):
                if canon in valid_lower or canon in unambiguous_yo.values() or syntagrus_counts[canon] >= 2:
                    word_counts[canon] += 3
        if len(toks) >= 2:
            tokenized_sents.append(toks)

    # Ensure both sides of ambiguous pairs have healthy representation
    word_counts["всё"] = max(word_counts["всё"], int(word_counts["все"] * 0.88))
    for _, yv in guaranteed_unambiguous_yo.items():
        word_counts[yv] = max(word_counts[yv], 5000)

    top_words = [w for w, _ in word_counts.most_common(105_000) if normalize_key(w, LANG_RU)]
    unambig_targets = set(unambiguous_yo.values())
    entries = []
    for w in top_words:
        key = normalize_key(w, LANG_RU)
        flags = 0
        if "ё" in w:
            flags |= FLAG_HAS_FOLDED_CHARS
            if w in unambig_targets:
                flags |= FLAG_UNAMBIGUOUS_FOLD
        entries.append((w, key, word_counts[w], flags))

    print(f"  Final RU lexicon: {len(entries):,} words in {time.time() - t0:.1f}s", flush=True)
    return entries, tokenized_sents, RU_ALPHABET


def build_english_vocab_and_corpus():
    print("\n=== [EN] Building English vocabulary & sentences ===", flush=True)
    t0 = time.time()
    hunspell_forms = expand_hunspell_simple(CORPORA_DIR / "en_US.dic", CORPORA_DIR / "en_US.aff")
    valid_lower = set()
    only_capitalized = {}
    seen_lower_in_dic = set()
    for f in hunspell_forms:
        if not EN_VALID_RE.match(f):
            continue
        low = f.lower()
        valid_lower.add(low)
        if f.islower():
            seen_lower_in_dic.add(low)
        elif f[0].isupper():
            only_capitalized[low] = f
    for low in seen_lower_in_dic:
        only_capitalized.pop(low, None)

    ewt_sents = extract_conllu_sentences([CORPORA_DIR / "en_ewt_train.conllu"])
    opus_sents = extract_opus_sentences(CORPORA_DIR / "opus100_en-ru_0.parquet", "en", max_rows=550_000)
    all_sents = ewt_sents + opus_sents + EN_SEED_SENTENCES
    print(f"  Total EN sentences: {len(all_sents):,}", flush=True)

    raw_freqs = load_freq_words(CORPORA_DIR / "en_full.txt", max_lines=260_000)
    word_counts = collections.Counter()

    for w, cnt in raw_freqs.items():
        low = w.lower()
        if low in EN_TYPO_BLACKLIST or not EN_VALID_RE.match(low):
            continue
        if len(low) == 1 and low not in ("a", "i"):
            continue
        if low in EN_CANONICAL_OVERRIDES:
            disp, _ = EN_CANONICAL_OVERRIDES[low]
            word_counts[disp] += cnt
        elif low in valid_lower or cnt >= 60:
            disp = only_capitalized.get(low, low)
            word_counts[disp] += cnt

    # Add standard contractions & tech/place names explicitly
    curated_en = [
        ("I", 5_000_000), ("I'm", 950_000), ("don't", 1_200_000), ("it's", 1_100_000),
        ("you're", 650_000), ("that's", 700_000), ("can't", 750_000), ("won't", 420_000),
        ("didn't", 580_000), ("doesn't", 460_000), ("isn't", 420_000), ("aren't", 250_000),
        ("wasn't", 340_000), ("weren't", 180_000), ("haven't", 260_000), ("hasn't", 160_000),
        ("wouldn't", 290_000), ("couldn't", 310_000), ("shouldn't", 190_000),
        ("I've", 440_000), ("I'll", 480_000), ("I'd", 360_000), ("we're", 380_000),
        ("they're", 340_000), ("let's", 390_000), ("there's", 360_000), ("what's", 380_000),
        ("here's", 220_000), ("who's", 160_000), ("Tallinn", 95_000), ("Estonia", 90_000),
        ("Estonian", 70_000), ("GitHub", 75_000), ("Android", 85_000), ("Google", 110_000),
        ("Telegram", 80_000),
    ]
    for disp, boost in curated_en:
        word_counts[disp] = max(word_counts[disp], boost)

    canon_by_lower = {w.lower(): w for w in word_counts}
    for k, (disp, _) in EN_CANONICAL_OVERRIDES.items():
        canon_by_lower[k] = disp

    tokenized_sents: list[list[str]] = []
    for s in all_sents:
        toks = []
        for raw_tok in TOKEN_EN_RE.findall(s):
            low = raw_tok.lower()
            if low in EN_TYPO_BLACKLIST:
                continue
            disp = canon_by_lower.get(low, low)
            toks.append(disp)
            if disp in word_counts:
                word_counts[disp] += 2
        if len(toks) >= 2:
            tokenized_sents.append(toks)

    top_words = [w for w, _ in word_counts.most_common(75_000) if normalize_key(w, LANG_EN)]
    unambig_set = {disp for _, (disp, unamb) in EN_CANONICAL_OVERRIDES.items() if unamb}
    entries = []
    for w in top_words:
        key = normalize_key(w, LANG_EN)
        flags = 0
        if w[0].isupper():
            flags |= FLAG_PROPER_NOUN
        if "'" in w or w[0].isupper():
            flags |= FLAG_HAS_FOLDED_CHARS
        if w in unambig_set:
            flags |= FLAG_UNAMBIGUOUS_FOLD
        entries.append((w, key, word_counts[w], flags))

    print(f"  Final EN lexicon: {len(entries):,} words in {time.time() - t0:.1f}s", flush=True)
    return entries, tokenized_sents, EN_ALPHABET


def build_estonian_vocab_and_corpus():
    print("\n=== [ET] Building Estonian vocabulary & sentences ===", flush=True)
    t0 = time.time()
    # Read stems & capitalized proper nouns from et_EE.dic (fast stem scan + 1-level suffix)
    hunspell_forms = expand_hunspell_simple(
        CORPORA_DIR / "et_EE.dic", CORPORA_DIR / "et_EE.aff", max_forms_per_stem=12
    )
    print(f"  Hunspell ET expanded forms: {len(hunspell_forms):,}", flush=True)

    valid_lower = set()
    proper_case = {}
    seen_lower = set()
    for f in hunspell_forms:
        clean = f.replace("_", "").replace("=", "")
        if not ET_VALID_RE.match(clean):
            continue
        low = clean.lower()
        valid_lower.add(low)
        if clean.islower():
            seen_lower.add(low)
        elif clean[0].isupper():
            proper_case[low] = clean
    for low in seen_lower:
        proper_case.pop(low, None)

    edt_sents = extract_conllu_sentences([CORPORA_DIR / "et_edt_train.conllu"])
    opus_sents = extract_opus_sentences(CORPORA_DIR / "opus100_en-et_0.parquet", "et", max_rows=600_000)
    all_sents = edt_sents + opus_sents + ET_SEED_SENTENCES
    print(f"  Total ET sentences: {len(all_sents):,}", flush=True)

    raw_freqs = load_freq_words(CORPORA_DIR / "et_full.txt", max_lines=250_000)
    word_counts = collections.Counter()

    # Count words from EDT gold corpus first
    edt_counts = collections.Counter()
    for s in edt_sents:
        for tok in TOKEN_ET_RE.findall(s):
            edt_counts[tok.lower()] += 1

    curated_map = {}
    for disp, boost in ET_CURATED_WORDS:
        curated_map[disp.lower()] = disp
        word_counts[disp] = max(word_counts[disp], boost)

    for w, cnt in raw_freqs.items():
        low = w.lower()
        if not ET_VALID_RE.match(low):
            continue
        if len(low) == 1 and low not in ("a", "e", "i", "o", "u"):
            continue
        if low in curated_map:
            word_counts[curated_map[low]] += cnt
        elif low in valid_lower or edt_counts[low] >= 2 or cnt >= 35:
            disp = proper_case.get(low, low)
            word_counts[disp] += cnt

    canon_by_lower = {w.lower(): w for w in word_counts}
    canon_by_lower.update(curated_map)

    tokenized_sents: list[list[str]] = []
    for s in all_sents:
        toks = []
        for raw_tok in TOKEN_ET_RE.findall(s):
            low = raw_tok.lower()
            disp = canon_by_lower.get(low)
            if disp is None:
                if edt_counts[low] >= 2:
                    disp = proper_case.get(low, low)
                    word_counts[disp] += 4
                    canon_by_lower[low] = disp
                else:
                    disp = low
            else:
                word_counts[disp] += 3
            toks.append(disp)
        if len(toks) >= 2:
            tokenized_sents.append(toks)

    top_words = [w for w, _ in word_counts.most_common(75_000) if normalize_key(w, LANG_ET)]

    # Group by folded ASCII key to decide FLAG_UNAMBIGUOUS_FOLD accurately
    by_key = collections.defaultdict(list)
    for w in top_words:
        by_key[normalize_key(w, LANG_ET)].append((w, word_counts[w]))

    entries = []
    for w in top_words:
        key = normalize_key(w, LANG_ET)
        cnt = word_counts[w]
        flags = 0
        if w[0].isupper():
            flags |= FLAG_PROPER_NOUN
        has_diacritic = any(ch in "äöõüšžÄÖÕÜŠŽ-" for ch in w)
        if has_diacritic or w[0].isupper():
            flags |= FLAG_HAS_FOLDED_CHARS
            siblings = by_key[key]
            # Check if plain ASCII lowercase form itself is a real competing Estonian word (like 'oli' vs 'õli')
            plain_cnt = sum(sc for sw, sc in siblings if sw.lower() == key)
            best_folded_word = max(siblings, key=lambda x: x[1])[0]
            if w == best_folded_word and plain_cnt < cnt * 0.08:
                flags |= FLAG_UNAMBIGUOUS_FOLD
        entries.append((w, key, cnt, flags))

    print(f"  Final ET lexicon: {len(entries):,} words in {time.time() - t0:.1f}s", flush=True)
    return entries, tokenized_sents, ET_ALPHABET


def compile_lex1_binary(
    lang_code: int,
    alphabet: str,
    entries: list[tuple[str, str, int, int]],
    tokenized_sents: list[list[str]],
    out_path: Path,
):
    t0 = time.time()
    sym_map = {ch: i for i, ch in enumerate(alphabet)}
    n_words = len(entries)
    word_to_id = {w: idx for idx, (w, _, _, _) in enumerate(entries)}

    total_count = sum(c for _, _, c, _ in entries) + n_words
    word_log_prob_q = np.zeros(n_words, dtype=np.uint16)
    word_flags = np.zeros(n_words, dtype=np.uint8)
    utf8_chunks = []
    word_offsets = [0]

    for idx, (disp, key, cnt, flags) in enumerate(entries):
        log_p = math.log((cnt + 1.0) / total_count)
        q = int(round((log_p + 20.0) * 3000.0))
        word_log_prob_q[idx] = max(1, min(65535, q))
        word_flags[idx] = flags
        b = disp.encode("utf-8")
        utf8_chunks.append(b)
        word_offsets.append(word_offsets[-1] + len(b))

    utf8_pool = b"".join(utf8_chunks)
    if len(utf8_pool) % 4 != 0:
        utf8_pool += b"\x00" * (4 - (len(utf8_pool) % 4))

    # Build Trie
    children: list[dict[int, int]] = [{}]
    terminals: list[list[int]] = [[]]
    max_sub_q: list[int] = [0]

    for wid, (_, key, _, _) in enumerate(entries):
        q = int(word_log_prob_q[wid])
        node = 0
        if q > max_sub_q[0]:
            max_sub_q[0] = q
        valid = True
        for ch in key:
            s = sym_map.get(ch)
            if s is None:
                valid = False
                break
            nxt = children[node].get(s)
            if nxt is None:
                nxt = len(children)
                children.append({})
                terminals.append([])
                max_sub_q.append(q)
                children[node][s] = nxt
            else:
                if q > max_sub_q[nxt]:
                    max_sub_q[nxt] = q
            node = nxt
        if valid and len(terminals[node]) < 7:
            terminals[node].append(wid)

    n_nodes = len(children)
    node_records = bytearray(n_nodes * 12)
    edges_list = []
    terms_list = []

    for u in range(n_nodes):
        e_start = len(edges_list)
        sorted_edges = sorted(children[u].items())
        for sym, child_id in sorted_edges:
            edges_list.append(((sym & 0xFF) << 24) | (child_id & 0x00FFFFFF))
        e_cnt = len(sorted_edges)

        t_start = len(terms_list)
        t_ids = terminals[u][:7]
        terms_list.extend(t_ids)
        t_cnt = len(t_ids)

        edge_pack = ((e_cnt & 0x3F) << 26) | (e_start & 0x03FFFFFF)
        term_pack = ((t_cnt & 0x3F) << 26) | (t_start & 0x03FFFFFF)
        struct.pack_into("<IIHH", node_records, u * 12, edge_pack, term_pack, max_sub_q[u], 0)

    # Build Mid/Tail Character 3-Gram Rescue Index (pos >= 1, len >= 5, top 50,000 words)
    trigram_map = collections.defaultdict(list)
    rescue_limit = min(n_words, 50_000)
    for wid in range(rescue_limit):
        key = entries[wid][1]
        if len(key) < 5:
            continue
        seen_tg = set()
        for pos in range(1, len(key) - 2):
            s0 = sym_map.get(key[pos])
            s1 = sym_map.get(key[pos + 1])
            s2 = sym_map.get(key[pos + 2])
            if s0 is None or s1 is None or s2 is None:
                continue
            tg_key = (s0 << 12) | (s1 << 6) | s2
            if tg_key not in seen_tg:
                seen_tg.add(tg_key)
                lst = trigram_map[tg_key]
                if len(lst) < 64:
                    lst.append(wid)

    sorted_tg_keys = sorted(trigram_map.keys())
    tg_offsets = [0]
    tg_postings = []
    for k in sorted_tg_keys:
        lst = trigram_map[k]
        tg_postings.extend(lst)
        tg_offsets.append(len(tg_postings))

    # Extract Context Word Bigrams & Trigrams
    unigram_c = collections.Counter()
    bigram_c = collections.defaultdict(collections.Counter)
    trigram_c = collections.defaultdict(collections.Counter)

    for sent in tokenized_sents:
        ids = [word_to_id.get(tok, -1) for tok in sent]
        for i, wid in enumerate(ids):
            if wid < 0 or wid >= 65535:
                continue
            unigram_c[wid] += 1
            if i >= 1 and 0 <= ids[i - 1] < 65535:
                bigram_c[ids[i - 1]][wid] += 1
            if i >= 2 and 0 <= ids[i - 2] < 65535 and 0 <= ids[i - 1] < 65535:
                pair_key = (ids[i - 2] << 32) | ids[i - 1]
                trigram_c[pair_key][wid] += 1

    # Prune and quantize top bigrams (up to 16 top targets per prevWord, min count >= 3)
    bg_prev_ids = []
    bg_offsets = [0]
    bg_targets = []
    for prev_id in sorted(bigram_c.keys()):
        ctr = bigram_c[prev_id]
        total_prev = sum(ctr.values())
        if total_prev < 4:
            continue
        scored = []
        for target_id, cnt in ctr.most_common(24):
            if cnt < 3 and total_prev > 15:
                continue
            log_cond = math.log(cnt / total_prev)  # in [-12, 0]
            q14 = max(1, min(16383, int(round((log_cond + 12.0) * 1365.0))))
            scored.append((q14, target_id))
            if len(scored) >= 14:
                break
        if scored:
            scored.sort(reverse=True)
            bg_prev_ids.append(prev_id)
            for q14, tid in scored:
                bg_targets.append(((q14 & 0x3FFF) << 18) | (tid & 0x3FFFF))
            bg_offsets.append(len(bg_targets))

    # Prune and quantize top word trigrams (up to 10 top targets per (w1, w2), min count >= 3)
    tp_keys = []
    tp_offsets = [0]
    tp_targets = []
    # Keep top 160,000 trigram contexts by frequency
    ranked_tp = sorted(trigram_c.items(), key=lambda kv: sum(kv[1].values()), reverse=True)[:160_000]
    ranked_tp.sort(key=lambda kv: kv[0])
    for pair_key, ctr in ranked_tp:
        total_pair = sum(ctr.values())
        if total_pair < 3:
            continue
        scored = []
        for target_id, cnt in ctr.most_common(12):
            if cnt < 2:
                continue
            log_cond = math.log(cnt / total_pair)
            q14 = max(1, min(16383, int(round((log_cond + 12.0) * 1365.0))))
            scored.append((q14, target_id))
            if len(scored) >= 8:
                break
        if scored:
            scored.sort(reverse=True)
            tp_keys.append(pair_key)
            for q14, tid in scored:
                tp_targets.append(((q14 & 0x3FFF) << 18) | (tid & 0x3FFFF))
            tp_offsets.append(len(tp_targets))

    with open(out_path, "wb") as f:
        header = struct.pack(
            "<IIIIIIIIII",
            0x3158454C,  # "LEX1"
            1,
            lang_code,
            n_words,
            n_nodes,
            len(sorted_tg_keys),
            len(bg_prev_ids),
            len(tp_keys),
            len(alphabet),
            0,
        )
        f.write(header)
        # Alphabet uint16[] + pad to 4 bytes
        alpha_u16 = np.array([ord(c) for c in alphabet], dtype="<u2").tobytes()
        if len(alpha_u16) % 4 != 0:
            alpha_u16 += b"\x00" * (4 - (len(alpha_u16) % 4))
        f.write(alpha_u16)

        # Words
        f.write(np.array(word_offsets, dtype="<i4").tobytes())
        q_bytes = word_log_prob_q.astype("<u2").tobytes()
        if len(q_bytes) % 4 != 0:
            q_bytes += b"\x00" * (4 - (len(q_bytes) % 4))
        f.write(q_bytes)
        fl_bytes = word_flags.tobytes()
        if len(fl_bytes) % 4 != 0:
            fl_bytes += b"\x00" * (4 - (len(fl_bytes) % 4))
        f.write(fl_bytes)
        f.write(struct.pack("<I", len(utf8_pool)))
        f.write(utf8_pool)

        # Trie
        f.write(node_records)
        f.write(struct.pack("<II", len(edges_list), len(terms_list)))
        f.write(np.array(edges_list, dtype="<u4").tobytes())
        f.write(np.array(terms_list, dtype="<i4").tobytes())

        # Character Trigram Rescue
        f.write(struct.pack("<I", len(tg_postings)))
        f.write(np.array(sorted_tg_keys, dtype="<i4").tobytes())
        f.write(np.array(tg_offsets, dtype="<i4").tobytes())
        f.write(np.array(tg_postings, dtype="<i4").tobytes())

        # Word Bigrams
        f.write(struct.pack("<I", len(bg_targets)))
        f.write(np.array(bg_prev_ids, dtype="<i4").tobytes())
        f.write(np.array(bg_offsets, dtype="<i4").tobytes())
        f.write(np.array(bg_targets, dtype="<u4").tobytes())

        # Word Trigrams
        f.write(struct.pack("<I", len(tp_targets)))
        f.write(np.array(tp_keys, dtype="<i8").tobytes())
        f.write(np.array(tp_offsets, dtype="<i4").tobytes())
        f.write(np.array(tp_targets, dtype="<u4").tobytes())

    size_mb = out_path.stat().st_size / (1024 * 1024)
    print(
        f"  Wrote {out_path.name}: {size_mb:.2f} MB "
        f"(nodes={n_nodes:,}, char3g={len(sorted_tg_keys):,}, "
        f"bigrams={len(bg_targets):,}, trigrams={len(tp_targets):,}) in {time.time() - t0:.1f}s",
        flush=True,
    )


class WeightTiedGruLm(nn.Module):
    def __init__(self, vocab_size: int, embed_dim: int = 160, hidden_dim: int = 256):
        super().__init__()
        self.vocab_size = vocab_size
        self.bos_id = vocab_size
        self.unk_id = vocab_size + 1
        self.embed = nn.Embedding(vocab_size + 2, embed_dim)
        self.gru = nn.GRU(embed_dim, hidden_dim, batch_first=True)
        self.proj = nn.Linear(hidden_dim, embed_dim)
        self.out_bias = nn.Parameter(torch.zeros(vocab_size))
        nn.init.normal_(self.embed.weight, std=0.08)

    def forward(self, x: torch.Tensor):
        # x: [B, T]
        emb = self.embed(x)
        h_seq, _ = self.gru(emb)
        c = self.proj(h_seq)  # [B, T, D]
        out_w = self.embed.weight[:self.vocab_size]  # [V, D]
        logits = F.linear(c, out_w, self.out_bias)
        return logits


def quantize_rows_int8(tensor: torch.Tensor) -> tuple[np.ndarray, np.ndarray]:
    arr = tensor.detach().cpu().float().numpy()
    max_abs = np.max(np.abs(arr), axis=1, keepdims=True)
    scales = np.maximum(max_abs / 127.0, 1e-7).astype(np.float32)
    q = np.clip(np.round(arr / scales), -127, 127).astype(np.int8)
    return scales.squeeze(1), q


def train_and_export_minilm(
    lang_name: str,
    entries: list[tuple[str, str, int, int]],
    tokenized_sents: list[list[str]],
    out_path: Path,
    vocab_size: int = 24_576,
    embed_dim: int = 160,
    hidden_dim: int = 256,
    eval_vocab_size: int = 8_192,
):
    t0 = time.time()
    v_size = min(vocab_size, len(entries))
    eval_v = min(eval_vocab_size, v_size)
    word_to_id = {entries[i][0]: i for i in range(v_size)}
    bos_id = v_size
    unk_id = v_size + 1

    # Encode sentences into fixed-length windows [BOS, w1, w2, ...] up to length 17 (16 steps)
    torch.set_num_threads(min(16, os.cpu_count() or 8))
    seq_len = 16
    encoded_seqs = []
    max_sents = 180_000
    if len(tokenized_sents) <= max_sents:
        sampled = tokenized_sents
    else:
        # Always keep the tail (curated seed sentences) + random sample of main corpus
        tail_keep = 4_000
        sampled = random.sample(tokenized_sents[:-tail_keep], max_sents - tail_keep) + tokenized_sents[-tail_keep:]
    for sent in sampled:
        ids = [bos_id] + [word_to_id.get(tok, unk_id) for tok in sent[:seq_len]]
        if len(ids) >= 3:
            encoded_seqs.append(ids)

    # Pad into tensor with -100 target ignore_index
    n_seqs = len(encoded_seqs)
    inputs = np.full((n_seqs, seq_len), unk_id, dtype=np.int64)
    targets = np.full((n_seqs, seq_len), -100, dtype=np.int64)
    for i, seq in enumerate(encoded_seqs):
        L = min(len(seq) - 1, seq_len)
        inputs[i, :L] = seq[:L]
        for j in range(L):
            tgt = seq[j + 1]
            if tgt < v_size:
                targets[i, j] = tgt

    device = torch.device("cuda" if torch.cuda.is_available() else "cpu")
    model = WeightTiedGruLm(v_size, embed_dim, hidden_dim).to(device)

    # Initialize output bias to log unigram prior for fast convergence
    counts = np.array([entries[i][2] for i in range(v_size)], dtype=np.float64)
    log_prior = np.log((counts + 1.0) / np.sum(counts + 1.0)).astype(np.float32)
    with torch.no_grad():
        model.out_bias.copy_(torch.from_numpy(log_prior).to(device))

    optimizer = torch.optim.AdamW(model.parameters(), lr=4.5e-3, weight_decay=1e-4)
    batch_size = 1024
    epochs = 3
    n_batches = (n_seqs + batch_size - 1) // batch_size
    scheduler = torch.optim.lr_scheduler.CosineAnnealingLR(optimizer, T_max=max(1, epochs * n_batches))

    in_t = torch.from_numpy(inputs)
    tg_t = torch.from_numpy(targets)

    print(f"  [{lang_name}] Training INT8 GRU Mini-LM (V={v_size:,}, seqs={n_seqs:,}) on {device}...", flush=True)
    model.train()
    for ep in range(epochs):
        perm = torch.randperm(n_seqs)
        total_loss = 0.0
        steps = 0
        for b in range(0, n_seqs, batch_size):
            idx = perm[b:b + batch_size]
            bx = in_t[idx].to(device, non_blocking=True)
            by = tg_t[idx].to(device, non_blocking=True)
            optimizer.zero_grad(set_to_none=True)
            emb = model.embed(bx)
            h_seq, _ = model.gru(emb)
            flat_y = by.reshape(-1)
            valid_mask = flat_y != -100
            active_h = h_seq.reshape(-1, hidden_dim)[valid_mask]
            active_y = flat_y[valid_mask]
            c = model.proj(active_h)
            logits = F.linear(c, model.embed.weight[:v_size], model.out_bias)
            loss = F.cross_entropy(logits, active_y)
            loss.backward()
            torch.nn.utils.clip_grad_norm_(model.parameters(), 1.5)
            optimizer.step()
            scheduler.step()
            total_loss += float(loss.item())
            steps += 1
        avg_loss = total_loss / max(1, steps)
        print(f"    epoch {ep + 1}/{epochs}: loss={avg_loss:.3f} (ppl={math.exp(min(15.0, avg_loss)):.1f})", flush=True)

    model.eval()
    emb_s, emb_q = quantize_rows_int8(model.embed.weight)
    w_ih_s, w_ih_q = quantize_rows_int8(model.gru.weight_ih_l0)
    b_ih = model.gru.bias_ih_l0.detach().cpu().float().numpy()
    w_hh_s, w_hh_q = quantize_rows_int8(model.gru.weight_hh_l0)
    b_hh = model.gru.bias_hh_l0.detach().cpu().float().numpy()
    w_p_s, w_p_q = quantize_rows_int8(model.proj.weight)
    b_p = model.proj.bias.detach().cpu().float().numpy()
    b_out = model.out_bias.detach().cpu().float().numpy()

    with open(out_path, "wb") as f:
        header = struct.pack(
            "<IIIIIIII",
            0x314D4C4D,  # "MLM1"
            1,
            v_size,
            v_size + 2,
            embed_dim,
            hidden_dim,
            eval_v,
            0,
        )
        f.write(header)
        for arr in (
            emb_s.astype("<f4"), emb_q,
            w_ih_s.astype("<f4"), w_ih_q, b_ih.astype("<f4"),
            w_hh_s.astype("<f4"), w_hh_q, b_hh.astype("<f4"),
            w_p_s.astype("<f4"), w_p_q, b_p.astype("<f4"),
            b_out.astype("<f4"),
        ):
            raw = arr.tobytes()
            if len(raw) % 4 != 0:
                raw += b"\x00" * (4 - (len(raw) % 4))
            f.write(raw)

    # Sanity-test quantized INT8 inference directly!
    def test_prompt(words: list[str]) -> list[str]:
        h = np.zeros(hidden_dim, dtype=np.float32)
        w_ih_f = w_ih_q.astype(np.float32) * w_ih_s[:, None]
        w_hh_f = w_hh_q.astype(np.float32) * w_hh_s[:, None]
        w_p_f = w_p_q.astype(np.float32) * w_p_s[:, None]
        emb_f = emb_q.astype(np.float32) * emb_s[:, None]
        seq = [bos_id] + [word_to_id.get(w, unk_id) for w in words]
        for tok in seq:
            x = emb_f[tok]
            gi = w_ih_f @ x + b_ih
            gh = w_hh_f @ h + b_hh
            i_r, i_z, i_n = np.split(gi, 3)
            h_r, h_z, h_n = np.split(gh, 3)
            r = 1.0 / (1.0 + np.exp(-np.clip(i_r + h_r, -20, 20)))
            z = 1.0 / (1.0 + np.exp(-np.clip(i_z + h_z, -20, 20)))
            n = np.tanh(np.clip(i_n + r * h_n, -20, 20))
            h = (1.0 - z) * n + z * h
        c = w_p_f @ h + b_p
        logits = emb_f[:eval_v] @ c + b_out[:eval_v]
        top_idx = np.argsort(-logits)[:5]
        return [entries[int(idx)][0] for idx in top_idx]

    size_mb = out_path.stat().st_size / (1024 * 1024)
    print(f"  Wrote {out_path.name}: {size_mb:.2f} MB in {time.time() - t0:.1f}s", flush=True)
    if lang_name == "RU":
        print("  Sample INT8 RU prompt ['жили', 'были', 'дед', 'да'] ->", test_prompt(["жили", "были", "дед", "да"]), flush=True)
        print("  Sample INT8 RU prompt ['доброе'] ->", test_prompt(["доброе"]), flush=True)
    elif lang_name == "EN":
        print("  Sample INT8 EN prompt ['looking', 'forward'] ->", test_prompt(["looking", "forward"]), flush=True)
        print("  Sample INT8 EN prompt ['thank'] ->", test_prompt(["thank"]), flush=True)
    elif lang_name == "ET":
        print("  Sample INT8 ET prompt ['ma', 'olen'] ->", test_prompt(["ma", "olen"]), flush=True)
        print("  Sample INT8 ET prompt ['suur'] ->", test_prompt(["suur"]), flush=True)


def main():
    ASSETS_DIR.mkdir(parents=True, exist_ok=True)

    ru_entries, ru_sents, ru_alpha = build_russian_vocab_and_corpus()
    compile_lex1_binary(LANG_RU, ru_alpha, ru_entries, ru_sents, ASSETS_DIR / "lexicon_ru.bin")
    train_and_export_minilm("RU", ru_entries, ru_sents, ASSETS_DIR / "minilm_ru.bin")

    en_entries, en_sents, en_alpha = build_english_vocab_and_corpus()
    compile_lex1_binary(LANG_EN, en_alpha, en_entries, en_sents, ASSETS_DIR / "lexicon_en.bin")
    train_and_export_minilm("EN", en_entries, en_sents, ASSETS_DIR / "minilm_en.bin")

    et_entries, et_sents, et_alpha = build_estonian_vocab_and_corpus()
    compile_lex1_binary(LANG_ET, et_alpha, et_entries, et_sents, ASSETS_DIR / "lexicon_et.bin")
    train_and_export_minilm("ET", et_entries, et_sents, ASSETS_DIR / "minilm_et.bin")

    print("\nAll 6 language assets compiled successfully!", flush=True)


if __name__ == "__main__":
    main()
