#!/usr/bin/env python3
"""
Builds Lexis Keyboard offline language packs (LEX1 v2 binary lexicons + MLM1 v2 INT8 GRU neural LMs)
for English (EN), Estonian (ET), and Russian (RU) from open linguistic corpora.

What each language pack contains:
  - lexicon_{en,et,ru}.bin (LEX1 v2):
      * Tier 1 Core Lexicon (150k RU / 110k EN / 110k ET): frequency-ranked words, A*-pruned Trie,
        mid/tail character 3-gram early-typo rescue index, word bigrams, and word trigrams.
      * Tier 2 Minimal Morphological Surface DAWG (DAWG section): millions of authoritative
        inflected, compound, technical, and colloquial/slang forms (OpenCorpora/Zaliznyak pymorphy3,
        full multi-stage PFX+SFX Hunspell, Wiktionary, and wordfreq) with 4 priority tiers and exact
        surface diacritics / Russian 'ё' preservation.
      * Phonotactic Character 4-Gram Table (PHON section): quantized conditional character 4-gram
        log-probabilities for the runtime Spatial + Phonotactic OOV Guard.
  - minilm_{en,et,ru}.bin (MLM1 v2):
      * Quantized INT8 Weight-Tied GRU Language Model (V = 32,768 = 24,576 whole words + 8,192
        Unigram-Viterbi subwords + '##$' end-of-word marker), trained with dual-view subword dropout
        so rare/OOV words never collapse to <UNK> and case/tense endings rank contextually.
"""

import collections
import gzip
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

try:
    import pymorphy3
except ImportError:
    pymorphy3 = None

try:
    import wordfreq
except ImportError:
    wordfreq = None

sys.stdout.reconfigure(encoding="utf-8")

SEED = 42
random.seed(SEED)
np.random.seed(SEED)
torch.manual_seed(SEED)

REPO_ROOT = Path(__file__).resolve().parent.parent
CORPORA_DIR = Path(
    os.environ.get(
        "LEXIS_CORPORA_DIR",
        str(REPO_ROOT / "build" / "corpora"),
    )
)
ASSETS_DIR = REPO_ROOT / "app" / "src" / "main" / "assets"

LANG_EN = 0
LANG_RU = 1
LANG_ET = 2

FLAG_PROPER_NOUN = 0x01
FLAG_HAS_FOLDED_CHARS = 0x02
FLAG_UNAMBIGUOUS_FOLD = 0x04

LEX_EXT_HAS_DAWG = 0x01
LEX_EXT_HAS_PHON = 0x02

MAGIC_LEX1 = 0x3158454C  # "LEX1"
MAGIC_DAWG = 0x47574144  # "DAWG"
MAGIC_PHON = 0x4E4F4850  # "PHON"
MAGIC_MLM1 = 0x314D4C4D  # "MLM1"

EN_ALPHABET = "abcdefghijklmnopqrstuvwxyz"
ET_ALPHABET = "abcdefghijklmnopqrstuvwxyz"
RU_ALPHABET = "абвгдежзийклмнопрстуфхцчшщъыьэюя"  # 'ё' folds to 'е' in Tier 1 trie key

# Surface alphabets for Tier 2 Minimized DAWG (exact diacritics + 'ё' + connectors + virtual CAP_MARKER)
CAP_CHAR = "\x01"
EN_DAWG_ALPHA = "abcdefghijklmnopqrstuvwxyz'-" + CAP_CHAR
ET_DAWG_ALPHA = "abcdefghijklmnopqrstuvwxyzäöõüšž-" + CAP_CHAR
RU_DAWG_ALPHA = "абвгдеёжзийклмнопрстуфхцчшщъыьэюя-" + CAP_CHAR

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

# Productive Russian compound prefixes (shared contract with PredictionEngine.kt)
RU_PRODUCTIVE_PREFIXES = (
    "гидро", "электро", "авто", "авиа", "нейро", "видео", "аудио",
    "микро", "макро", "мега", "супер", "гипер", "анти", "псевдо",
    "полу", "само", "мульти", "кибер", "крипто", "био", "гео",
    "термо", "фото", "радио", "теле", "мото", "вело", "аэро",
    "агро", "эко", "нано", "техно", "инфо", "стерео", "моно",
    "поли", "ультра", "экстра", "интер", "транс", "контр", "сверх",
    "внутри", "много", "мало", "высоко", "низко", "обще", "взаимо",
)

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

# Known common typo strings that frequently appear in subtitle/web dumps and MUST NEVER be in dictionary
EN_TYPO_BLACKLIST = {
    "teh", "recieve", "beleive", "wierd", "thier", "definately", "seperate", "occured",
    "untill", "wich", "becuase", "adress", "alot", "begining", "enviroment", "goverment",
    "happend", "knowlege", "neccessary", "occurence", "publically", "keyb",
    "realy", "truely", "tommorow", "tonihgt", "freind", "lenght", "strenght", "heigth",
}

RU_TYPO_BLACKLIST = {
    "привте", "првиет", "калвиатура", "калвиату", "квлиатура", "слобщение", "слобщен",
    "оаботает", "прдложение", "прдложени", "лвиатур", "лвиатура", "вообщем",
    "ихний", "евоный", "зделать", "зделал", "зделала", "зделали", "здеся",
    "симпотичный", "извени", "извените", "пожалуста", "координально", "экспрессо",
    "ложить", "попробывать", "придти", "будующее", "следущий", "черезчур", "вкраце",
}

# Curated modern colloquial, gaming, tech, and everyday Russian lemmas (inflected via pymorphy3)
RU_MODERN_LEMMAS = [
    ("гидронасос", 450), ("кукарекать", 420), ("шпилить", 480),
    ("электросамокат", 520), ("нейросеть", 950), ("нейронка", 480),
    ("кринж", 460), ("кринжовый", 320), ("вайб", 440), ("вайбить", 240),
    ("душнить", 380), ("душнила", 360), ("душный", 420),
    ("чиллить", 360), ("флексить", 280), ("рофлить", 300), ("рофл", 320),
    ("стримить", 420), ("стрим", 520), ("стример", 400),
    ("гуглить", 520), ("загуглить", 480), ("донатить", 380), ("задонатить", 360),
    ("деплой", 340), ("деплоить", 300), ("задеплоить", 340),
    ("коммит", 380), ("коммитить", 280), ("закоммитить", 320),
    ("мержить", 280), ("смержить", 300), ("рефакторинг", 380), ("рефакторить", 260),
    ("ревьюить", 260), ("кодревью", 240), ("пуллреквест", 240),
    ("апрув", 280), ("апрувить", 240), ("апрувнуть", 260),
    ("фича", 420), ("багфикс", 280), ("хотфикс", 260),
    ("промпт", 460), ("токен", 480), ("токенизация", 280), ("эмбеддинг", 320),
    ("бэкенд", 420), ("фронтенд", 400), ("фуллстек", 280),
    ("шерить", 260), ("расшерить", 260), ("репост", 420), ("репостить", 280),
    ("скриншот", 560), ("заскринить", 300), ("созвон", 580), ("созвониться", 640),
    ("дедлайн", 520), ("фидбек", 440), ("фидбэк", 340), ("онбординг", 320),
    ("митап", 300), ("таск", 340), ("таска", 320), ("скипать", 280), ("скипнуть", 300),
    ("чекать", 300), ("чекнуть", 340), ("абузить", 240), ("лутать", 240),
    ("фармить", 280), ("крафтить", 260), ("хейтить", 280), ("хейтер", 320),
    ("триггерить", 280), ("рандомный", 380), ("дефолтный", 340), ("кастомный", 360),
    ("юзать", 360), ("поюзать", 260), ("фиксить", 320), ("пофиксить", 380),
    ("крашиться", 260), ("зависать", 460), ("лагать", 380), ("банить", 340), ("забанить", 380),
    ("гидроусилитель", 340), ("гидропривод", 280), ("гидроцилиндр", 280),
    ("турбокомпрессор", 280), ("теплообменник", 300), ("электромобиль", 480),
    ("криптокошелёк", 280), ("умножатель", 180), ("микроконтроллер", 340),
]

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

# Guaranteed morphological endings for Unigram-Viterbi subword vocabulary
RU_GUARANTEED_ENDINGS = [
    "ать", "ять", "ить", "еть", "овать", "евать", "нуть", "чь", "ться", "аться", "иться", "еться",
    "аю", "яю", "ую", "юю", "аешь", "яешь", "ешь", "ёшь", "ишь", "ает", "яет", "ет", "ёт", "ит",
    "аем", "яем", "ем", "ём", "им", "аете", "яете", "ете", "ёте", "ите", "ают", "яют", "ут", "ют",
    "ат", "ят", "ал", "ала", "ало", "али", "ял", "яла", "яли", "ил", "ила", "ило", "или",
    "ел", "ела", "ели", "ся", "сь", "ом", "ам", "ям", "ами", "ями", "ах", "ях", "ов", "ев", "ёв",
    "ей", "ого", "его", "ому", "ему", "ым", "ыми", "ими", "ой", "ую", "ью", "ии", "ия", "ию", "ием",
    "ный", "ная", "ное", "ные", "ного", "ному", "ным", "ных", "ский", "ская", "ское", "ские",
    "ость", "ости", "остью", "ение", "ения", "ением", "ание", "ания", "анием",
    "а", "я", "о", "е", "ы", "и", "у", "ю", "ь", "й",
]

