"""Réseau du lien avec le PC : publication montante et relève descendante sur le relais ntfy.

Adresse du relais : https obligatoire (http seulement pour 127.0.0.1 ou [::1] ET `essai=True`, réservé aux
tests), sans identifiants, chemin, requête ni fragment ; « localhost » refusé. Jeton « tk_… » dans l'en-tête
Authorization, jamais dans l'URL. Aucune redirection suivie (http.client n'en suit pas), délai par opération
ET échéance totale par requête (un guet coupe la socket), taille de réponse lue bornée. Un seul vidage ou
une seule relève à la fois par magasin (`verrou_reseau` pris sans attendre, sinon arret="occupe").
Pas de minuterie de relève : l'appelant décide quand appeler. Journaux : motifs et nombres seulement.
"""
from __future__ import annotations

import contextlib
import hmac
import http.client
import json
import logging
import re
import socket
import ssl
import threading
import time
from dataclasses import dataclass, field
from typing import Any, Iterator, Mapping, Optional
from urllib.parse import quote, urlsplit

from . import pc_link
from .pc_link_store import MagasinLien

log = logging.getLogger("jarvis.pc_link")

DELAI_S = 10.0
ECHEANCE_S = 30.0
RELEVE_MAX_OCTETS = 2 * 1024 * 1024
REPONSE_PUBLICATION_MAX = 64 * 1024
HOTES_ESSAI = ("127.0.0.1", "::1")
_RE_JETON = re.compile(r"tk_[A-Za-z0-9_-]{1,250}")
_RE_ID_NTFY = re.compile(r"[A-Za-z0-9]{1,64}")
_RE_HOTE = re.compile(r"[A-Za-z0-9.-]{1,253}")


class LienErreur(ValueError):
    def __init__(self, motif: str) -> None:
        super().__init__(motif)
        self.motif = motif


@dataclass(frozen=True)
class Relais:
    schema: str
    hote: str
    port: int

    @property
    def base(self) -> str:
        hote = "[%s]" % self.hote if ":" in self.hote else self.hote
        return "%s://%s:%d" % (self.schema, hote, self.port)


@dataclass(frozen=True)
class Reponse:
    statut: int
    corps: bytes = field(default=b"", repr=False)
    tronque: bool = False
    motif: Optional[str] = None


@dataclass(frozen=True)
class BilanEnvoi:
    envoyes: int = 0
    jetes: int = 0
    gardes: int = 0
    arret: Optional[str] = None


@dataclass(frozen=True)
class BilanReleve:
    acceptes: tuple[Mapping[str, Any], ...] = field(default=(), repr=False)
    rejets: Mapping[str, int] = field(default_factory=dict)
    arret: Optional[str] = None


# ----- validation -----

def valider_relais(url: Any, *, essai: bool = False) -> Relais:
    """Valide l'adresse du relais ; lève LienErreur('adresse') sans jamais citer l'adresse.

    http n'est permis que vers la boucle locale ET avec `essai=True` (tests) : sur Android, n'importe quelle
    app peut écouter un port de 127.0.0.1 et y recevrait le jeton en clair.
    """
    if not isinstance(url, str) or not url.isascii() or any(c.isspace() or ord(c) < 32 for c in url):
        raise LienErreur("adresse")
    if "?" in url or "#" in url or "\\" in url:
        raise LienErreur("adresse")
    try:
        p = urlsplit(url)
        port = p.port
    except ValueError:
        raise LienErreur("adresse") from None
    hote = p.hostname or ""
    if p.scheme not in ("https", "http") or "@" in p.netloc or p.path not in ("", "/"):
        raise LienErreur("adresse")
    if not hote or hote == "localhost" or hote.endswith(".localhost"):
        raise LienErreur("adresse")
    if p.scheme == "http" and (not essai or hote not in HOTES_ESSAI):
        raise LienErreur("adresse")
    if hote != "::1" and _RE_HOTE.fullmatch(hote) is None:
        raise LienErreur("adresse")
    return Relais(p.scheme, hote, port if port is not None else (443 if p.scheme == "https" else 80))


