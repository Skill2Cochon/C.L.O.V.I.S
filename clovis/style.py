"""Façon d'écrire de l'utilisateur (1.35) : règles PURES (aucun disque, aucun réseau).

Cinq registres : pro, prive, ami, amour, inconnu. Ce module donne : le nettoyage d'un exemple (`clean_example`), la clé
d'une personne sans nom (`person_key`), le texte dicté mot pour mot (`verbatim`), le mot du registre (`register_in`),
le profil en chiffres (`profile`, `profile_line`), la garde d'un texte réécrit (`check_draft`) et le choix des exemples
pour un destinataire (`choose`, décision D4 : la personne, sinon son registre, sinon « inconnu », sinon rien).

Le magasin est dans `style_store.py`, la réécriture dans `style_restyle.py`. Aucun texte d'exemple, aucun nom ne va
dans un journal : seulement des nombres, des types, des raisons.
"""
from __future__ import annotations

import hashlib
import math
import re
import unicodedata
from collections import Counter
from dataclasses import dataclass
from typing import Protocol

from . import notes, policy, privacy

FILE_NAME = "style.json"
REGISTERS = ("pro", "prive", "ami", "amour", "inconnu")
LABELS = {"pro": "professionnel", "prive": "privé", "ami": "ami", "amour": "amoureux", "inconnu": "inconnu"}
SOURCES = ("sms", "dicte", "manuel")
UNSORTED = ""                      # seau des exemples d'une personne du carnet sans registre (clé "unsorted" sur disque)

PER_REGISTER_MAX = 60
UNSORTED_MAX = 200
PER_PERSON_MAX = 12
PEOPLE_MAX = 500
FILE_MAX = 512 * 1024
EXAMPLE_MIN = 2
EXAMPLE_MAX = 300
PERSON_MIN = 3                     # exemples de CETTE personne pour les préférer au registre
PERSON_BATCH = 6
REGISTER_BATCH = 8
MANUAL_FIRST = 3
ASK_EVERY_S = 24 * 3600.0
FAMILIAR_SHARE = 0.20              # un mot familier est dans au moins 20 % des exemples
PROFILE_LINE_MAX = 400
MANUAL_LINES_MAX = 20              # exemples écrits à la main par registre (page)

_EMAIL = re.compile(r"[\w.+-]+@[\w-]+\.[\w.-]+")
_LINK = re.compile(r"https?://\S+|www\.\S+|\b[^\W\d_][\w-]*(?:\.[\w-]+)*\.[^\W\d_]{2,24}\b(?:/\S*)?", re.IGNORECASE)
_ADDRESS = re.compile(
    r"\b\d{1,4}\s*(?:bis\s+)?(?:rue|avenue|av|chauss[ée]e|boulevard|bd|place|all[ée]e|impasse|chemin|route|quai)\b"
    r"|\b(?:[Rr]ue|[Aa]venue|[Cc]hauss[ée]e|[Bb]oulevard|[Pp]lace|[Aa]ll[ée]e|[Ii]mpasse)\s+(?:(?:de|du|des|la|le|l'|d')\s*)?[A-ZÀ-Ý]"
    r"|\b\d{4,5}\s+[A-ZÀ-Ý][a-zà-ÿ]+")
_WORD = re.compile(r"[^\W_]+(?:'[^\W_]+)*", re.UNICODE)
_STRETCH = re.compile(r"(.)\1{2,}")

TU_WORDS = frozenset({"tu", "t", "toi", "ton", "ta", "tes", "te"})
VOUS_WORDS = frozenset({"vous", "votre", "vos"})
_STOP = frozenset((
    "le la les un une des de du d l et en au aux a à ce ces cet cette je j tu t il elle on nous vous ils elles me m te "
    "se s moi toi lui leur leurs mon ma mes ton ta tes son sa ses notre votre vos que qu qui quoi dont où ou mais donc "
    "or ni car si ne n pas plus y est es suis sont ai as avons avez ont été etre être avoir fait fais c ça ca cela "
    "pour par sur sous dans avec sans chez vers entre très tres aussi bien oui non").split())
ABBREVIATIONS = frozenset((
    "tkt tqt pk pq stp svp bcp qd tt rdv mdr ptdr jsp jpp dsl cc slt bjr bsr tjrs tjs pcq pck vrmt msg mm dac dacc "
    "nn").split())


# ---------------------------------------------------------------- mots

def plain(text: object) -> str:
    """Minuscules sans accents (pour comparer)."""
    decomposed = unicodedata.normalize("NFD", str(text or "").lower())
    return "".join(char for char in decomposed if unicodedata.category(char) != "Mn")


