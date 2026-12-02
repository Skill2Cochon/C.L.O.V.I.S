"""État local du lien avec le PC : file montante, bridage, reprise, curseur de relève, rejeux, santé.

Un seul fichier JSON dans le dossier donné, écrit de façon atomique (fichier temporaire puis os.replace).
Un fichier illisible met le magasin en état « dégradé » explicite : on ne repart jamais d'une mémoire vide
en silence. L'horloge est toujours passée en paramètre. Aucun texte de message dans la santé ni les journaux.
"""
from __future__ import annotations

import contextlib
import functools
import json
import logging
import os
import secrets
import tempfile
import threading
from dataclasses import dataclass, field
from typing import Any, Callable, Mapping, Optional, TypeVar

from . import pc_link

FICHIER = "pc_link_etat.json"
VERSION_ETAT = 1
FILE_MAX = 200
VUS_MAX = 500
PLAFOND_PAR_HEURE = 30
FENETRE_S = 3600.0
ETAT_INTERVALLE_S = 900.0
ATTENTE_MIN_S = 60.0
ATTENTE_MAX_S = 3600.0
AGE_MAX_S = 48 * 3600.0
# Marge avant les 48 h du PC : un message envoyé à 47 h 59 arriverait périmé.
MARGE_AGE_S = 600.0

log = logging.getLogger("clovis.pc_link")


class _ErreurMotif(RuntimeError):
    def __init__(self, motif: str) -> None:
        super().__init__(motif)
        self.motif = motif


class MagasinDegrade(_ErreurMotif):
    """Le fichier d'état est illisible : rien n'est écrit tant que ce n'est pas réglé."""


class MagasinErreur(_ErreurMotif):
    """Écriture impossible : l'état précédent est conservé (en mémoire et sur disque)."""


@dataclass(frozen=True)
class Entree:
    id: str
    type: str
    sujet: str
    corps: str = field(repr=False)
    ts_ms: int
    ajoute: float


def _etat_neuf(now: float) -> dict[str, Any]:
    return {"v": VERSION_ETAT, "active_le": float(now), "file": [], "envois": [], "dernier_etat": None,
            "echecs": 0, "prochain_essai": None, "jeton_refuse": False, "curseur": None, "vus": [],
            "compteurs": {}, "rejets": {}}


_CLES_ENTREE = frozenset(("id", "type", "sujet", "corps", "ts_ms", "ajoute"))
_F = TypeVar("_F", bound=Callable[..., Any])


def _nombre(x: Any) -> bool:
    return isinstance(x, (int, float)) and not isinstance(x, bool)


def _entier(x: Any) -> bool:
    return isinstance(x, int) and not isinstance(x, bool)


def _entree_valide(e: Any) -> bool:
    if not isinstance(e, dict) or set(e) != _CLES_ENTREE:
        return False
    return (all(isinstance(e[k], str) for k in ("id", "type", "sujet", "corps"))
            and _entier(e["ts_ms"]) and _nombre(e["ajoute"]))


def _comptes_valides(d: Any) -> bool:
    return isinstance(d, dict) and all(isinstance(k, str) and _entier(v) for k, v in d.items())


def _recent(t: float, now: float) -> bool:
    """Dans la dernière heure ; un instant dans le futur (horloge qui a reculé) ne compte plus."""
    return 0 <= now - t < FENETRE_S


def _verrouille(f: _F) -> _F:
    @functools.wraps(f)
    def enveloppe(self: "MagasinLien", *a: Any, **k: Any) -> Any:
        with self._verrou:
            return f(self, *a, **k)
    return enveloppe  # type: ignore[return-value]


def _verrouiller_classe(cls: type) -> type:
    """Chaque méthode publique de la classe prend le verrou réentrant de l'instance."""
    for nom, f in list(vars(cls).items()):
        if not nom.startswith("_") and callable(f):
            setattr(cls, nom, _verrouille(f))
    return cls