ET_GUARANTEED_ENDINGS = [
    "ga", "le", "lt", "st", "sse", "ks", "ta", "ni", "na", "te", "de", "id", "sid",
    "nud", "tud", "dud", "ma", "da", "mas", "mast", "maks", "mata", "vad", "me",
    "sin", "sime", "site", "mine", "mise", "line", "lise", "lik", "liku",
    "a", "e", "i", "o", "u", "ä", "ö", "õ", "ü", "d", "l", "n", "s", "t", "b",
]

EN_GUARANTEED_ENDINGS = [
    "ing", "ed", "er", "ers", "est", "ly", "es", "'s", "n't", "'re", "'ve", "'ll", "'d",
    "tion", "tions", "sion", "ment", "ments", "ness", "able", "ible", "ful", "less",
    "ous", "ive", "al", "ally", "ize", "ized", "izing", "ity", "ities", "ship", "ward",
    "s", "d", "y", "e", "r", "n", "t",
]

# Curated Russian folklore, idioms, grammatical case agreements & everyday phrases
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
    "утром петух начал громко кукарекать во дворе",
    "мы будем весь вечер шпилить в новую игру",
    "ты во что сейчас шпилишь на компьютере",
    "нужно управлять мощным гидронасосом вручную",
    "купил новый гидронасос для системы отопления",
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


def align4(n: int) -> int:
    return (n + 3) & ~3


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


def expand_hunspell_full(
    dic_path: Path,
    aff_path: Path,
    max_forms_per_stem: int = 72,
    enable_two_stage_sfx: bool = False,
) -> tuple[set[str], set[str]]:
    """
    Expands PFX, SFX, PFX x SFX cross-products, and optional 2-stage SFX continuations.
    Returns (all_forms, base_stems).
    """
    dic_txt, aff_txt = decode_hunspell_bytes(dic_path.read_bytes(), aff_path.read_bytes())
    flag_mode = "char"
    needaffix_flags = set()
    forbidden_flags = set()
    sfx_cross = {}
    pfx_cross = {}
    sfx_rules = collections.defaultdict(list)
    pfx_rules = collections.defaultdict(list)

    def parse_flags(flag_str: str) -> list[str]:
        if not flag_str:
            return []
        if flag_mode == "long":
            return [flag_str[i:i + 2] for i in range(0, len(flag_str), 2)]
        elif flag_mode == "num":
            return [x for x in flag_str.split(",") if x]
        return list(flag_str)

    for line in aff_txt.splitlines():
        line = line.strip()
        if not line or line.startswith("#"):
            continue
        parts = line.split()
        head = parts[0]
        if head == "FLAG" and len(parts) >= 2:
            if parts[1] == "long":
                flag_mode = "long"
            elif parts[1] == "num":
                flag_mode = "num"
        elif head in ("NEEDAFFIX", "PSEUDOROOT") and len(parts) >= 2:
            needaffix_flags.add(parts[1])
        elif head == "FORBIDDENWORD" and len(parts) >= 2:
            forbidden_flags.add(parts[1])
        elif head in ("SFX", "PFX") and len(parts) >= 4 and parts[2] in ("Y", "N"):
            fl = parts[1]
            is_cross = parts[2] == "Y"
            if head == "SFX":
                sfx_cross[fl] = is_cross
            else:
                pfx_cross[fl] = is_cross
        elif head in ("SFX", "PFX") and len(parts) >= 5 and parts[2] not in ("Y", "N"):
            kind, flag, strip, add_raw, cond = head, parts[1], parts[2], parts[3], parts[4]
            strip = "" if strip == "0" else strip
            if "/" in add_raw:
                add_part, cont_raw = add_raw.split("/", 1)
                cont_flags = tuple(parse_flags(cont_raw))
            else:
                add_part, cont_flags = add_raw, ()
            add = "" if add_part == "0" else add_part
            if "0" in add:
                continue
            try:
                cond_re = None if cond == "." else re.compile(
                    (f".*{cond}$") if kind == "SFX" else (f"^{cond}.*")
                )
            except re.error:
                continue
            if kind == "SFX":
                sfx_rules[flag].append((strip, add, cond_re, cont_flags))
            else:
                pfx_rules[flag].append((strip, add, cond_re, cont_flags))

    forms = set()
    base_stems = set()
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
        stem = stem.replace("_", "").replace("=", "")
        if not stem or any(ch.isdigit() for ch in stem):
            continue
        flags = parse_flags(fstr)
        flag_set = set(flags)
        if flag_set & forbidden_flags:
            continue

        if not (flag_set & needaffix_flags):
            forms.add(stem)
            base_stems.add(stem)

        # Apply PFX
        prefixed_cross = []
        p_count = 0
        for fl in flags:
            if fl not in pfx_rules:
                continue
            can_cross = pfx_cross.get(fl, False)
            for strip, add, cond_re, _ in pfx_rules[fl]:
                if cond_re is not None and not cond_re.match(stem):
                    continue
                if strip and not stem.startswith(strip):
                    continue
                rest = stem[len(strip):] if strip else stem
                pf_word = add + rest
                forms.add(pf_word)
                if can_cross and len(prefixed_cross) < 6:
                    prefixed_cross.append(pf_word)
                p_count += 1
                if p_count >= 16:
                    break

        # Apply SFX (plus optional 2nd-stage continuation SFX and PFX x SFX cross-product)
        s_count = 0
        for fl in flags:
            if fl not in sfx_rules:
                continue
            can_cross = sfx_cross.get(fl, False)
            for strip, add, cond_re, cont_flags in sfx_rules[fl]:
                if cond_re is not None and not cond_re.match(stem):
                    continue
                if strip and not stem.endswith(strip):
                    continue
                base = stem[:-len(strip)] if strip else stem
                sf_word = base + add
                if not (set(cont_flags) & needaffix_flags):
                    forms.add(sf_word)
                s_count += 1

                if can_cross and prefixed_cross and s_count <= 14:
                    for p_stem in prefixed_cross:
                        if strip and not p_stem.endswith(strip):
                            continue
                        p_base = p_stem[:-len(strip)] if strip else p_stem
                        forms.add(p_base + add)

                if enable_two_stage_sfx and cont_flags and s_count < max_forms_per_stem:
                    for cfl in cont_flags:
                        if cfl in forbidden_flags or cfl not in sfx_rules:
                            continue
                        for strip2, add2, cond2, _ in sfx_rules[cfl]:
                            if cond2 is not None and not cond2.match(sf_word):
                                continue
                            if strip2 and not sf_word.endswith(strip2):
                                continue
                            b2 = sf_word[:-len(strip2)] if strip2 else sf_word
                            forms.add(b2 + add2)
                            s_count += 1
                            if s_count >= max_forms_per_stem:
                                break
                        if s_count >= max_forms_per_stem:
                            break

                if s_count >= max_forms_per_stem:
                    break
            if s_count >= max_forms_per_stem:
                break

    return forms, base_stems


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


def load_freq_words(path: Path, max_lines: int = 350_000) -> dict[str, int]:
    freqs = {}
    if not path.exists():
        return freqs
    for idx, line in enumerate(path.read_text(encoding="utf-8", errors="ignore").splitlines()):
        if idx >= max_lines:
            break
        parts = line.strip().split()
        if len(parts) == 2 and parts[1].isdigit():
            freqs[parts[0]] = int(parts[1])
    return freqs


def load_wiktionary_titles(gz_path: Path, valid_re: re.Pattern) -> set[str]:
    out = set()
    if not gz_path.exists():
        return out
    with gzip.open(gz_path, "rt", encoding="utf-8", errors="ignore") as f:
        for idx, line in enumerate(f):
            if idx == 0:
                continue
            w = line.strip()
            if 3 <= len(w) <= 32 and valid_re.match(w):
                out.add(w)
    return out


def is_plausible_russian_orthography(low: str) -> bool:
    if len(low) < 2 or len(low) > 32:
        return False
    if low[0] in ("ъ", "ы", "ь") or low.endswith(("ъм", "ът")):
        return False
    # Russian words must contain at least one vowel (except 1-char prepositions handled separately)
    if len(low) >= 3 and not any(v in low for v in "аеёиоуыэюя"):
        return False
    # Hard sign 'ъ' in modern Russian only occurs before е, ё, ю, я (or loanwords like адъюнкт/объект/фельдъегерь)
    idx = low.find("ъ")
    while idx != -1:
        if idx + 1 >= len(low) or low[idx + 1] not in "еёюяио":
            return False
        idx = low.find("ъ", idx + 1)
    return True