def valider_jeton(jeton: Any) -> str:
    if not isinstance(jeton, str) or _RE_JETON.fullmatch(jeton) is None:
        raise LienErreur("jeton")
    return jeton


# ----- HTTP bas niveau -----

def _connexion(relais: Relais, delai: float, ctx: Optional[ssl.SSLContext]) -> http.client.HTTPConnection:
    if relais.schema == "https":
        return http.client.HTTPSConnection(relais.hote, relais.port, timeout=delai,
                                           context=ctx or ssl.create_default_context())
    return http.client.HTTPConnection(relais.hote, relais.port, timeout=delai)


def _guet(conn: http.client.HTTPConnection, fin: float, coupe: threading.Event) -> threading.Timer:
    """Minuterie qui coupe la socket à l'échéance totale (débloque un recv en cours)."""
    def couper() -> None:
        coupe.set()
        sock = conn.sock
        if sock is not None:
            with contextlib.suppress(OSError):
                sock.shutdown(socket.SHUT_RDWR)
    guet = threading.Timer(max(0.0, fin - time.monotonic()), couper)
    guet.daemon = True
    guet.start()
    return guet


def _lire_borne(rep: http.client.HTTPResponse, max_octets: int, fin: float) -> Optional[bytes]:
    """Lit au plus max_octets + 1 octets par blocs ; None si l'échéance totale est passée."""
    morceaux: list[bytes] = []
    total = 0
    while total <= max_octets:
        if time.monotonic() > fin:
            return None
        bloc = rep.read1(min(65536, max_octets + 1 - total))
        if not bloc:
            break
        morceaux.append(bloc)
        total += len(bloc)
    return b"".join(morceaux)


def requete(relais: Relais, methode: str, chemin: str, jeton: str, corps: Optional[bytes] = None, *,
            delai: float = DELAI_S, echeance: float = ECHEANCE_S, max_octets: int = REPONSE_PUBLICATION_MAX,
            ctx: Optional[ssl.SSLContext] = None) -> Reponse:
    """Une requête ; statut 0 et motif 'reseau' si injoignable ou échéance passée ; 3xx jamais suivi."""
    entetes = {"Authorization": "Bearer " + jeton, "Accept": "application/json"}
    if corps is not None:
        entetes["Content-Type"] = "text/plain; charset=utf-8"
    fin = time.monotonic() + echeance
    coupe = threading.Event()
    conn = _connexion(relais, delai, ctx)
    guet = _guet(conn, fin, coupe)
    try:
        conn.request(methode, chemin, body=corps, headers=entetes)
        rep = conn.getresponse()
        lu = _lire_borne(rep, max_octets, fin)
        if lu is None or coupe.is_set():
            return Reponse(0, b"", False, "reseau")
        motif = "redirection" if 300 <= rep.status < 400 else None
        return Reponse(rep.status, lu[:max_octets], len(lu) > max_octets, motif)
    except (OSError, http.client.HTTPException, ssl.SSLError, ValueError):
        return Reponse(0, b"", False, "reseau")
    finally:
        guet.cancel()
        conn.close()


def publier(relais: Relais, sujet: str, jeton: str, corps: str, **opts: Any) -> Reponse:
    """POST <base>/<sujet> avec le JSON du message en corps."""
    return requete(relais, "POST", "/" + quote(sujet, safe=""), jeton, corps.encode("utf-8"), **opts)


def relever_brut(relais: Relais, jeton: str, since: str, **opts: Any) -> Reponse:
    """GET <base>/jarvis-descendant/json?poll=1&since=<since>."""
    chemin = "/%s/json?poll=1&since=%s" % (pc_link.SUJET_DESCENDANT, quote(since, safe=""))
    return requete(relais, "GET", chemin, jeton, max_octets=opts.pop("max_octets", RELEVE_MAX_OCTETS), **opts)


