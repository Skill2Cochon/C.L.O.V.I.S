"""Message téléphone v1 du lien avec le Clovis du PC (contrat du poste).

Équivalent Python du schéma zod `TelephoneMessageSchema` et de `signableString`
(contrat du poste), à l'octet près. Bibliothèque standard seule.

Écarts JavaScript / Python traités ici :
- longueurs comptées en unités UTF-16 (comme zod), pas en points de code ;
- classes de caractères écrites en ASCII explicite (« \\d » de Python reconnaît tous les chiffres Unicode) ;
- `re.fullmatch` partout (« $ » de Python accepte un saut de ligne final) ;
- `trim()` de JavaScript reproduit (ensemble de blancs différent de `str.strip`) ;
- un booléen n'est jamais un nombre ; 1.0 vaut 1 (JSON.parse ne distingue pas) ;
- NaN / Infinity refusés au décodage (JSON.parse les refuse).
Écart volontaire, plus strict que le PC : `ts` doit être une date réelle (V8 accepte « 02-30 » et « T24:00:00 »).

Aucun secret ni texte de message n'apparaît dans une exception : motifs courts seulement.
"""
from __future__ import annotations

import hashlib
import hmac
import json
import math
import re
import secrets
from dataclasses import dataclass, field
from datetime import datetime, timezone
from typing import Any, Mapping, Optional

VERSION = 1
TYPES = ("message", "appel_manque", "demande", "etat", "savoir")
SENS = ("montant", "descendant")
RESUME_MAX = 1000
REF_MAX = 256
TAILLE_MAX_OCTETS = 4096
AGE_MAX_MS = 48 * 60 * 60 * 1000
DERIVE_MAX_MS = 10 * 60 * 1000
# Chaînes de contrat partagées avec le programme du PC (hors de ce dépôt) : ne pas renommer, sinon le lien téléphone-PC casse.
SIGN_DOMAIN = "jarvis-telephone"

SUJET_MONTANT = "jarvis-montant"
SUJET_ETAT = "jarvis-etat"
SUJET_DESCENDANT = "jarvis-descendant"
_SUJET_PAR_TYPE = {
    "etat": SUJET_ETAT,
    "message": SUJET_MONTANT,
    "appel_manque": SUJET_MONTANT,
    "demande": SUJET_MONTANT,
}

CHAMPS_OBLIGATOIRES = ("v", "id", "ts", "kid", "sens", "type", "resume", "priorite", "nonce", "sig")
CHAMPS_PERMIS = frozenset(CHAMPS_OBLIGATOIRES + ("ref",))

_RE_ID = re.compile(r"[A-Za-z0-9_-]{1,64}")
_RE_KID = re.compile(r"[A-Za-z0-9_-]{1,32}")
_RE_NONCE = re.compile(r"[A-Za-z0-9_-]{16,64}")
_RE_SIG = re.compile(r"[0-9a-f]{64}")
_RE_TS = re.compile(r"([0-9]{4})-([0-9]{2})-([0-9]{2})T([0-9]{2}):([0-9]{2}):([0-9]{2})(\.([0-9]{3}))?Z")
_RE_CONTROLE = re.compile("[\u0000-\u001f\u007f]")

# Blancs retirés par String.prototype.trim (WhiteSpace + LineTerminator d'ECMAScript ; Zs d'Unicode).
_BLANCS_JS = frozenset(
    "\u0009\u000a\u000b\u000c\u000d         "
    "         　﻿"
)


class ContratErreur(ValueError):
    """Refus du contrat : `motif` court, jamais de contenu."""

    def __init__(self, motif: str) -> None:
        super().__init__(motif)
        self.motif = motif


@dataclass(frozen=True)
class Verdict:
    ok: bool
    motif: Optional[str] = None
    message: Optional[Mapping[str, Any]] = field(default=None, repr=False)


# ----- outils d'équivalence JavaScript -----

def longueur_utf16(s: str) -> int:
    """Longueur comme `String.length` de JavaScript (un émoji hors plan de base compte 2)."""
    return sum(2 if ord(c) > 0xFFFF else 1 for c in s)


def trim_js(s: str) -> str:
    """Équivalent de `String.prototype.trim`."""
    debut, fin = 0, len(s)
    while debut < fin and s[debut] in _BLANCS_JS:
        debut += 1
    while fin > debut and s[fin - 1] in _BLANCS_JS:
        fin -= 1
    return s[debut:fin]


def _utf8_strict(s: str) -> bool:
    try:
        s.encode("utf-8")
    except UnicodeEncodeError:
        return False
    return True