def build_russian_vocab_and_corpus():
    print("\n=== [RU] Building Russian vocabulary, 3M+ morphological DAWG & sentences ===", flush=True)
    t0 = time.time()
    hunspell_forms, hunspell_stems = expand_hunspell_full(
        CORPORA_DIR / "ru_RU.dic",
        CORPORA_DIR / "ru_RU.aff",
        max_forms_per_stem=64,
        enable_two_stage_sfx=False,
    )
    print(f"  Hunspell RU expanded forms: {len(hunspell_forms):,} (stems: {len(hunspell_stems):,})", flush=True)

    # Tier 2 surface dictionary: surface_word -> dawg_tier (1..4)
    dawg_forms: dict[str, int] = {}

    def register_dawg(surface: str, tier: int):
        if len(surface) < 2 or len(surface) > 32:
            return
        low = surface.lower()
        if low in RU_TYPO_BLACKLIST or not RU_VALID_RE.match(surface):
            return
        if not is_plausible_russian_orthography(low.replace("-", "")):
            return
        prev = dawg_forms.get(surface, 0)
        if tier > prev:
            dawg_forms[surface] = tier

    yo_map = collections.defaultdict(set)
    valid_lower = set()
    proper_case = {}
    seen_lower = set()

    for f in hunspell_forms:
        if not RU_VALID_RE.match(f):
            continue
        low = f.lower()
        if low in RU_TYPO_BLACKLIST:
            continue
        if "-" not in f:
            valid_lower.add(low)
            no_yo = low.replace("ё", "е")
            yo_map[no_yo].add(low)
        if f.islower():
            seen_lower.add(low)
        elif f[0].isupper() and f[1:].islower():
            proper_case[low] = f
    for low in seen_lower:
        proper_case.pop(low, None)

    for s in hunspell_stems:
        low = s.lower()
        if low not in RU_TYPO_BLACKLIST and RU_VALID_RE.match(s):
            disp = proper_case.get(low, low)
            register_dawg(disp, 3)

    for f in hunspell_forms:
        low = f.lower()
        if low not in RU_TYPO_BLACKLIST and RU_VALID_RE.match(f):
            disp = proper_case.get(low, low)
            register_dawg(disp, 2)

    # Ingest complete OpenCorpora / Zaliznyak dictionary via pymorphy3 (~3.1M unique forms with exact 'ё'!)
    morph = None
    pymorphy_lemmas = set()
    if pymorphy3 is not None:
        t_pm = time.time()
        morph = pymorphy3.MorphAnalyzer()
        for w_str, parse_rec in morph.dictionary.words.items():
            if len(w_str) < 2 or len(w_str) > 32 or not RU_VALID_RE.match(w_str):
                continue
            if w_str in RU_TYPO_BLACKLIST or not is_plausible_russian_orthography(w_str.replace("-", "")):
                continue
            if isinstance(parse_rec, tuple) and len(parse_rec) >= 2 and isinstance(parse_rec[1], int):
                min_idx = parse_rec[1]
            else:
                min_idx = min(idx for _, idx in parse_rec)
            tier = 3 if min_idx == 0 else (2 if min_idx <= 12 else 1)
            register_dawg(w_str, tier)
            if "-" not in w_str:
                valid_lower.add(w_str)
                yo_map[w_str.replace("ё", "е")].add(w_str)
                if min_idx == 0:
                    pymorphy_lemmas.add(w_str)
        print(
            f"  pymorphy3 OpenCorpora ingested: {len(dawg_forms):,} unique surface forms "
            f"({len(pymorphy_lemmas):,} lemmas) in {time.time() - t_pm:.1f}s",
            flush=True,
        )

    # Read SynTagRus (authoritative 'ё' usage!)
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
            if "ё" in low:
                yo_map[low.replace("ё", "е")].add(low)

    # Unambiguous 'ё' mapping
    unambiguous_yo: dict[str, str] = {}
    for no_yo, variants in yo_map.items():
        yo_variants = [v for v in variants if "ё" in v]
        if len(yo_variants) == 1:
            yv = yo_variants[0]
            has_plain_e = no_yo in variants
            e_cnt = syntagrus_counts[no_yo]
            yo_cnt = syntagrus_counts[yv]
            if not has_plain_e or (yo_cnt >= 10 and e_cnt == 0):
                unambiguous_yo[no_yo] = yv
                # Remove accidental plain-'е' duplicate from DAWG so DAWG knows 'ё' is unambiguous!
                if not has_plain_e:
                    dawg_forms.pop(no_yo, None)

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
        "мое": "моё", "твое": "твоё", "свое": "своё", "нее": "неё", "ее": "её",
    }
    unambiguous_yo.update(guaranteed_unambiguous_yo)
    for e_key, yo_val in guaranteed_unambiguous_yo.items():
        dawg_forms.pop(e_key, None)
        register_dawg(yo_val, 4)

    ambiguous_pairs = [
        ("все", "всё"), ("узнаем", "узнаём"), ("небо", "нёбо"),
        ("совершенный", "совершённый"), ("совершенно", "совершённо"), ("мел", "мёл"), ("сел", "сёл"),
    ]
    for e_form, yo_form in ambiguous_pairs:
        unambiguous_yo.pop(e_form, None)
        register_dawg(e_form, 4)
        register_dawg(yo_form, 4)

    # Living Russian: Russian Wiktionary + wordfreq + modern colloquial/tech paradigms
    ru_wikt = load_wiktionary_titles(CORPORA_DIR / "ruwiktionary_titles.gz", re.compile(r"^[а-яё]{3,32}$"))
    wf_ru_set = set()
    if wordfreq is not None:
        wf_ru_set = {w for w in wordfreq.iter_wordlist("ru", "large") if RU_VALID_RE.match(w) and "-" not in w}
    raw_freqs = load_freq_words(CORPORA_DIR / "ru_full.txt", max_lines=350_000)

    # Discover living lemmas from Wiktionary (attested in wordfreq/subtitles, Russian -ть verbs, or productive compounds)
    living_lemmas_to_inflect: dict[str, int] = {}
    for lemma, boost in RU_MODERN_LEMMAS:
        living_lemmas_to_inflect[lemma] = boost

    verb_suffixes = ("ать", "ять", "ить", "еть", "овать", "евать", "нуть", "ться")
    for w in ru_wikt:
        if w in RU_TYPO_BLACKLIST or not is_plausible_russian_orthography(w):
            continue
        in_wf = w in wf_ru_set
        in_sub = raw_freqs.get(w, 0) >= 8
        is_ru_verb = len(w) <= 22 and w.endswith(verb_suffixes)
        is_prod_compound = any(
            w.startswith(pref) and len(w) - len(pref) >= 3 and w[len(pref):] in valid_lower
            for pref in RU_PRODUCTIVE_PREFIXES
        )
        if in_wf or in_sub or is_ru_verb or is_prod_compound:
            canon_w = unambiguous_yo.get(w, w)
            register_dawg(canon_w, 4 if (in_wf or in_sub) else 3)
            valid_lower.add(canon_w)
            # Inflect novel lemmas not already covered by pymorphy3's static dictionary
            if morph is not None and canon_w not in pymorphy_lemmas and len(living_lemmas_to_inflect) < 35_000:
                if in_wf or in_sub or is_prod_compound or (is_ru_verb and len(canon_w) <= 18):
                    est_cnt = 120 if (in_wf or in_sub) else 35
                    living_lemmas_to_inflect.setdefault(canon_w, est_cnt)

    if morph is not None and living_lemmas_to_inflect:
        t_inf = time.time()
        inflected_added = 0
        for lemma, _ in living_lemmas_to_inflect.items():
            parses = morph.parse(lemma)
            if not parses:
                continue
            best_p = parses[0]
            register_dawg(lemma, 4)
            for idx_f, form_p in enumerate(best_p.lexeme[:32]):
                fw = unambiguous_yo.get(form_p.word, form_p.word)
                if fw not in RU_TYPO_BLACKLIST and is_plausible_russian_orthography(fw):
                    register_dawg(fw, 4 if fw == lemma else (2 if idx_f <= 12 else 1))
                    valid_lower.add(fw)
                    inflected_added += 1
        print(
            f"  Inflected {len(living_lemmas_to_inflect):,} living/Wiktionary Russian lemmas -> "
            f"+{inflected_added:,} forms in {time.time() - t_inf:.1f}s (total DAWG={len(dawg_forms):,})",
            flush=True,
        )

    opus_sents = extract_opus_sentences(CORPORA_DIR / "opus100_en-ru_0.parquet", "ru", max_rows=600_000)
    all_sents = syntagrus_sents + opus_sents + RU_SEED_SENTENCES
    print(f"  Total RU sentences: {len(all_sents):,}", flush=True)

    word_counts = collections.Counter()

    unambig_targets = set(unambiguous_yo.values())

    # 1. FrequencyWords (subtitles)
    for w, cnt in raw_freqs.items():
        low = w.lower()
        if low in RU_TYPO_BLACKLIST or not RU_VALID_RE.match(low) or "-" in low:
            continue
        if len(low) == 1 and low not in ("я", "в", "и", "к", "о", "с", "у", "а"):
            continue
        canon = unambiguous_yo.get(low, low)
        if canon in valid_lower or canon in unambig_targets or syntagrus_counts[canon] >= 2 or cnt >= 45:
            word_counts[canon] += cnt
            register_dawg(canon, 4 if cnt >= 80 else 3)

    # 2. Modern multi-domain frequencies from wordfreq (Wikipedia, social, news, web)
    if wordfreq is not None:
        for w in wf_ru_set:
            low = w.lower()
            if low in RU_TYPO_BLACKLIST or not is_plausible_russian_orthography(low):
                continue
            if len(low) == 1 and low not in ("я", "в", "и", "к", "о", "с", "у", "а"):
                continue
            canon = unambiguous_yo.get(low, low)
            freq_p = wordfreq.word_frequency(w, "ru", "large")
            pseudo_cnt = int(round(freq_p * 85_000_000))
            if canon in valid_lower or pseudo_cnt >= 35:
                word_counts[canon] += max(8, pseudo_cnt)
                register_dawg(canon, 4 if pseudo_cnt >= 40 else 3)

    # 3. Ensure authoritative Zaliznyak & Wiktionary lemmas have healthy baseline counts for Tier 1 inclusion
    for lemma, boost in living_lemmas_to_inflect.items():
        word_counts[lemma] = max(word_counts[lemma], boost)
        register_dawg(lemma, 4)

    for lemma in pymorphy_lemmas:
        canon = unambiguous_yo.get(lemma, lemma)
        if canon not in RU_TYPO_BLACKLIST and 3 <= len(canon) <= 22:
            if canon in ru_wikt or any(canon.startswith(p) for p in ("гидро", "электро", "авто", "нейро", "видео", "микро")):
                word_counts[canon] = max(word_counts[canon], 42)

    # 4. Tokenize corpus sentences & accumulate sentence counts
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
                if canon in valid_lower or canon in unambig_targets or syntagrus_counts[canon] >= 2:
                    word_counts[canon] += 3
        if len(toks) >= 2:
            tokenized_sents.append(toks)

    word_counts["всё"] = max(word_counts["всё"], int(word_counts["все"] * 0.88))
    for _, yv in guaranteed_unambiguous_yo.items():
        word_counts[yv] = max(word_counts[yv], 5000)

    # Expand Tier 1 Core Russian lexicon to 150,000 words!
    top_words = [w for w, _ in word_counts.most_common(150_000) if normalize_key(w, LANG_RU)]
    unambig_targets = set(unambiguous_yo.values())
    entries = []
    for w in top_words:
        key = normalize_key(w, LANG_RU)
        flags = 0
        if "ё" in w:
            flags |= FLAG_HAS_FOLDED_CHARS
            if w in unambig_targets and w.replace("ё", "е") not in dawg_forms:
                flags |= FLAG_UNAMBIGUOUS_FOLD
            elif w in guaranteed_unambiguous_yo.values():
                flags |= FLAG_UNAMBIGUOUS_FOLD
        entries.append((w, key, word_counts[w], flags))
        register_dawg(w, 4)

    print(
        f"  Final RU Tier-1 lexicon: {len(entries):,} words | Tier-2 DAWG: {len(dawg_forms):,} forms "
        f"in {time.time() - t0:.1f}s",
        flush=True,
    )
    return entries, dawg_forms, tokenized_sents, RU_ALPHABET, RU_DAWG_ALPHA