# ----- vider la file -----

def _preparer(url: str, jeton: str, essai: bool) -> tuple[Optional[Relais], Optional[str]]:
    try:
        relais = valider_relais(url, essai=essai)
        valider_jeton(jeton)
    except LienErreur as e:
        return None, e.motif
    return relais, None


@contextlib.contextmanager
def _seul(magasin: MagasinLien) -> Iterator[bool]:
    """Prend `verrou_reseau` sans attendre ; rend False s'il est déjà pris (autre vidage ou relève en cours)."""
    pris = magasin.verrou_reseau.acquire(blocking=False)
    try:
        yield pris
    finally:
        if pris:
            magasin.verrou_reseau.release()


def vider_file(magasin: MagasinLien, url: str, jeton: str, now: float, *, essai: bool = False,
               **opts: Any) -> BilanEnvoi:
    """Envoie ce qui est dû : 2xx retiré, 401/403 arrêt (jeton refusé), 400/413 jeté, réseau gardé."""
    relais, motif = _preparer(url, jeton, essai)
    if relais is None:
        return BilanEnvoi(arret=motif)
    if magasin.degrade is not None:
        return BilanEnvoi(arret="degrade")
    with _seul(magasin) as pris:
        if not pris:
            return BilanEnvoi(arret="occupe")
        return _vider(magasin, relais, jeton, now, **opts)


def _vider(magasin: MagasinLien, relais: Relais, jeton: str, now: float, **opts: Any) -> BilanEnvoi:
    magasin.purger(now)
    envoyes = jetes = 0
    arret: Optional[str] = None
    for entree in magasin.dus(now):
        rep = publier(relais, entree.sujet, jeton, entree.corps, **opts)
        if 200 <= rep.statut < 300:
            magasin.marquer_envoye(entree.id, now)
            envoyes += 1
        elif rep.statut in (401, 403):
            magasin.refuser_jeton()
            arret = "jeton_refuse"
            break
        elif rep.statut in (400, 413):
            magasin.jeter(entree.id, "http_%d" % rep.statut)
            jetes += 1
        else:
            arret = rep.motif or "http_%d" % rep.statut
            magasin.echec(now, arret)
            break
    gardes = len(magasin.file())
    log.info("pc_link : envoi, %d envoye(s), %d jete(s), %d garde(s), arret=%s", envoyes, jetes, gardes, arret)
    return BilanEnvoi(envoyes, jetes, gardes, arret)


# ----- relever -----

def _lignes(corps: bytes, tronque: bool) -> list[str]:
    texte = corps.decode("utf-8", "replace")
    lignes = texte.split("\n")
    if tronque:
        lignes = lignes[:-1]
    return [l.strip() for l in lignes if l.strip()]


def _evenement(ligne: str) -> Optional[dict[str, Any]]:
    try:
        o = json.loads(ligne, parse_constant=pc_link._refuser_constante)
    except (ValueError, RecursionError):
        return None
    if not isinstance(o, dict) or not isinstance(o.get("id"), str) or not isinstance(o.get("event"), str):
        return None
    return o


def _plus(d: Mapping[str, int], cle: str) -> dict[str, int]:
    return {**d, cle: d.get(cle, 0) + 1}