def words_of(text: object) -> list[str]:
    """Mots (apostrophe interne gardée) en minuscules sans accents : « j'arrive » -> « j'arrive »."""
    return _WORD.findall(plain(text))


def _split_words(text: object) -> list[str]:
    """Mots sans apostrophe : « t'es » -> t, es."""
    return [part for word in words_of(text) for part in word.split("'")]


def is_emoji(char: str) -> bool:
    code = ord(char)
    return (0x1F000 <= code <= 0x1FAFF) or (0x2600 <= code <= 0x27BF) or code in (0x2B50, 0x2B55, 0x2764)


def name_words(book: list[dict] | None) -> frozenset[str]:
    """Mots des noms du carnet (jamais montrés dans un profil)."""
    found: set[str] = set()
    for entry in book or []:
        if isinstance(entry, dict):
            found.update(_split_words(entry.get("name")))
    return frozenset(found)


# ---------------------------------------------------------------- exemple, personne, empreinte

def clean_example(text: object) -> str | None:
    """Exemple gardable (2 à 300 caractères, espaces repliés) ou None. Un texte que `privacy.redact` modifierait, une
    adresse e-mail ou un message sensible est ÉCARTÉ (jamais gardé avec « [masqué] » : le modèle apprendrait à l'écrire)."""
    value = " ".join(str(text or "").split())
    if not EXAMPLE_MIN <= len(value) <= EXAMPLE_MAX:
        return None
    if privacy.redact(value) != value or _EMAIL.search(value) or policy.looks_sensitive_message("", value):
        return None
    if _LINK.search(value) or _ADDRESS.search(value):   # lien de tout domaine, adresse postale : jamais gardés
        return None
    return value


def person_key(identity: object, number: object = "") -> str:
    """Clé hachée d'une personne (aucun nom sur disque). Au carnet : la clé d'identité (même clé par SMS et par
    WhatsApp) ; sinon les 9 derniers chiffres du numéro (6 au moins) ; sinon l'identité de l'appli."""
    if getattr(identity, "known", False):
        raw = str(identity.id)
    else:
        digits = re.sub(r"\D", "", str(number or ""))
        raw = "n:" + digits[-9:] if len(digits) >= 6 else str(getattr(identity, "id", ""))
    return hashlib.sha256(raw.encode("utf-8")).hexdigest()[:16]


def fingerprint(scope: str, text: object) -> str:
    """Empreinte d'un texte (mots normalisés), liée à `scope` (personne, ou "" pour un texte seul)."""
    basis = scope + "|" + " ".join(policy.normalize_words(str(text or "")))
    return hashlib.sha256(basis.encode("utf-8")).hexdigest()[:16]


def digits9(number: object) -> str:
    return re.sub(r"\D", "", str(number or ""))[-9:]


def _find_run(words: list[str], run: list[str]) -> int:
    size = len(run)
    if not size:
        return -1
    return next((i for i in range(len(words) - size + 1) if words[i:i + size] == run), -1)


def verbatim(text: object, request: object, indirect_ok: bool = False) -> bool:
    """Vrai si `text` est dit MOT POUR MOT dans la demande : suite contiguë de mots normalisés, sans négation perdue.
    Si le mot juste avant la suite est « que » ou « qu » (« dis-lui que j'arrive »), c'est du style indirect : faux,
    sauf `indirect_ok` (l'outil `add_example` : l'utilisateur donne l'exemple lui-même)."""
    wanted, asked = policy.normalize_words(str(text or "")), policy.normalize_words(str(request or ""))
    position = _find_run(asked, wanted)
    if position < 0:
        return False
    if position > 0 and asked[position - 1] in ("que", "qu") and not indirect_ok:
        return False
    return not notes.negation_dropped(text, request)


# ---------------------------------------------------------------- registre dit par l'utilisateur

_COUPLE_RUN = ["copain", "de", "coeur"]
REGISTER_WORDS = {
    "pro": frozenset({"pro", "professionnel", "travail", "collegue", "client"}),
    "prive": frozenset({"prive", "famille"}),
    "ami": frozenset({"ami", "amie", "pote", "copain"}),
    "amour": frozenset({"amour", "couple", "cheri", "cherie", "copine", "copaincoeur", "amoureux", "amoureuse"}),
    "inconnu": frozenset({"inconnu"}),
}


def _singular(word: str) -> str:
    return word[:-1] if len(word) > 3 and word.endswith("s") else word


def register_in(request: object, register: str) -> bool:
    """Vrai si la demande contient un mot de ce registre, non nié (« ce n'est pas un ami » ne compte pas).
    « copain de coeur » (couple) compte pour amour, pas pour ami."""
    if register not in REGISTER_WORDS:
        return False
    asked = notes.words(request)
    at = _find_run(asked, _COUPLE_RUN)
    while at >= 0:
        asked = [*asked[:at], "copaincoeur", *asked[at + 3:]]
        at = _find_run(asked, _COUPLE_RUN)
    wanted = {_singular(word) for word in REGISTER_WORDS[register]}
    return any(_singular(word) in wanted and not policy._is_negated(asked, i) for i, word in enumerate(asked))