def _etat_valide(o: Any) -> bool:
    if not isinstance(o, dict) or o.get("v") != VERSION_ETAT:
        return False
    return (_nombre(o.get("active_le"))
            and isinstance(o.get("file"), list) and all(_entree_valide(e) for e in o["file"])
            and isinstance(o.get("envois"), list) and all(_nombre(t) for t in o["envois"])
            and (o.get("dernier_etat") is None or _nombre(o.get("dernier_etat")))
            and _entier(o.get("echecs"))
            and (o.get("prochain_essai") is None or _nombre(o.get("prochain_essai")))
            and isinstance(o.get("jeton_refuse"), bool)
            and (o.get("curseur") is None or isinstance(o.get("curseur"), str))
            and isinstance(o.get("vus"), list) and all(isinstance(i, str) for i in o["vus"])
            and _comptes_valides(o.get("compteurs")) and _comptes_valides(o.get("rejets")))


def _plus(comptes: Mapping[str, int], cle: str, n: int = 1) -> dict[str, int]:
    return {**comptes, cle: comptes.get(cle, 0) + n}


def _effacer(tmp: str) -> None:
    with contextlib.suppress(OSError):
        os.unlink(tmp)


def ecrire_temporaire(dossier: str, contenu: str) -> str:
    """Écrit le contenu dans un temporaire du dossier (0600, fsync) ; rend son chemin. Rien ne reste si échec."""
    fd, tmp = tempfile.mkstemp(prefix=".pc_link-", suffix=".tmp", dir=dossier)
    try:
        with os.fdopen(fd, "w", encoding="utf-8", newline="\n") as f:
            f.write(contenu)
            f.flush()
            os.fsync(f.fileno())
    except BaseException:
        _effacer(tmp)
        raise
    return tmp


def ecrire_atomique(chemin: str, contenu: str) -> None:
    """Fichier temporaire dans le même dossier, fsync, puis os.replace (jamais de fichier à moitié écrit)."""
    tmp = ecrire_temporaire(os.path.dirname(chemin) or ".", contenu)
    try:
        os.replace(tmp, chemin)
    except BaseException:
        _effacer(tmp)
        raise


def _json(etat: Mapping[str, Any]) -> str:
    return json.dumps(etat, ensure_ascii=False, separators=(",", ":"))