def build_english_vocab_and_corpus():
    print("\n=== [EN] Building English vocabulary, morphological DAWG & sentences ===", flush=True)
    t0 = time.time()
    hunspell_forms, hunspell_stems = expand_hunspell_full(
        CORPORA_DIR / "en_US.dic",
        CORPORA_DIR / "en_US.aff",
        max_forms_per_stem=64,
        enable_two_stage_sfx=False,
    )
    print(f"  Hunspell EN expanded forms: {len(hunspell_forms):,}", flush=True)

    valid_lower = set()
    only_capitalized = {}
    seen_lower_in_dic = set()
    for f in hunspell_forms:
        if not EN_VALID_RE.match(f):
            continue
        low = f.lower()
        if low in EN_TYPO_BLACKLIST:
            continue
        valid_lower.add(low)
        if f.islower():
            seen_lower_in_dic.add(low)
        elif f[0].isupper() and f[1:].islower():
            only_capitalized[low] = f
    for low in seen_lower_in_dic:
        only_capitalized.pop(low, None)

    dawg_forms: dict[str, int] = {}

    def register_dawg(surface: str, tier: int):
        if len(surface) < 2 or len(surface) > 32:
            return
        if surface.lower() in EN_TYPO_BLACKLIST:
            return
        prev = dawg_forms.get(surface, 0)
        if tier > prev:
            dawg_forms[surface] = tier

    for s in hunspell_stems:
        low = s.lower()
        if low not in EN_TYPO_BLACKLIST and EN_VALID_RE.match(s):
            register_dawg(only_capitalized.get(low, low), 3)
    for f in hunspell_forms:
        low = f.lower()
        if low not in EN_TYPO_BLACKLIST and EN_VALID_RE.match(f):
            register_dawg(only_capitalized.get(low, low), 2)

    ewt_sents = extract_conllu_sentences([CORPORA_DIR / "en_ewt_train.conllu"])
    opus_sents = extract_opus_sentences(CORPORA_DIR / "opus100_en-ru_0.parquet", "en", max_rows=550_000)
    all_sents = ewt_sents + opus_sents + EN_SEED_SENTENCES
    print(f"  Total EN sentences: {len(all_sents):,}", flush=True)

    raw_freqs = load_freq_words(CORPORA_DIR / "en_full.txt", max_lines=300_000)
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
            register_dawg(disp, 4)
        elif low in valid_lower or cnt >= 55:
            disp = only_capitalized.get(low, low)
            word_counts[disp] += cnt
            register_dawg(disp, 4 if cnt >= 90 else 3)

    if wordfreq is not None:
        for w in wordfreq.iter_wordlist("en", "large"):
            low = w.lower()
            if low in EN_TYPO_BLACKLIST or not EN_VALID_RE.match(low):
                continue
            if len(low) == 1 and low not in ("a", "i"):
                continue
            freq_p = wordfreq.word_frequency(w, "en", "large")
            pseudo_cnt = int(round(freq_p * 95_000_000))
            if low in EN_CANONICAL_OVERRIDES:
                disp, _ = EN_CANONICAL_OVERRIDES[low]
                word_counts[disp] += max(5, pseudo_cnt)
            elif low in valid_lower or pseudo_cnt >= 25:
                disp = only_capitalized.get(low, low)
                word_counts[disp] += max(5, pseudo_cnt)
                register_dawg(disp, 4 if pseudo_cnt >= 45 else 3)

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
        ("Telegram", 80_000), ("Kotlin", 55_000), ("Gemini", 55_000),
    ]
    for disp, boost in curated_en:
        word_counts[disp] = max(word_counts[disp], boost)
        register_dawg(disp, 4)

    # Remove plain un-apostrophized contractions from DAWG so unambiguous apostrophe restoration stays crisp
    for plain_k, (disp, is_unamb) in EN_CANONICAL_OVERRIDES.items():
        if is_unamb and plain_k != disp.lower():
            dawg_forms.pop(plain_k, None)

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

    top_words = [w for w, _ in word_counts.most_common(110_000) if normalize_key(w, LANG_EN)]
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
        register_dawg(w, 4)

    print(
        f"  Final EN Tier-1 lexicon: {len(entries):,} words | Tier-2 DAWG: {len(dawg_forms):,} forms "
        f"in {time.time() - t0:.1f}s",
        flush=True,
    )
    return entries, dawg_forms, tokenized_sents, EN_ALPHABET, EN_DAWG_ALPHA


def build_estonian_vocab_and_corpus(en_plain_words: set[str]):
    print("\n=== [ET] Building Estonian vocabulary, 2-stage morphological DAWG & sentences ===", flush=True)
    t0 = time.time()
    hunspell_forms, hunspell_stems = expand_hunspell_full(
        CORPORA_DIR / "et_EE.dic",
        CORPORA_DIR / "et_EE.aff",
        max_forms_per_stem=110,
        enable_two_stage_sfx=True,
    )
    print(f"  Hunspell ET 2-stage expanded forms: {len(hunspell_forms):,} (stems: {len(hunspell_stems):,})", flush=True)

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
        elif clean[0].isupper() and clean[1:].islower():
            proper_case[low] = clean
    for low in seen_lower:
        proper_case.pop(low, None)

    dawg_forms: dict[str, int] = {}

    def register_dawg(surface: str, tier: int):
        if len(surface) < 2 or len(surface) > 34 or not ET_VALID_RE.match(surface):
            return
        prev = dawg_forms.get(surface, 0)
        if tier > prev:
            dawg_forms[surface] = tier

    for s in hunspell_stems:
        clean = s.replace("_", "").replace("=", "")
        if ET_VALID_RE.match(clean):
            low = clean.lower()
            register_dawg(proper_case.get(low, low), 3)
    for f in hunspell_forms:
        clean = f.replace("_", "").replace("=", "")
        if ET_VALID_RE.match(clean):
            low = clean.lower()
            register_dawg(proper_case.get(low, low), 2)

    edt_sents = extract_conllu_sentences([CORPORA_DIR / "et_edt_train.conllu"])
    opus_sents = extract_opus_sentences(CORPORA_DIR / "opus100_en-et_0.parquet", "et", max_rows=600_000)
    all_sents = edt_sents + opus_sents + ET_SEED_SENTENCES
    print(f"  Total ET sentences: {len(all_sents):,}", flush=True)

    raw_freqs = load_freq_words(CORPORA_DIR / "et_full.txt", max_lines=300_000)
    word_counts = collections.Counter()

    edt_counts = collections.Counter()
    for s in edt_sents:
        for tok in TOKEN_ET_RE.findall(s):
            edt_counts[tok.lower()] += 1

    # Estonian Wiktionary titles (strictly filtered so foreign English-only headwords never leak into ET)
    et_wikt = load_wiktionary_titles(CORPORA_DIR / "etwiktionary_titles.gz", ET_VALID_RE)
    for w in et_wikt:
        low = w.lower()
        has_et_diac = any(ch in "äöõüšž" for ch in low)
        if has_et_diac or low in valid_lower or edt_counts[low] >= 1 or raw_freqs.get(low, 0) >= 15:
            if not has_et_diac and low in en_plain_words and low not in valid_lower and edt_counts[low] == 0:
                continue
            disp = proper_case.get(low, w if (w[0].isupper() and w[1:].islower() and low in proper_case) else low)
            register_dawg(disp, 3)
            valid_lower.add(low)

    curated_map = {}
    for disp, boost in ET_CURATED_WORDS:
        curated_map[disp.lower()] = disp
        word_counts[disp] = max(word_counts[disp], boost)
        register_dawg(disp, 4)

    for w, cnt in raw_freqs.items():
        low = w.lower()
        if not ET_VALID_RE.match(low):
            continue
        if len(low) == 1 and low not in ("a", "e", "i", "o", "u"):
            continue
        if low in curated_map:
            word_counts[curated_map[low]] += cnt
            register_dawg(curated_map[low], 4)
        elif low in valid_lower or edt_counts[low] >= 2 or cnt >= 35:
            disp = proper_case.get(low, low)
            word_counts[disp] += cnt
            register_dawg(disp, 4 if cnt >= 60 else 3)

    canon_by_lower = {w.lower(): w for w in word_counts}
    canon_by_lower.update(curated_map)

    tokenized_sents: list[list[str]] = []
    for s in all_sents:
        toks = []
        for raw_tok in TOKEN_ET_RE.findall(s):
            low = raw_tok.lower()
            disp = canon_by_lower.get(low)
            if disp is None:
                if edt_counts[low] >= 2 or low in valid_lower:
                    disp = proper_case.get(low, low)
                    word_counts[disp] += 4
                    canon_by_lower[low] = disp
                    register_dawg(disp, 3)
                else:
                    disp = low
            else:
                word_counts[disp] += 3
            toks.append(disp)
        if len(toks) >= 2:
            tokenized_sents.append(toks)

    top_words = [w for w, _ in word_counts.most_common(110_000) if normalize_key(w, LANG_ET)]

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
            plain_cnt = sum(sc for sw, sc in siblings if sw.lower() == key)
            best_folded_word = max(siblings, key=lambda x: x[1])[0]
            if w == best_folded_word and plain_cnt < cnt * 0.08:
                flags |= FLAG_UNAMBIGUOUS_FOLD
        entries.append((w, key, cnt, flags))
        register_dawg(w, 4)

    print(
        f"  Final ET Tier-1 lexicon: {len(entries):,} words | Tier-2 DAWG: {len(dawg_forms):,} forms "
        f"in {time.time() - t0:.1f}s",
        flush=True,
    )
    return entries, dawg_forms, tokenized_sents, ET_ALPHABET, ET_DAWG_ALPHA