# ---------------------------------------------------------------- profil

@dataclass(frozen=True)
class Profile:
    n: int = 0
    median: int = 0
    p90: int = 0
    lower_start: int = 0            # % d'exemples qui commencent par une minuscule
    final_point: int = 0            # % d'exemples qui finissent par un point
    emojis: tuple[str, ...] = ()
    openings: tuple[str, ...] = ()
    closings: tuple[str, ...] = ()
    voice: str = ""                 # "tu" | "vous" | ""
    familiar: tuple[str, ...] = ()
    stretched: tuple[str, ...] = ()
    abbrevs: tuple[str, ...] = ()


def voice_of(text: object) -> str:
    """tu ou vous d'après les formes les plus nombreuses ; "" si aucune ou à égalité."""
    parts = _split_words(text)
    tu, vous = sum(1 for p in parts if p in TU_WORDS), sum(1 for p in parts if p in VOUS_WORDS)
    return "tu" if tu > vous else "vous" if vous > tu else ""


def _percent(count: int, total: int) -> int:
    return round(100 * count / total) if total else 0


def _first_alpha(text: str) -> str:
    return next((c for c in text if c.isalpha()), "")


# Liste fermée : seuls ces mots (interjections, mots familiers, politesses, abréviations) peuvent figurer dans le profil
# envoyé au modèle en mode « profil ». Un prénom ou un mot rare n'y est jamais, même répété.
SAFE_WORDS = ABBREVIATIONS | frozenset((
    "wesh wsh frr frero frerot frere fr bro dude mate man mec gars gros chef boss ouais ouai oui non nan ok okay okk "
    "ah ben bah bref genre grave trop kiff kiffer carre cimer tranquille sisi wallah wllh khoya habibi "
    "mdr mdrr ptdr lol xd vas ya yo yep nickel top cool super merci mrc salut coucou hello hey hi bonjour bonsoir ciao "
    "bisou bisous bises bsx biz kiss bye bonne belle journee soiree nuit courage bravo desole pardon voila alors donc "
    "enfin vraiment carrement franchement sinon apres demain ce soir matin a+ bientot tard vite ptn putain oh eh hein "
    "quoi stp svp ca va bien cheri cherie chou amour bebe bb babe baby honey love coeur vie poto pote belle bg").split())


def _collapse(word: str) -> str:
    return _STRETCH.sub(r"\1", word)


def _safe(word: str) -> bool:
    return _collapse(word) in SAFE_WORDS


def _edge_words(examples: list[str], last: bool, skip: frozenset[str]) -> tuple[str, ...]:
    """Premiers (ou derniers) mots les plus fréquents (deux fois au moins), de la liste fermée seulement."""
    found: Counter[str] = Counter()
    for text in examples:
        tokens = words_of(text)
        if not tokens:
            continue
        word = tokens[-1] if last else tokens[0]
        if any(c.isdigit() for c in word) or skip.intersection(word.split("'")) or not _safe(word):
            continue
        found[word] += 1
    return tuple(word for word, count in found.most_common(3) if count >= 2)