def _entier_json(x: Any) -> Optional[int]:
    """Entier au sens de zod (`z.number().int()`) ; un booléen n'en est pas un."""
    if isinstance(x, bool):
        return None
    if isinstance(x, int):
        return x
    if isinstance(x, float) and math.isfinite(x) and x.is_integer():
        return int(x)
    return None


def ts_en_ms(ts: str) -> Optional[int]:
    """Millisecondes depuis l'époque d'un `ts` de forme stricte et de date réelle ; None sinon."""
    m = _RE_TS.fullmatch(ts)
    if m is None:
        return None
    an, mois, jour, h, mi, s = (int(m.group(i)) for i in range(1, 7))
    ms = int(m.group(8)) if m.group(8) else 0
    try:
        d = datetime(an, mois, jour, h, mi, s, ms * 1000, tzinfo=timezone.utc)
    except ValueError:
        return None
    return int(d.timestamp()) * 1000 + ms


def ts_depuis_epoch(now: float) -> str:
    """`ts` UTC avec millisecondes et « Z » (même forme que `Date.toISOString`)."""
    total_ms = math.floor(now * 1000)
    d = datetime.fromtimestamp(total_ms // 1000, tz=timezone.utc)
    return d.strftime("%Y-%m-%dT%H:%M:%S") + ".%03dZ" % (total_ms % 1000)


# ----- schéma -----

def _chaine(o: Mapping[str, Any], cle: str) -> str:
    x = o.get(cle)
    if not isinstance(x, str) or not _utf8_strict(x):
        raise ContratErreur("forme")
    return x


def _motif(o: Mapping[str, Any], cle: str, motif: re.Pattern[str]) -> str:
    x = _chaine(o, cle)
    if motif.fullmatch(x) is None:
        raise ContratErreur("forme")
    return x


def _choix(o: Mapping[str, Any], cle: str, valeurs: tuple[str, ...]) -> str:
    x = _chaine(o, cle)
    if x not in valeurs:
        raise ContratErreur("forme")
    return x


def _resume(o: Mapping[str, Any]) -> str:
    x = _chaine(o, "resume")
    if longueur_utf16(x) > RESUME_MAX or len(trim_js(x)) == 0:
        raise ContratErreur("forme")
    return x


def _ref(o: Mapping[str, Any]) -> str:
    x = _chaine(o, "ref")
    n = longueur_utf16(x)
    if n < 1 or n > REF_MAX or _RE_CONTROLE.search(x) is not None:
        raise ContratErreur("forme")
    return x


def _ts(o: Mapping[str, Any]) -> str:
    x = _chaine(o, "ts")
    if ts_en_ms(x) is None:
        raise ContratErreur("forme")
    return x


def valider(donnee: Any, *, avec_sig: bool = True) -> dict[str, Any]:
    """Valide comme `TelephoneMessageSchema` (objet strict) et rend un NOUVEL objet normalisé.

    `avec_sig=False` valide un message encore non signé (sans le champ `sig`). Lève ContratErreur("forme").
    """
    if not isinstance(donnee, dict):
        raise ContratErreur("forme")
    permis = CHAMPS_PERMIS if avec_sig else CHAMPS_PERMIS - {"sig"}
    if any(not isinstance(k, str) or k not in permis for k in donnee):
        raise ContratErreur("forme")
    obligatoires = CHAMPS_OBLIGATOIRES if avec_sig else tuple(c for c in CHAMPS_OBLIGATOIRES if c != "sig")
    if any(c not in donnee for c in obligatoires):
        raise ContratErreur("forme")
    v = _entier_json(donnee["v"])
    priorite = _entier_json(donnee["priorite"])
    if v != VERSION or priorite is None or not 1 <= priorite <= 5:
        raise ContratErreur("forme")
    sortie: dict[str, Any] = {
        "v": VERSION,
        "id": _motif(donnee, "id", _RE_ID),
        "ts": _ts(donnee),
        "kid": _motif(donnee, "kid", _RE_KID),
        "sens": _choix(donnee, "sens", SENS),
        "type": _choix(donnee, "type", TYPES),
        "resume": _resume(donnee),
        "priorite": priorite,
    }
    if "ref" in donnee:
        sortie["ref"] = _ref(donnee)
    sortie["nonce"] = _motif(donnee, "nonce", _RE_NONCE)
    if avec_sig:
        sortie["sig"] = _motif(donnee, "sig", _RE_SIG)
    return sortie


# ----- signature -----

def chaine_a_signer(msg: Mapping[str, Any]) -> str:
    """Identique à `signableString` : à n'appeler que sur un message validé (normalisé)."""
    return "\n".join([
        SIGN_DOMAIN, str(msg["v"]), msg["sens"], msg["type"], msg["id"], msg["ts"], msg["nonce"],
        msg["kid"], str(msg["priorite"]), msg.get("ref", ""), msg["resume"],
    ])


def _cle(secret: str) -> bytes:
    if not isinstance(secret, str) or not secret or not _utf8_strict(secret):
        raise ContratErreur("cle")
    return secret.encode("utf-8")


def calculer_sig(msg: Mapping[str, Any], secret: str) -> str:
    """HMAC-SHA256 (clé = octets UTF-8 du secret) de la chaîne à signer, hexadécimal minuscule."""
    return hmac.new(_cle(secret), chaine_a_signer(msg).encode("utf-8"), hashlib.sha256).hexdigest()


def signer(msg: Mapping[str, Any], secret: str) -> dict[str, Any]:
    """Rend une copie validée et signée (le champ `sig` éventuel de l'entrée est ignoré)."""
    sans_sig = {k: v for k, v in msg.items() if k != "sig"}
    propre = valider(sans_sig, avec_sig=False)
    return {**propre, "sig": calculer_sig(propre, secret)}


def signature_ok(msg: Mapping[str, Any], cles: Mapping[str, str]) -> str:
    """'ok', 'kid' (kid inconnu) ou 'signature' ; comparaison en temps constant."""
    secret = cles.get(msg["kid"])
    if secret is None:
        return "kid"
    attendue = calculer_sig(msg, secret)
    return "ok" if hmac.compare_digest(attendue.encode("ascii"), str(msg["sig"]).encode("ascii")) else "signature"


# ----- sens montant : fabrication -----

def sujet_pour(type_: str) -> str:
    """Sujet ntfy selon le type ; `savoir` (et tout type inconnu) refusé."""
    sujet = _SUJET_PAR_TYPE.get(type_)
    if sujet is None:
        raise ContratErreur("type")
    return sujet


def serialiser(msg: Mapping[str, Any]) -> str:
    """JSON compact, non-ASCII en clair (même forme que JSON.stringify)."""
    return json.dumps(dict(msg), ensure_ascii=False, separators=(",", ":"))


def fabriquer_montant(
    *,
    type_: str,
    resume: str,
    kid: str,
    secret: str,
    now: float,
    priorite: int = 3,
    ref: Optional[str] = None,
    id_: Optional[str] = None,
) -> tuple[str, dict[str, Any], str]:
    """Fabrique un message montant signé : rend (sujet, message, corps JSON). Lève ContratErreur(motif)."""
    sujet = sujet_pour(type_)
    brut: dict[str, Any] = {
        "v": VERSION,
        "id": id_ if id_ is not None else "pix-" + secrets.token_urlsafe(12),
        "ts": ts_depuis_epoch(now),
        "kid": kid,
        "sens": "montant",
        "type": type_,
        "resume": resume,
        "priorite": priorite,
        "nonce": secrets.token_urlsafe(18),
    }
    if ref is not None:
        brut = {**brut, "ref": ref}
    msg = signer(brut, secret)
    corps = serialiser(msg)
    if len(corps.encode("utf-8")) > TAILLE_MAX_OCTETS:
        raise ContratErreur("taille")
    return sujet, msg, corps


# ----- sens descendant : vérification -----

def _refuser_constante(_nom: str) -> Any:
    raise ValueError("constante")


def decoder_json(brut: str) -> Any:
    """JSON.parse : NaN / Infinity refusés. Lève ContratErreur("json")."""
    try:
        return json.loads(brut, parse_constant=_refuser_constante)
    except (ValueError, RecursionError):
        raise ContratErreur("json") from None


def verifier_descendant(brut: Any, cles: Mapping[str, str], now: float) -> Verdict:
    """Contrôles dans l'ordre du PC : taille, json, forme, sens, kid, signature, age, type."""
    if not isinstance(brut, str):
        return Verdict(False, "forme")
    if len(brut.encode("utf-8", "surrogatepass")) > TAILLE_MAX_OCTETS:
        return Verdict(False, "taille")
    try:
        msg = valider(decoder_json(brut))
    except ContratErreur as e:
        return Verdict(False, e.motif)
    if msg["sens"] != "descendant":
        return Verdict(False, "sens")
    try:
        verdict_sig = signature_ok(msg, cles)
    except ContratErreur:
        return Verdict(False, "kid")
    if verdict_sig != "ok":
        return Verdict(False, verdict_sig)
    ts_ms = ts_en_ms(msg["ts"])
    ecart = math.floor(now * 1000) - (ts_ms if ts_ms is not None else 0)
    if ecart > AGE_MAX_MS or ecart < -DERIVE_MAX_MS:
        return Verdict(False, "age")
    if msg["type"] != "message":
        return Verdict(False, "type")
    return Verdict(True, None, msg)