def compile_minimal_dawg_section(dawg_forms: dict[str, int], dawg_alpha: str) -> bytes:
    """
    Compiles millions of surface word forms into a minimized Daciuk DAWG with 4 priority tiers,
    maxSubtreeTier, and minRemLen bounds for microsecond O(L) validation & prefix completions.
    """
    t0 = time.time()
    cap_sym = len(dawg_alpha) - 1
    assert dawg_alpha[cap_sym] == CAP_CHAR
    char_to_byte = {ch: chr(idx) for idx, ch in enumerate(dawg_alpha)}
    trans_table = str.maketrans(char_to_byte)
    valid_chars = set(dawg_alpha[:-1])

    encoded_map: dict[bytes, int] = {}
    for surface, tier in dawg_forms.items():
        if len(surface) < 2 or len(surface) > 36:
            continue
        is_cap = surface[0].isupper() and surface[1:] == surface[1:].lower()
        low = surface.lower()
        if not all(c in valid_chars for c in low):
            continue
        mapped = low.translate(trans_table).encode("latin1")
        key_b = (bytes([cap_sym]) + mapped) if is_cap else mapped
        prev_t = encoded_map.get(key_b, 0)
        if tier > prev_t:
            encoded_map[key_b] = min(4, max(1, tier))

    sorted_items = sorted(encoded_map.items(), key=lambda kv: kv[0])
    n_words = len(sorted_items)

    # Incremental Daciuk minimal DAWG builder
    # Each open spine node is [term_tier, edges_list] where edges_list holds (sym_int, child_id)
    spine_tier = [0]
    spine_edges: list[list[tuple[int, int]]] = [[]]
    spine_syms: list[int] = []

    register: dict[tuple[int, tuple[tuple[int, int], ...]], int] = {}
    final_nodes_lo: list[int] = []
    final_nodes_hi: list[int] = []
    node_max_tier: list[int] = []
    node_min_rem: list[int] = []
    final_edges: list[int] = []

    def finalize_top_node() -> int:
        t_tier = spine_tier.pop()
        edges = spine_edges.pop()
        sig = (t_tier, tuple(edges))
        existing = register.get(sig)
        if existing is not None:
            return existing

        nid = len(final_nodes_lo)
        e_start = len(final_edges)
        e_cnt = len(edges)
        max_t = t_tier
        min_r = 0 if t_tier > 0 else 255
        for sym, cid in edges:
            final_edges.append(((sym & 0xFF) << 24) | (cid & 0x00FFFFFF))
            ct = node_max_tier[cid]
            if ct > max_t:
                max_t = ct
            cr = min(254, node_min_rem[cid] + 1)
            if cr < min_r:
                min_r = cr
        if min_r > 254:
            min_r = 0

        lo = ((e_cnt & 0x3F) << 26) | (e_start & 0x03FFFFFF)
        hi = (t_tier & 0x7) | ((max_t & 0x7) << 3) | ((min_r & 0xFF) << 6)
        final_nodes_lo.append(lo)
        final_nodes_hi.append(hi)
        node_max_tier.append(max_t)
        node_min_rem.append(min_r)
        register[sig] = nid
        return nid

    prev_b = b""
    for key_b, tier in sorted_items:
        max_lcp = min(len(prev_b), len(key_b))
        lcp = 0
        while lcp < max_lcp and prev_b[lcp] == key_b[lcp]:
            lcp += 1

        while len(spine_syms) > lcp:
            sym = spine_syms.pop()
            cid = finalize_top_node()
            spine_edges[-1].append((sym, cid))

        for pos in range(lcp, len(key_b)):
            spine_syms.append(key_b[pos])
            spine_tier.append(0)
            spine_edges.append([])
        spine_tier[-1] = tier
        prev_b = key_b

    while spine_syms:
        sym = spine_syms.pop()
        cid = finalize_top_node()
        spine_edges[-1].append((sym, cid))

    root_id = finalize_top_node()
    n_nodes = len(final_nodes_lo)
    n_edges = len(final_edges)
    assert n_nodes < (1 << 24), f"DAWG node count {n_nodes} exceeds 24-bit limit"
    assert n_edges < (1 << 26), f"DAWG edge count {n_edges} exceeds 26-bit limit"

    out = bytearray()
    out += struct.pack(
        "<IIIiIII",
        MAGIC_DAWG,
        len(dawg_alpha),
        root_id,
        cap_sym,
        n_nodes,
        n_edges,
        n_words,
    )
    alpha_u16 = np.array([ord(c) for c in dawg_alpha], dtype="<u2").tobytes()
    if len(alpha_u16) % 4 != 0:
        alpha_u16 += b"\x00" * (4 - (len(alpha_u16) % 4))
    out += alpha_u16
    out += np.array(final_nodes_lo, dtype="<u4").tobytes()
    out += np.array(final_nodes_hi, dtype="<u4").tobytes()
    out += np.array(final_edges, dtype="<u4").tobytes()

    print(
        f"    Compiled minimal DAWG: {n_words:,} forms -> {n_nodes:,} states, {n_edges:,} edges "
        f"({len(out) / (1024 * 1024):.2f} MB) in {time.time() - t0:.1f}s",
        flush=True,
    )
    return bytes(out)


def compile_phonotactic_4grams_section(
    alphabet: str,
    entries: list[tuple[str, str, int, int]],
    dawg_forms: dict[str, int],
    lang_code: int,
) -> bytes:
    """
    Builds a compact sorted character 4-gram conditional log-probability table for the
    Spatial + Phonotactic OOV Guard.
    """
    sym_map = {ch: i for i, ch in enumerate(alphabet)}
    bnd = len(alphabet)
    assert bnd < 64

    ctx_counts = collections.defaultdict(collections.Counter)

    # Weight Tier 1 words by smoothed log count
    for _, key, cnt, _ in entries:
        if len(key) < 3:
            continue
        seq = [bnd, bnd] + [sym_map[c] for c in key if c in sym_map] + [bnd]
        if len(seq) < 5:
            continue
        w = max(1, int(round(math.log1p(cnt))))
        for i in range(len(seq) - 3):
            ctx = (seq[i] << 12) | (seq[i + 1] << 6) | seq[i + 2]
            ctx_counts[ctx][seq[i + 3]] += w

    # Also sample Tier 2 morphological vocabulary (weight = 1) so rare valid roots/affixes are covered
    for idx, surface in enumerate(dawg_forms.keys()):
        if idx % 3 != 0:
            continue
        key = normalize_key(surface, lang_code)
        if len(key) < 4:
            continue
        seq = [bnd, bnd] + [sym_map[c] for c in key if c in sym_map] + [bnd]
        for i in range(len(seq) - 3):
            ctx = (seq[i] << 12) | (seq[i + 1] << 6) | seq[i + 2]
            ctx_counts[ctx][seq[i + 3]] += 1

    items: list[tuple[int, int]] = []
    for ctx, ctr in ctx_counts.items():
        total = sum(ctr.values())
        if total < 5:
            continue
        for c3, cnt in ctr.items():
            if cnt < 2:
                continue
            log_p = math.log(cnt / total)
            q8 = max(1, min(255, int(round((log_p + 10.0) * 25.5))))
            key24 = (ctx << 6) | (c3 & 0x3F)
            items.append((key24, q8))

    items.sort(key=lambda kv: kv[0])
    keys_arr = np.array([k for k, _ in items], dtype="<i4").tobytes()
    probs_arr = bytearray(q for _, q in items)
    if len(probs_arr) % 4 != 0:
        probs_arr += b"\x00" * (4 - (len(probs_arr) % 4))

    out = bytearray()
    out += struct.pack("<II", MAGIC_PHON, len(items))
    out += keys_arr
    out += probs_arr
    print(f"    Compiled PHON 4-grams: {len(items):,} transitions ({len(out) / 1024:.0f} KB)", flush=True)
    return bytes(out)