def trier_evenements(lignes: list[str], magasin: MagasinLien, cles: Mapping[str, str],
                     now: float) -> tuple[tuple[Mapping[str, Any], ...], dict[str, int], Optional[str], tuple[str, ...]]:
    """Garde les événements « message » valides et nouveaux ; rend (acceptés, rejets, curseur, id vus)."""
    acceptes: list[Mapping[str, Any]] = []
    rejets: dict[str, int] = {}
    vus: list[str] = []
    curseur: Optional[str] = None
    for ligne in lignes:
        ev = _evenement(ligne)
        if ev is None:
            rejets = _plus(rejets, "evenement")
            continue
        if ev["event"] != "message":
            continue
        if _RE_ID_NTFY.fullmatch(ev["id"]) is None:
            rejets = _plus(rejets, "evenement")
            continue
        curseur = ev["id"]
        topic = ev.get("topic")
        if not isinstance(topic, str) or topic != pc_link.SUJET_DESCENDANT:
            rejets = _plus(rejets, "sujet")
            continue
        verdict = pc_link.verifier_descendant(ev.get("message"), cles, now)
        if not verdict.ok or verdict.message is None:
            rejets = _plus(rejets, verdict.motif or "forme")
            continue
        id_msg = verdict.message["id"]
        if id_msg in vus or magasin.deja_vu(id_msg):
            rejets = _plus(rejets, "rejeu")
            continue
        vus.append(id_msg)
        acceptes.append(verdict.message)
    return tuple(acceptes), rejets, curseur, tuple(vus)


def cles_separees(cles: Mapping[str, str], kid_montant: str, secret_montant: str) -> bool:
    """Vrai si les clés descendantes sont utilisables et distinctes de la clé montante (kid ET secret)."""
    if not isinstance(kid_montant, str) or not isinstance(secret_montant, str) or not secret_montant:
        return False
    if not isinstance(cles, Mapping) or not cles or kid_montant in cles:
        return False
    montant = secret_montant.encode("utf-8", "surrogatepass")
    for kid, secret in cles.items():
        if not isinstance(kid, str) or not isinstance(secret, str) or not secret:
            return False
        if hmac.compare_digest(secret.encode("utf-8", "surrogatepass"), montant):
            return False
    return True


def relever(magasin: MagasinLien, url: str, jeton: str, cles: Mapping[str, str], now: float, *,
            kid_montant: str, secret_montant: str, ignorer_attente: bool = False, essai: bool = False,
            **opts: Any) -> BilanReleve:
    """Relève le descendant : rend les messages acceptés, avance le curseur, compte les refus par motif.

    `kid_montant` / `secret_montant` ne servent qu'à refuser (arret="cles") des clés descendantes qui
    contiendraient la clé montante : un message signé avec la clé montante ne doit jamais passer.
    """
    relais, motif = _preparer(url, jeton, essai)
    if relais is None:
        return BilanReleve(arret=motif)
    if not cles_separees(cles, kid_montant, secret_montant):
        return BilanReleve(arret="cles")
    if magasin.degrade is not None:
        return BilanReleve(arret="degrade")
    with _seul(magasin) as pris:
        if not pris:
            return BilanReleve(arret="occupe")
        return _relever(magasin, relais, jeton, cles, now, ignorer_attente, **opts)


def _relever(magasin: MagasinLien, relais: Relais, jeton: str, cles: Mapping[str, str], now: float,
             ignorer_attente: bool, **opts: Any) -> BilanReleve:
    if magasin.sante(now)["statut"] == "jeton_refuse":
        return BilanReleve(arret="jeton_refuse")
    if not ignorer_attente and not magasin.peut_essayer(now):
        return BilanReleve(arret="attente")
    rep = relever_brut(relais, jeton, magasin.since(), **opts)
    if rep.statut in (401, 403):
        magasin.refuser_jeton()
        return BilanReleve(arret="jeton_refuse")
    if not 200 <= rep.statut < 300:
        arret = rep.motif or "http_%d" % rep.statut
        magasin.echec(now, arret)
        return BilanReleve(arret=arret)
    magasin.succes_reseau()
    acceptes, rejets, curseur, vus = trier_evenements(_lignes(rep.corps, rep.tronque), magasin, cles, now)
    magasin.noter_releve(curseur, vus, rejets, len(acceptes))
    log.info("pc_link : releve, %d accepte(s), refus %s", len(acceptes),
             ",".join("%s=%d" % (k, v) for k, v in sorted(rejets.items())) or "aucun")
    return BilanReleve(acceptes, rejets, "tronque" if rep.tronque else None)