@_verrouiller_classe
class MagasinLien:
    """État persistant du lien. Chaque modification fabrique un nouvel état, l'écrit, puis l'adopte.

    Sûr entre fils : chaque méthode publique prend `_verrou` (réentrant) ; `verrou_reseau` est pris SANS
    attendre par le client autour d'un vidage de file ou d'une relève.
    """

    def __init__(self, dossier: str, now: float) -> None:
        self._verrou = threading.RLock()
        self.verrou_reseau = threading.Lock()
        self._dossier = dossier
        self._chemin = os.path.join(dossier, FICHIER)
        self._degrade: Optional[str] = None
        self._etat: dict[str, Any] = {}
        os.makedirs(dossier, exist_ok=True)
        if not os.path.exists(self._chemin):
            self._ecrire(_etat_neuf(now))
            return
        try:
            with open(self._chemin, encoding="utf-8") as f:
                lu = json.load(f)
        except (OSError, ValueError, RecursionError):
            lu = None
        if not _etat_valide(lu):
            self._degrade = "illisible"
            log.warning("pc_link : fichier d'etat illisible, lien en etat degrade")
            return
        self._etat = lu

    # ----- interne -----

    def _exiger(self) -> dict[str, Any]:
        if self._degrade is not None:
            raise MagasinDegrade(self._degrade)
        return self._etat

    def _ecrire(self, nouveau: dict[str, Any]) -> None:
        try:
            ecrire_atomique(self._chemin, _json(nouveau))
        except OSError:
            log.warning("pc_link : ecriture de l'etat impossible")
            raise MagasinErreur("ecriture") from None
        self._etat = nouveau

    def _changer(self, **champs: Any) -> None:
        self._ecrire({**self._exiger(), **champs})

    # ----- lecture -----

    @property
    def degrade(self) -> Optional[str]:
        return self._degrade

    def file(self) -> tuple[Entree, ...]:
        if self._degrade is not None:
            return ()
        return tuple(Entree(**e) for e in self._etat["file"])

    def sante(self, now: float) -> dict[str, Any]:
        """Instantané de santé : nombres et motifs seulement."""
        if self._degrade is not None:
            return {"statut": "degrade", "motif": self._degrade}
        e = self._etat
        statut = "jeton_refuse" if e["jeton_refuse"] else "ok"
        return {"statut": statut, "file": len(e["file"]),
                "envois_derniere_heure": sum(1 for t in e["envois"] if _recent(t, now)),
                "echecs": e["echecs"], "prochain_essai": e["prochain_essai"],
                "compteurs": dict(e["compteurs"]), "rejets": dict(e["rejets"])}

    def since(self) -> str:
        """Dernier id ntfy traité, ou à la première relève l'heure d'activation en secondes (jamais « all »)."""
        e = self._exiger()
        return e["curseur"] if e["curseur"] is not None else str(int(e["active_le"]))

    def deja_vu(self, id_: str) -> bool:
        return id_ in self._exiger()["vus"]

    def peut_essayer(self, now: float) -> bool:
        e = self._exiger()
        if e["jeton_refuse"]:
            return False
        prochain = e["prochain_essai"]
        # Une attente plus longue que le maximum ne peut venir que d'une horloge qui a reculé : on réessaie.
        return prochain is None or now >= prochain or prochain - now > ATTENTE_MAX_S

    def dus(self, now: float) -> tuple[Entree, ...]:
        """Entrées à envoyer maintenant, dans l'ordre : reprise, plafond horaire hors « etat », « etat » à 15 min."""
        if self._degrade is not None or not self.peut_essayer(now):
            return ()
        e = self._etat
        restant = PLAFOND_PAR_HEURE - sum(1 for t in e["envois"] if _recent(t, now))
        dernier = e["dernier_etat"]
        etat_libre = dernier is None or not 0 <= now - dernier < ETAT_INTERVALLE_S
        choisies: list[Entree] = []
        for brut in e["file"]:
            entree = Entree(**brut)
            if entree.type == "etat":
                if etat_libre:
                    choisies.append(entree)
            elif restant > 0:
                choisies.append(entree)
                restant -= 1
        return tuple(choisies)

    # ----- file montante -----

    def _perime(self, ts_ms: int, now: float) -> bool:
        return now - ts_ms / 1000.0 >= AGE_MAX_S - MARGE_AGE_S

    def ajouter(self, sujet: str, msg: Mapping[str, Any], corps: str, now: float) -> str:
        """Met un message signé en file : 'ajoute', 'remplace' (etat), 'file_pleine' ou 'perime'."""
        e = self._exiger()
        ts_ms = pc_link.ts_en_ms(str(msg.get("ts", "")))
        if ts_ms is None or not isinstance(msg.get("id"), str) or not isinstance(msg.get("type"), str):
            raise MagasinErreur("forme")
        if self._perime(ts_ms, now):
            self._changer(compteurs=_plus(e["compteurs"], "perimes"))
            return "perime"
        entree = {"id": msg["id"], "type": msg["type"], "sujet": sujet, "corps": corps,
                  "ts_ms": ts_ms, "ajoute": float(now)}
        if msg["type"] == "etat":
            reste = [x for x in e["file"] if x["type"] != "etat"]
            resultat = "remplace" if len(reste) < len(e["file"]) else "ajoute"
        else:
            reste = [x for x in e["file"] if x["id"] != msg["id"]]
            resultat = "ajoute"
        if len(reste) >= FILE_MAX:
            self._changer(compteurs=_plus(e["compteurs"], "file_pleine"))
            return "file_pleine"
        self._changer(file=[*reste, entree], compteurs=_plus(e["compteurs"], "ajoutes"))
        return resultat

    def purger(self, now: float) -> int:
        """Jette les messages trop vieux pour le PC ; rend leur nombre (compté)."""
        e = self._exiger()
        garde = [x for x in e["file"] if not self._perime(x["ts_ms"], now)]
        n = len(e["file"]) - len(garde)
        if n:
            self._changer(file=garde, compteurs=_plus(e["compteurs"], "perimes", n))
        return n

    def marquer_envoye(self, id_: str, now: float) -> None:
        e = self._exiger()
        cible = [x for x in e["file"] if x["id"] == id_]
        if not cible:
            return
        envois = [t for t in e["envois"] if _recent(t, now)]
        etat = cible[0]["type"] == "etat"
        self._changer(file=[x for x in e["file"] if x["id"] != id_], envois=envois if etat else [*envois, float(now)],
                      dernier_etat=float(now) if etat else e["dernier_etat"], echecs=0, prochain_essai=None,
                      compteurs=_plus(e["compteurs"], "envoyes"))

    def jeter(self, id_: str, motif: str) -> None:
        e = self._exiger()
        self._changer(file=[x for x in e["file"] if x["id"] != id_],
                      compteurs=_plus(e["compteurs"], "jetes_" + motif))

    # ----- reprise et jeton -----

    def echec(self, now: float, motif: str) -> float:
        """Note un échec de réseau : attente qui double de 1 min à 1 h. Rend l'heure du prochain essai."""
        e = self._exiger()
        echecs = e["echecs"] + 1
        attente = min(ATTENTE_MAX_S, ATTENTE_MIN_S * 2 ** min(echecs - 1, 20))
        prochain = float(now) + attente
        self._changer(echecs=echecs, prochain_essai=prochain, compteurs=_plus(e["compteurs"], "echecs_" + motif))
        log.info("pc_link : echec reseau (%s), essai n %d, attente %d s", motif, echecs, int(attente))
        return prochain

    def succes_reseau(self) -> None:
        e = self._exiger()
        if e["echecs"] or e["prochain_essai"] is not None:
            self._changer(echecs=0, prochain_essai=None)

    def refuser_jeton(self) -> None:
        e = self._exiger()
        self._changer(jeton_refuse=True, compteurs=_plus(e["compteurs"], "jeton_refuse"))
        log.warning("pc_link : jeton refuse par le relais, lien arrete")

    def reprendre_jeton(self) -> None:
        """À appeler quand un nouveau jeton est saisi."""
        self._changer(jeton_refuse=False, echecs=0, prochain_essai=None)

    # ----- relève descendante -----

    def noter_releve(self, curseur: Optional[str], nouveaux_vus: tuple[str, ...],
                     rejets: Mapping[str, int], acceptes: int) -> None:
        """Une seule écriture par relève : curseur, mémoire bornée des id vus, refus par motif."""
        e = self._exiger()
        vus = [i for i in e["vus"] if i not in nouveaux_vus] + list(nouveaux_vus)
        cumul = dict(e["rejets"])
        for motif, n in rejets.items():
            cumul = _plus(cumul, motif, n)
        self._changer(curseur=curseur if curseur is not None else e["curseur"], vus=vus[-VUS_MAX:], rejets=cumul,
                      compteurs=_plus(_plus(e["compteurs"], "releves"), "recus", acceptes))

    def compter(self, cle: str) -> None:
        e = self._exiger()
        self._changer(compteurs=_plus(e["compteurs"], cle))

    # ----- sortie de l'état dégradé (geste explicite) -----

    def reinitialiser(self, now: float) -> str:
        """Met de côté le fichier illisible (nom unique, jamais effacé ni écrasé) et repart d'un état neuf.

        L'état neuf est écrit AVANT tout renommage ; en cas d'échec rien ne change (MagasinErreur("ecriture")).
        Rend le nom du fichier gardé (vide s'il n'y en avait pas).
        """
        neuf = _etat_neuf(now)
        garde = "%s.illisible-%d-%s" % (self._chemin, int(now), secrets.token_hex(4))
        try:
            tmp = ecrire_temporaire(self._dossier, _json(neuf))
            self._basculer(tmp, garde)
        except OSError:
            log.warning("pc_link : reinitialisation impossible")
            raise MagasinErreur("ecriture") from None
        self._etat, self._degrade = neuf, None
        log.warning("pc_link : etat reinitialise a la demande, ancien fichier mis de cote")
        return os.path.basename(garde) if os.path.exists(garde) else ""

    def _basculer(self, tmp: str, garde: str) -> None:
        """Ancien fichier -> `garde` (refus si elle existe), temporaire -> fichier ; retour arrière si échec."""
        deplace = False
        try:
            if os.path.exists(garde):
                raise OSError("cible existante")
            if os.path.exists(self._chemin):
                os.replace(self._chemin, garde)
                deplace = True
            os.replace(tmp, self._chemin)
        except OSError:
            _effacer(tmp)
            if deplace and not os.path.exists(self._chemin):
                os.replace(garde, self._chemin)
            raise