def compile_lex1_binary(
    lang_code: int,
    alphabet: str,
    dawg_alpha: str,
    entries: list[tuple[str, str, int, int]],
    dawg_forms: dict[str, int],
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

    # Build Tier 1 Core Trie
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
    assert n_nodes < (1 << 24), f"Tier-1 Trie node count {n_nodes} exceeds 24-bit edge child limit"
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

    # Build Mid/Tail Character 3-Gram Rescue Index (pos >= 1, len >= 5, top 85,000 words)
    trigram_map = collections.defaultdict(list)
    rescue_limit = min(n_words, 85_000)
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

    # Extract Context Word Bigrams & Trigrams (supporting all Tier 1 wordIds up to 18-bit 262,143)
    max_ngram_wid = min(n_words, 0x3FFFF)
    bigram_c = collections.defaultdict(collections.Counter)
    trigram_c = collections.defaultdict(collections.Counter)

    for sent in tokenized_sents:
        ids = [word_to_id.get(tok, -1) for tok in sent]
        for i, wid in enumerate(ids):
            if wid < 0 or wid >= max_ngram_wid:
                continue
            if i >= 1 and 0 <= ids[i - 1] < max_ngram_wid:
                bigram_c[ids[i - 1]][wid] += 1
            if i >= 2 and 0 <= ids[i - 2] < max_ngram_wid and 0 <= ids[i - 1] < max_ngram_wid:
                pair_key = (ids[i - 2] << 32) | ids[i - 1]
                trigram_c[pair_key][wid] += 1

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
            log_cond = math.log(cnt / total_prev)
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

    tp_keys = []
    tp_offsets = [0]
    tp_targets = []
    ranked_tp = sorted(trigram_c.items(), key=lambda kv: sum(kv[1].values()), reverse=True)[:180_000]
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

    dawg_bytes = compile_minimal_dawg_section(dawg_forms, dawg_alpha)
    phon_bytes = compile_phonotactic_4grams_section(alphabet, entries, dawg_forms, lang_code)

    ext_flags = LEX_EXT_HAS_DAWG | LEX_EXT_HAS_PHON

    with open(out_path, "wb") as f:
        header = struct.pack(
            "<IIIIIIIIII",
            MAGIC_LEX1,
            2,  # LEX1 version 2 (backwards-compatible v1 core + trailing DAWG & PHON sections)
            lang_code,
            n_words,
            n_nodes,
            len(sorted_tg_keys),
            len(bg_prev_ids),
            len(tp_keys),
            len(alphabet),
            ext_flags,
        )
        f.write(header)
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

        # v2 Extensions: Tier 2 Minimal Morphological DAWG + Phonotactic 4-grams
        f.write(dawg_bytes)
        f.write(phon_bytes)

    size_mb = out_path.stat().st_size / (1024 * 1024)
    print(
        f"  Wrote {out_path.name}: {size_mb:.2f} MB "
        f"(tier1={n_words:,}, trieNodes={n_nodes:,}, dawgForms={len(dawg_forms):,}, "
        f"bigrams={len(bg_targets):,}, trigrams={len(tp_targets):,}) in {time.time() - t0:.1f}s",
        flush=True,
    )


def build_subword_vocabulary(
    lang_code: int,
    dawg_alpha: str,
    entries: list[tuple[str, str, int, int]],
    dawg_forms: dict[str, int],
    n_init_target: int = 4_608,
    n_cont_target: int = 3_584,
) -> tuple[list[str], np.ndarray, int]:
    """
    Builds an 8,192-piece Unigram-Viterbi subword vocabulary partitioned into:
      [0 .. n_init - 1]: word-initial prefixes & stems (plain strings, e.g. 'гидро', 'кукарек', 'шпил')
      [n_init]:          '##$' (End-Of-Word grammatical boundary marker!)
      [n_init + 1 .. S]: '##' continuation roots & inflectional endings, sorted by frequency!
    """
    guaranteed_endings = (
        RU_GUARANTEED_ENDINGS if lang_code == LANG_RU
        else (ET_GUARANTEED_ENDINGS if lang_code == LANG_ET else EN_GUARANTEED_ENDINGS)
    )
    endings_sorted = sorted(set(guaranteed_endings), key=len, reverse=True)

    valid_chars = [ch for ch in dawg_alpha if ch != CAP_CHAR]

    init_counts = collections.Counter()
    cont_counts = collections.Counter()

    # Guaranteed prefixes
    if lang_code == LANG_RU:
        for p in RU_PRODUCTIVE_PREFIXES:
            init_counts[p] += 25_000
        for p in ("пере", "при", "под", "над", "раз", "рас", "про", "пред", "бес", "без", "не", "за", "на", "по", "вы", "от", "об"):
            init_counts[p] += 20_000
    elif lang_code == LANG_EN:
        for p in ("un", "re", "pre", "non", "over", "under", "anti", "micro", "multi", "inter", "trans", "super", "sub", "auto", "co", "de", "dis", "mis", "out"):
            init_counts[p] += 20_000
    elif lang_code == LANG_ET:
        for p in ("üle", "üli", "eel", "järel", "koos", "vastu", "kaas", "mitte", "eba", "ala", "all", "peal", "välis", "sise"):
            init_counts[p] += 18_000

    for end in guaranteed_endings:
        cont_counts["##" + end] += 30_000

    # Harvest stems, compound roots, and endings from Tier 1 + sampled Tier 2 words
    for disp, _, cnt, _ in entries:
        low = disp.lower()
        if len(low) < 3:
            continue
        w = max(2, int(round(math.sqrt(max(1, cnt)))))
        matched_end = None
        for end in endings_sorted:
            if len(low) - len(end) >= 3 and low.endswith(end):
                matched_end = end
                break
        if matched_end:
            stem = low[:-len(matched_end)]
            cont_counts["##" + matched_end] += w * 2
        else:
            stem = low

        # Check productive prefix split on stem (e.g. 'гидронасос' -> 'гидро' + '##насос')
        split_done = False
        if lang_code == LANG_RU:
            for pref in RU_PRODUCTIVE_PREFIXES:
                if stem.startswith(pref) and len(stem) - len(pref) >= 3:
                    rem = stem[len(pref):]
                    init_counts[pref] += w
                    if len(rem) <= 12:
                        cont_counts["##" + rem] += w * 2
                        init_counts[rem] += w
                    split_done = True
                    break
        if not split_done:
            if 2 <= len(stem) <= 12:
                init_counts[stem] += w * 2
            if 3 <= len(stem) <= 10:
                cont_counts["##" + stem] += w
            # Also add character n-gram prefixes/suffixes for smooth backoff
            for plen in (3, 4, 5):
                if len(stem) > plen + 1:
                    init_counts[stem[:plen]] += max(1, w // 3)
                    suf = stem[plen:]
                    if 2 <= len(suf) <= 8:
                        cont_counts["##" + suf] += max(1, w // 3)

    # Harvest rare morphological stems from Tier 2 DAWG (e.g. 'кукарек', 'шпил', etc.)
    for idx, surface in enumerate(dawg_forms.keys()):
        if idx % 2 != 0:
            continue
        low = surface.lower()
        if len(low) < 4 or len(low) > 22:
            continue
        for end in endings_sorted:
            if len(low) - len(end) >= 3 and low.endswith(end):
                stem = low[:-len(end)]
                if len(stem) <= 12:
                    init_counts[stem] += 3
                cont_counts["##" + end] += 2
                break

    # Assemble word-initial subwords (always starting with every single valid character)
    init_list = []
    init_seen = set()
    for ch in valid_chars:
        init_list.append(ch)
        init_seen.add(ch)
    for tok, _ in init_counts.most_common():
        if len(init_list) >= n_init_target:
            break
        if tok not in init_seen and 1 <= len(tok) <= 12 and all(c in valid_chars for c in tok):
            init_list.append(tok)
            init_seen.add(tok)
    while len(init_list) < n_init_target:
        pad_tok = f"~i{len(init_list)}"
        init_list.append(pad_tok)

    # Assemble continuation subwords: index 0 MUST be '##$', followed by guaranteed single chars + endings + top morphs,
    # then sorted by descending frequency so top-256 continuations capture >98% of continuation probability mass!
    must_cont = {"##" + ch for ch in valid_chars}
    for end in guaranteed_endings:
        if all(c in valid_chars for c in end):
            must_cont.add("##" + end)

    selected_cont = set(must_cont)
    for tok, _ in cont_counts.most_common():
        if len(selected_cont) >= n_cont_target - 1:
            break
        raw = tok[2:]
        if tok.startswith("##") and 1 <= len(raw) <= 12 and all(c in valid_chars for c in raw):
            selected_cont.add(tok)

    ranked_cont = sorted(
        selected_cont,
        key=lambda t: (cont_counts[t] + (5_000 if t in must_cont else 0)),
        reverse=True,
    )[: n_cont_target - 1]
    cont_list = ["##$"] + ranked_cont
    while len(cont_list) < n_cont_target:
        cont_list.append(f"##~c{len(cont_list)}")

    subwords = init_list + cont_list
    assert len(subwords) == n_init_target + n_cont_target

    # Compute Unigram-Viterbi segmentation scores (identical array stored in MLM1 v2 for Kotlin!)
    total_init = sum(init_counts.values()) + len(init_list) * 10.0
    total_cont = sum(cont_counts.values()) + len(cont_list) * 10.0
    scores = np.full(len(subwords), -12.0, dtype=np.float32)

    for i, tok in enumerate(init_list):
        if tok.startswith("~i"):
            scores[i] = -30.0
        elif len(tok) == 1:
            scores[i] = -7.2
        else:
            cnt = max(1, init_counts[tok])
            # Reward cohesive multi-char stems so 'кукарек' beats 'кук' + '##арек'
            len_bonus = min(5, len(tok) - 1) * 0.42
            scores[i] = float(math.log(cnt / total_init) + len_bonus)

    for j, tok in enumerate(cont_list):
        idx = n_init_target + j
        if tok == "##$":
            scores[idx] = 0.0
        elif tok.startswith("##~c"):
            scores[idx] = -30.0
        else:
            raw = tok[2:]
            if len(raw) == 1:
                # Single-char inflectional endings ('##а', '##у', '##е', '##ы', '##и', '##s', '##d') stay viable
                is_real_1char_end = raw in guaranteed_endings
                scores[idx] = -3.9 if is_real_1char_end else -7.4
            else:
                cnt = max(1, cont_counts[tok])
                end_bonus = 0.55 if raw in guaranteed_endings else 0.0
                len_bonus = min(5, len(raw) - 1) * 0.38
                scores[idx] = float(math.log(cnt / total_cont) + len_bonus + end_bonus)

    return subwords, scores, n_init_target


class SubwordSegmenter:
    """Bit-exact Unigram-Viterbi subword segmenter mirrored in QuantizedMiniLm.kt."""

    def __init__(self, whole_vocab_size: int, subwords: list[str], scores: np.ndarray, n_init: int):
        self.whole_vocab_size = whole_vocab_size
        self.n_init = n_init
        self.eow_id = whole_vocab_size + n_init
        self.init_map: dict[str, tuple[int, float]] = {}
        self.cont_map: dict[str, tuple[int, float]] = {}
        self.max_piece_len = 12

        for i in range(n_init):
            s = subwords[i]
            if not s.startswith("~i"):
                self.init_map[s] = (whole_vocab_size + i, float(scores[i]))
        for j in range(1, len(subwords) - n_init):
            idx = n_init + j
            s = subwords[idx]
            if s.startswith("##") and not s.startswith("##~c"):
                raw = s[2:]
                self.cont_map[raw] = (whole_vocab_size + idx, float(scores[idx]))
        self._cache: dict[str, tuple[int, ...]] = {}

    def segment_with_eow(self, word: str) -> tuple[int, ...]:
        low = word.lower()
        cached = self._cache.get(low)
        if cached is not None:
            return cached
        L = len(low)
        if L == 0:
            return (self.eow_id,)

        dp = [-1e9] * (L + 1)
        back_pos = [-1] * (L + 1)
        back_tok = [-1] * (L + 1)
        dp[0] = 0.0

        for i in range(L):
            base_sc = dp[i]
            if base_sc <= -1e8:
                continue
            table = self.init_map if i == 0 else self.cont_map
            lim = min(L, i + self.max_piece_len)
            for j in range(i + 1, lim + 1):
                hit = table.get(low[i:j])
                if hit is not None:
                    cand_sc = base_sc + hit[1]
                    if cand_sc > dp[j]:
                        dp[j] = cand_sc
                        back_pos[j] = i
                        back_tok[j] = hit[0]

        if back_tok[L] < 0:
            res = (self.eow_id,)
            self._cache[low] = res
            return res

        rev = [self.eow_id]
        cur = L
        while cur > 0:
            rev.append(back_tok[cur])
            cur = back_pos[cur]
        rev.reverse()
        res = tuple(rev)
        if len(self._cache) < 250_000:
            self._cache[low] = res
        return res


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
        emb = self.embed(x)
        h_seq, _ = self.gru(emb)
        c = self.proj(h_seq)
        out_w = self.embed.weight[:self.vocab_size]
        return F.linear(c, out_w, self.out_bias)


def quantize_rows_int8(tensor: torch.Tensor) -> tuple[np.ndarray, np.ndarray]:
    arr = tensor.detach().cpu().float().numpy()
    max_abs = np.max(np.abs(arr), axis=1, keepdims=True)
    scales = np.maximum(max_abs / 127.0, 1e-7).astype(np.float32)
    q = np.clip(np.round(arr / scales), -127, 127).astype(np.int8)
    return scales.squeeze(1), q


def train_and_export_minilm(
    lang_name: str,
    lang_code: int,
    dawg_alpha: str,
    entries: list[tuple[str, str, int, int]],
    dawg_forms: dict[str, int],
    tokenized_sents: list[list[str]],
    out_path: Path,
    whole_vocab_size: int = 24_576,
    n_init_subwords: int = 4_608,
    n_cont_subwords: int = 3_584,
    embed_dim: int = 160,
    hidden_dim: int = 256,
    eval_vocab_size: int = 8_192,
):
    t0 = time.time()
    w_size = min(whole_vocab_size, len(entries))
    subwords, sub_scores, n_init = build_subword_vocabulary(
        lang_code=lang_code,
        dawg_alpha=dawg_alpha,
        entries=entries,
        dawg_forms=dawg_forms,
        n_init_target=n_init_subwords,
        n_cont_target=n_cont_subwords,
    )
    s_size = len(subwords)
    v_size = w_size + s_size
    eval_v = min(eval_vocab_size, w_size)
    bos_id = v_size
    unk_id = v_size + 1

    segmenter = SubwordSegmenter(w_size, subwords, sub_scores, n_init)
    id_to_sub = {w_size + idx: subwords[idx] for idx in range(s_size)}
    if lang_name == "RU":
        for sample_w in ("гидронасос", "гидронасосом", "кукарекать", "кукарекаешь", "шпилить", "шпилишь"):
            pieces = [id_to_sub[tid] for tid in segmenter.segment_with_eow(sample_w)]
            print(f"    [Subword RU] {sample_w:15s} -> {pieces}", flush=True)

    word_to_id = {entries[i][0]: i for i in range(w_size)}
    rng = random.Random(SEED + lang_code)

    torch.set_num_threads(min(16, os.cpu_count() or 8))
    seq_len = 22
    encoded_seqs = []
    max_sents = 230_000
    if len(tokenized_sents) <= max_sents:
        sampled = tokenized_sents
    else:
        tail_keep = 6_000
        sampled = rng.sample(tokenized_sents[:-tail_keep], max_sents - tail_keep) + tokenized_sents[-tail_keep:]

    token_freq = np.ones(v_size, dtype=np.float64)
    for i in range(w_size):
        token_freq[i] = max(1.0, float(entries[i][2]))

    for sent in sampled:
        ids = [bos_id]
        for tok in sent:
            if len(ids) >= seq_len + 1:
                break
            wid = word_to_id.get(tok, -1)
            # Dual-view subword dropout:
            # - 100% decompose OOV words (wid < 0)
            # - 38% decompose medium words (wid >= 2200, len >= 4)
            # - 16% decompose common inflected words (400 <= wid < 2200, len >= 5)
            use_sub = (
                wid < 0
                or (wid >= 2200 and len(tok) >= 4 and rng.random() < 0.38)
                or (400 <= wid < 2200 and len(tok) >= 5 and rng.random() < 0.16)
            )
            if use_sub:
                sub_seq = segmenter.segment_with_eow(tok)
                if len(sub_seq) >= 2 and len(ids) + len(sub_seq) <= seq_len + 1:
                    ids.extend(sub_seq)
                    for sid in sub_seq:
                        if sid < v_size:
                            token_freq[sid] += 25.0
                elif wid >= 0:
                    ids.append(wid)
            else:
                ids.append(wid)
        if len(ids) >= 3:
            encoded_seqs.append(ids)

    n_seqs = len(encoded_seqs)
    inputs = np.full((n_seqs, seq_len), unk_id, dtype=np.int64)
    targets = np.full((n_seqs, seq_len), -100, dtype=np.int64)
    for i, seq in enumerate(encoded_seqs):
        L = min(len(seq) - 1, seq_len)
        inputs[i, :L] = seq[:L]
        for j in range(L):
            tgt = seq[j + 1]
            if 0 <= tgt < v_size:
                targets[i, j] = tgt

    device = torch.device("cuda" if torch.cuda.is_available() else "cpu")
    model = WeightTiedGruLm(v_size, embed_dim, hidden_dim).to(device)

    log_prior = np.log((token_freq + 1.0) / np.sum(token_freq + 1.0)).astype(np.float32)
    with torch.no_grad():
        model.out_bias.copy_(torch.from_numpy(log_prior).to(device))

    optimizer = torch.optim.AdamW(model.parameters(), lr=4.5e-3, weight_decay=1e-4)
    batch_size = 256 if device.type == "cuda" else 512
    epochs = 4
    n_batches = (n_seqs + batch_size - 1) // batch_size
    scheduler = torch.optim.lr_scheduler.CosineAnnealingLR(optimizer, T_max=max(1, epochs * n_batches))
    use_amp = device.type == "cuda"

    in_t = torch.from_numpy(inputs)
    tg_t = torch.from_numpy(targets)

    print(
        f"  [{lang_name}] Training Hybrid Word+Subword INT8 GRU Mini-LM "
        f"(V={v_size:,} [{w_size:,}w + {s_size:,}sub], seqs={n_seqs:,}, bs={batch_size}) on {device}...",
        flush=True,
    )
    model.train()
    for ep in range(epochs):
        ep_t0 = time.time()
        perm = torch.randperm(n_seqs)
        total_loss = 0.0
        steps = 0
        for b in range(0, n_seqs, batch_size):
            idx = perm[b:b + batch_size]
            bx = in_t[idx].to(device, non_blocking=True)
            by = tg_t[idx].to(device, non_blocking=True)
            optimizer.zero_grad(set_to_none=True)
            with torch.amp.autocast("cuda", dtype=torch.bfloat16, enabled=use_amp):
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
        print(
            f"    epoch {ep + 1}/{epochs}: loss={avg_loss:.3f} "
            f"(ppl={math.exp(min(15.0, avg_loss)):.1f}) in {time.time() - ep_t0:.1f}s",
            flush=True,
        )

    model.eval()
    emb_s, emb_q = quantize_rows_int8(model.embed.weight)
    w_ih_s, w_ih_q = quantize_rows_int8(model.gru.weight_ih_l0)
    b_ih = model.gru.bias_ih_l0.detach().cpu().float().numpy()
    w_hh_s, w_hh_q = quantize_rows_int8(model.gru.weight_hh_l0)
    b_hh = model.gru.bias_hh_l0.detach().cpu().float().numpy()
    w_p_s, w_p_q = quantize_rows_int8(model.proj.weight)
    b_p = model.proj.bias.detach().cpu().float().numpy()
    b_out = model.out_bias.detach().cpu().float().numpy()

    # Build trailing v2 Subword Table
    sub_utf8_chunks = []
    sub_offsets = [0]
    for sw in subwords:
        b = sw.encode("utf-8")
        sub_utf8_chunks.append(b)
        sub_offsets.append(sub_offsets[-1] + len(b))
    sub_pool = b"".join(sub_utf8_chunks)
    if len(sub_pool) % 4 != 0:
        sub_pool += b"\x00" * (4 - (len(sub_pool) % 4))

    subword_meta = ((n_init & 0xFFFF) << 16) | (s_size & 0xFFFF)

    with open(out_path, "wb") as f:
        header = struct.pack(
            "<IIIIIIII",
            MAGIC_MLM1,
            2,  # MLM1 version 2 (hybrid whole-word + Unigram-Viterbi subwords)
            v_size,
            v_size + 2,
            embed_dim,
            hidden_dim,
            eval_v,
            subword_meta,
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

        # Trailing v2 Subword Table
        f.write(sub_scores.astype("<f4").tobytes())
        f.write(np.array(sub_offsets, dtype="<i4").tobytes())
        f.write(struct.pack("<I", len(sub_pool)))
        f.write(sub_pool)

    # Sanity-test quantized INT8 inference (both whole-word next-word AND subword inflection ranking!)
    w_ih_f = w_ih_q.astype(np.float32) * w_ih_s[:, None]
    w_hh_f = w_hh_q.astype(np.float32) * w_hh_s[:, None]
    w_p_f = w_p_q.astype(np.float32) * w_p_s[:, None]
    emb_f = emb_q.astype(np.float32) * emb_s[:, None]

    def gru_step(h_prev: np.ndarray, tok_id: int) -> np.ndarray:
        x = emb_f[tok_id]
        gi = w_ih_f @ x + b_ih
        gh = w_hh_f @ h_prev + b_hh
        i_r, i_z, i_n = np.split(gi, 3)
        h_r, h_z, h_n = np.split(gh, 3)
        r = 1.0 / (1.0 + np.exp(-np.clip(i_r + h_r, -20, 20)))
        z = 1.0 / (1.0 + np.exp(-np.clip(i_z + h_z, -20, 20)))
        n = np.tanh(np.clip(i_n + r * h_n, -20, 20))
        return (1.0 - z) * n + z * h_prev

    def run_context(words: list[str]) -> np.ndarray:
        h = gru_step(np.zeros(hidden_dim, dtype=np.float32), bos_id)
        for w in words:
            wid = word_to_id.get(w, -1)
            if wid >= 0:
                h = gru_step(h, wid)
            else:
                for sid in segmenter.segment_with_eow(w):
                    h = gru_step(h, sid)
        return h

    def test_prompt(words: list[str]) -> list[str]:
        h = run_context(words)
        c = w_p_f @ h + b_p
        logits = emb_f[:eval_v] @ c + b_out[:eval_v]
        top_idx = np.argsort(-logits)[:5]
        return [entries[int(idx)][0] for idx in top_idx]

    def score_subword_form(h_ctx: np.ndarray, form: str) -> float:
        seq = segmenter.segment_with_eow(form)
        h = h_ctx.copy()
        cont_start = w_size + n_init
        cont_end = min(v_size, cont_start + 256)
        total_lp = 0.0
        for step_idx, sid in enumerate(seq):
            c = w_p_f @ h + b_p
            logit = float(emb_f[sid] @ c + b_out[sid])
            if step_idx == 0:
                ref_logits = emb_f[:512] @ c + b_out[:512]
                m = float(np.max(ref_logits))
                lz = m + math.log(float(np.sum(np.exp(ref_logits - m))) * 1.25)
            else:
                ref_logits = emb_f[cont_start:cont_end] @ c + b_out[cont_start:cont_end]
                m = float(np.max(ref_logits))
                lz = m + math.log(float(np.sum(np.exp(ref_logits - m))) * 1.04)
            total_lp += logit - lz
            if step_idx + 1 < len(seq):
                h = gru_step(h, sid)
        return total_lp

    size_mb = out_path.stat().st_size / (1024 * 1024)
    print(f"  Wrote {out_path.name}: {size_mb:.2f} MB in {time.time() - t0:.1f}s", flush=True)
    if lang_name == "RU":
        print("  Sample INT8 RU prompt ['жили', 'были', 'дед', 'да'] ->", test_prompt(["жили", "были", "дед", "да"]), flush=True)
        print("  Sample INT8 RU prompt ['доброе'] ->", test_prompt(["доброе"]), flush=True)
        h1 = run_context(["нужно", "управлять"])
        cands1 = ["гидронасосом", "гидронасос", "гидронасосы", "гидронасоса"]
        ranked1 = sorted([(w, round(score_subword_form(h1, w), 2)) for w in cands1], key=lambda x: -x[1])
        print("  Subword case ranking after ['нужно', 'управлять'] ->", ranked1, flush=True)
        h2 = run_context(["ты", "во", "что"])
        cands2 = ["шпилишь", "шпилить", "шпилят", "шпилил"]
        ranked2 = sorted([(w, round(score_subword_form(h2, w), 2)) for w in cands2], key=lambda x: -x[1])
        print("  Subword verb ranking after ['ты', 'во', 'что'] ->", ranked2, flush=True)
    elif lang_name == "EN":
        print("  Sample INT8 EN prompt ['looking', 'forward'] ->", test_prompt(["looking", "forward"]), flush=True)
        print("  Sample INT8 EN prompt ['thank'] ->", test_prompt(["thank"]), flush=True)
    elif lang_name == "ET":
        print("  Sample INT8 ET prompt ['ma', 'olen'] ->", test_prompt(["ma", "olen"]), flush=True)
        print("  Sample INT8 ET prompt ['suur'] ->", test_prompt(["suur"]), flush=True)


def main():
    ASSETS_DIR.mkdir(parents=True, exist_ok=True)
    only_langs = {"en", "et", "ru"}
    if len(sys.argv) >= 3 and sys.argv[1] == "--langs":
        only_langs = {x.strip().lower() for x in sys.argv[2].split(",") if x.strip()}

    en_plain_set = set()
    if "en" in only_langs or "et" in only_langs:
        en_entries, en_dawg, en_sents, en_alpha, en_dawg_alpha = build_english_vocab_and_corpus()
        en_plain_set = {w.lower() for w, _, _, _ in en_entries if "'" not in w}
        if "en" in only_langs:
            compile_lex1_binary(LANG_EN, en_alpha, en_dawg_alpha, en_entries, en_dawg, en_sents, ASSETS_DIR / "lexicon_en.bin")
            train_and_export_minilm("EN", LANG_EN, en_dawg_alpha, en_entries, en_dawg, en_sents, ASSETS_DIR / "minilm_en.bin")

    if "et" in only_langs:
        et_entries, et_dawg, et_sents, et_alpha, et_dawg_alpha = build_estonian_vocab_and_corpus(en_plain_set)
        compile_lex1_binary(LANG_ET, et_alpha, et_dawg_alpha, et_entries, et_dawg, et_sents, ASSETS_DIR / "lexicon_et.bin")
        train_and_export_minilm("ET", LANG_ET, et_dawg_alpha, et_entries, et_dawg, et_sents, ASSETS_DIR / "minilm_et.bin")

    if "ru" in only_langs:
        ru_entries, ru_dawg, ru_sents, ru_alpha, ru_dawg_alpha = build_russian_vocab_and_corpus()
        compile_lex1_binary(LANG_RU, ru_alpha, ru_dawg_alpha, ru_entries, ru_dawg, ru_sents, ASSETS_DIR / "lexicon_ru.bin")
        train_and_export_minilm("RU", LANG_RU, ru_dawg_alpha, ru_entries, ru_dawg, ru_sents, ASSETS_DIR / "minilm_ru.bin")

    print(f"\nLanguage assets ({sorted(only_langs)}) compiled successfully!", flush=True)


if __name__ == "__main__":
    main()
