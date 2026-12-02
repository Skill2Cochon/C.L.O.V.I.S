"""Vie privée de ce que Jarvis écrit sur disque (cahier 1.15, §1 et décision 3).

- `redact(text)` : LA fonction de masquage, appliquée à tout texte écrit dans le journal, `memory.json` et
  `people.json`. Elle remplace par « [masqué] » les codes (règle de `policy._sensitive_text`), les suites de
  9 chiffres ou plus (numéros de téléphone, cartes de 13 à 19 chiffres), les IBAN et les liens (règle de
  `copilot_analysis._defang`).
- `neutral(text, max_len)` : texte d'un tiers ou d'un résumé rendu inoffensif dans un prompt (une ligne).
- `private_dir(path)`, `write_atomic(path, text)`, `append_private(path, text)` : dossier 700, fichiers 600 créés
  par `os.open(..., 0o600)` (jamais par l'umask), réécriture atomique (fichier temporaire puis `replace`).
"""
import os
import re
import unicodedata
from pathlib import Path

from . import policy

MASK = "[masqué]"
_WORD = re.compile(r"[^\W_]+")
_LONG_DIGITS = re.compile(r"(?<!\w)\+?\d(?:[ .\-]?\d){8,}(?!\w)")
_IBAN = re.compile(r"\b[A-Z]{2}\d{2}(?: ?[A-Z0-9]{4}){2,7}(?: ?[A-Z0-9]{1,3})?\b", re.IGNORECASE)
# Mots qui annoncent un secret : la valeur qui suit (après quelques mots de liaison) est masquée.
SECRET_LEADS = tuple(tuple(lead.split()) for lead in (
    "mot de passe", "password", "passcode", "mdp", "pin", "code pin", "code secret", "code wifi", "otp",
))
LINK_WORDS = frozenset({"est", "c", "le", "la", "l", "les", "mon", "ma", "ton", "ta", "son", "sa", "du", "de", "d",
                        "is", "the", "my", "your", "egal", "vaut", "a", "en", "sera", "reste"})
MAX_LINK_WORDS = 3
# Liens et numéros (écoute muette, copilote) : déplacés ici depuis copilot_analysis, qui les réimporte.
_URL = re.compile(r"\b(?:https?\S*|www\.\S*)", re.IGNORECASE)
_DOMAIN = re.compile(r"\b[\w-]+\.(?:com|be|fr|net|org|io|me|ly)\b", re.IGNORECASE)
_LONG_NUMBER = re.compile(r"\d(?:[ .]?\d){5,}")
_BINARY = getattr(os, "O_BINARY", 0)  # Windows : sans lui, os.write traduirait les fins de ligne


def _tokens(text: str) -> list[tuple[int, int, str]]:
    """(début, fin, forme normalisée) de chaque mot ou nombre du texte."""
    found = []
    for match in _WORD.finditer(text):
        norm = "".join(policy.normalize_words(match.group(0)))
        if norm:
            found.append((match.start(), match.end(), norm))
    return found


def _code_indices(words: list[str]) -> set[int]:
    """Indices des mots à masquer : codes chiffrés près d'un mot « code », jetons mixtes près de « login »."""
    anchors = [i for i, w in enumerate(words) if w in policy.CODE_KEYWORDS]
    masked: set[int] = set()
    for position in policy._code_positions(words):
        if any(abs(position - anchor) <= policy.CODE_DISTANCE for anchor in anchors):
            masked |= {position, position + 1} if len(words[position]) == 3 else {position}
    token_anchors = [i for i, w in enumerate(words) if w in policy.TOKEN_KEYWORDS or w.startswith("verif")]
    for i, word in enumerate(words):
        mixed = any(c.isdigit() for c in word) and any(c.isalpha() for c in word)
        if 6 <= len(word) <= 12 and word.isascii() and mixed and any(
                abs(i - anchor) <= policy.CODE_DISTANCE for anchor in token_anchors):
            masked.add(i)
    return masked & set(range(len(words)))