def profile(examples: list[str] | tuple[str, ...], skip_words: frozenset[str] = frozenset()) -> Profile:
    """Profil en chiffres et en mots seuls (jamais une phrase). `skip_words` : prénoms du carnet, jamais cités."""
    texts = [t for t in examples if isinstance(t, str) and t.strip()]
    if not texts:
        return Profile()
    sizes = sorted(len(t) for t in texts)
    n = len(texts)
    lowers = [_first_alpha(t) for t in texts]
    lower = sum(1 for c in lowers if c and c.islower())
    point = sum(1 for t in texts if t.rstrip().endswith(".") and not t.rstrip().endswith(".."))
    emojis = Counter(c for t in texts for c in t if is_emoji(c))
    stretched: Counter[str] = Counter()
    docs: Counter[str] = Counter()
    abbrevs: Counter[str] = Counter()
    for text in texts:
        parts = _split_words(text)
        docs.update({p for p in parts if len(p) >= 2 and not p.isdigit()})
        abbrevs.update(p for p in parts if p in ABBREVIATIONS)
        stretched.update(p for p in parts if _STRETCH.search(p) and not p.isdigit())
    need = max(2, math.ceil(FAMILIAR_SHARE * n))
    familiar = tuple(w for w, c in docs.most_common() if c >= need and w not in _STOP and w not in skip_words
                     and w not in ABBREVIATIONS and not _STRETCH.search(w) and w in SAFE_WORDS)[:6]
    voices = Counter(voice_of(t) for t in texts)
    voice = "tu" if voices["tu"] > voices["vous"] else "vous" if voices["vous"] > voices["tu"] else ""
    return Profile(n, sizes[n // 2], sizes[max(0, math.ceil(0.9 * n) - 1)], _percent(lower, n), _percent(point, n),
                   tuple(e for e, _ in emojis.most_common(5)), _edge_words(texts, False, skip_words),
                   _edge_words(texts, True, skip_words), voice, familiar,
                   tuple(w for w, _ in stretched.most_common(3) if w not in skip_words and _safe(w)),
                   tuple(w for w, _ in abbrevs.most_common(5)))


def profile_line(p: Profile) -> str:
    """Une ligne (400 caractères au plus) : chiffres et mots seuls ; "" si le profil est vide."""
    if not p.n:
        return ""
    parts = ["%d messages, longueur médiane %d et 90 %% sous %d caractères" % (p.n, p.median, p.p90),
             "début en minuscule %d %%, point final %d %%" % (p.lower_start, p.final_point)]
    for label, values in (("émojis", p.emojis), ("ouvertures", p.openings), ("fermetures", p.closings),
                          ("mots familiers", p.familiar), ("lettres allongées", p.stretched),
                          ("abréviations", p.abbrevs)):
        if values:
            parts.append("%s : %s" % (label, " ".join(values) if label == "émojis" else ", ".join(values)))
    if p.voice:
        parts.append("tutoiement" if p.voice == "tu" else "vouvoiement")
    return " ; ".join(parts)[:PROFILE_LINE_MAX]


# ---------------------------------------------------------------- lot d'exemples, garde

@dataclass(frozen=True)
class Batch:
    """Exemples retenus pour un destinataire. `scope` : person | register | none ; `ask` : poser la question du registre."""
    examples: tuple[str, ...] = ()
    register: str = "inconnu"
    scope: str = "none"
    profile: Profile = Profile()
    ask: bool = False

    @property
    def empty(self) -> bool:
        return not self.examples


def check_draft(draft: str, source: str, batch: Batch, lossless: bool = True) -> str:
    """Garde d'un texte réécrit ("" = bon, sinon un jeton) : voir `style_guard.check_draft`."""
    from . import style_guard
    return style_guard.check_draft(draft, source, batch, lossless)


class StyleSource(Protocol):
    """Ce que `choose` lit du magasin (voir style_store.StyleStore)."""

    def total(self) -> int: ...
    def register_of(self, pkey: str) -> str: ...
    def person_examples(self, pkey: str) -> list[dict]: ...
    def register_examples(self, register: str) -> list[dict]: ...
    def asked_recently(self, pkey: str) -> bool: ...


def _by_age(items: list[dict]) -> list[dict]:
    return sorted(items, key=lambda e: float(e.get("ts") or 0))


def register_pick(items: list[dict]) -> list[dict]:
    """3 exemples écrits à la main d'abord (les plus récents), puis les plus récents, 8 au plus."""
    recent = list(reversed(_by_age(items)))
    manual = [e for e in recent if e.get("s") == "manuel"][:MANUAL_FIRST]
    rest = [e for e in recent if e not in manual]
    return (manual + rest)[:REGISTER_BATCH]


def _batch(items: list[dict], register: str, scope: str, skip: frozenset[str], ask: bool = False) -> Batch:
    texts = tuple(str(e.get("t")) for e in items)
    return Batch(texts, register, scope, profile(texts, skip), ask)


def choose(store: StyleSource, pkey: str, known: bool, config: object, skip: frozenset[str] = frozenset()) -> Batch:
    """D4. 1) au moins 3 exemples de CETTE personne -> les 6 plus récents ; 2) sinon le registre de la personne, ou
    « inconnu » hors carnet ; 3) personne du carnet sans registre : question (une fois par 24 h) puis « inconnu » ;
    4) rien dans l'ensemble retenu -> lot vide (aucune réécriture). Magasin vide : jamais de question (D11)."""
    own = _by_age(store.person_examples(pkey))
    register = store.register_of(pkey)
    if len(own) >= PERSON_MIN:
        return _batch(list(reversed(own[-PERSON_BATCH:])), register or "inconnu", "person", skip)
    ask = False
    if not register:
        register = "inconnu"
        ask = bool(known and store.total() > 0 and policy.setting(config, "style_ask_register") == "on"
                   and not store.asked_recently(pkey))
    items = register_pick(store.register_examples(register))
    if not items:
        return Batch(register=register, ask=bool(ask))
    return _batch(items, register, "register", skip, bool(ask))