def _secret_indices(words: list[str]) -> set[int]:
    """La valeur qui suit « mot de passe », « code wifi »… (après au plus trois mots de liaison)."""
    masked: set[int] = set()
    for lead in SECRET_LEADS:
        size = len(lead)
        for start in range(len(words) - size + 1):
            if tuple(words[start:start + size]) != lead:
                continue
            index, skipped = start + size, 0
            while index < len(words) and words[index] in LINK_WORDS and skipped < MAX_LINK_WORDS:
                index, skipped = index + 1, skipped + 1
            if index < len(words):
                masked.add(index)
    return masked


def _link_spans(text: str) -> list[tuple[int, int]]:
    return [m.span() for rule in (_URL, _DOMAIN) for m in rule.finditer(text)]


def _defang(text: str) -> str:
    """Liens et longs numéros remplacés par [lien] / [numéro] (texte d'un modèle, avant affichage)."""
    return _LONG_NUMBER.sub("[numéro]", _DOMAIN.sub("[lien]", _URL.sub("[lien]", text)))


def _merge(spans: list[tuple[int, int]]) -> list[tuple[int, int]]:
    merged: list[tuple[int, int]] = []
    for start, end in sorted(spans):
        if merged and start <= merged[-1][1]:
            merged[-1] = (merged[-1][0], max(end, merged[-1][1]))
        else:
            merged.append((start, end))
    return merged


def redact(text: object) -> str:
    """Texte sans code, mot de passe, numéro (téléphone, carte), IBAN ni lien : chacun devient « [masqué] »."""
    value = str(text or "")
    if not value:
        return ""
    tokens = _tokens(value.replace("€", " "))
    words = [norm for _, _, norm in tokens]
    indices = _code_indices(words) | _secret_indices(words)
    spans = [(tokens[i][0], tokens[i][1]) for i in indices]
    spans += [m.span() for rule in (_LONG_DIGITS, _IBAN) for m in rule.finditer(value)]
    spans += _link_spans(value)
    out, cursor = [], 0
    for start, end in _merge(spans):
        out += [value[cursor:start], MASK]
        cursor = end
    return "".join(out + [value[cursor:]])


def neutral(text: object, max_len: int) -> str:
    """Texte inséré dans un prompt : délimiteurs neutralisés, une seule ligne, borné (copilot_analysis.neutralize)."""
    value = unicodedata.normalize("NFC", str(text or "")).replace("\t", " ")
    # invisibles (Cc, Cf) retirés AVANT les marqueurs : « <\u200b<< » ne doit pas redevenir « <<< »
    value = "".join(ch for ch in value if ch == "\n" or unicodedata.category(ch) not in ("Cc", "Cf"))
    value = re.sub(r"<{3,}", "«", value)
    value = re.sub(r">{3,}", "»", value)
    return " ".join(value.replace("\n", " ").split())[:max_len].strip()


def private_dir(path: Path) -> None:
    """Crée le dossier en 700 (et le remet en 700 s'il existait plus ouvert)."""
    os.makedirs(path, mode=0o700, exist_ok=True)
    try:
        os.chmod(path, 0o700)
    except OSError:
        pass  # système de fichiers sans droits POSIX


def write_atomic(path: Path, text: str) -> None:
    """Réécrit `path` d'un bloc : fichier temporaire en 600 puis `replace`. Lève OSError en cas d'échec."""
    private_dir(path.parent)
    temporary = path.with_name(path.name + ".tmp")
    descriptor = os.open(temporary, os.O_WRONLY | os.O_CREAT | os.O_TRUNC | _BINARY, 0o600)
    try:
        os.write(descriptor, text.encode("utf-8"))
    finally:
        os.close(descriptor)
    os.replace(temporary, path)


def append_private(path: Path, text: str) -> None:
    """Ajoute `text` en fin de fichier (créé en 600). Lève OSError en cas d'échec."""
    private_dir(path.parent)
    descriptor = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_APPEND | _BINARY, 0o600)
    try:
        os.write(descriptor, text.encode("utf-8"))
    finally:
        os.close(descriptor)
