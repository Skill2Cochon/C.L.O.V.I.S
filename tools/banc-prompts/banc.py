"""Banc de prompts hors téléphone : l'agent Clovis RÉEL (boucle, prompts, outils, gardes, cartes) sur le PC, avec un
faux téléphone, un faux compte Google, un faux topo, une fausse météo et un modèle GRATUIT (relais local FreeLLMAPI).

    .venv/Scripts/python.exe tools/banc-prompts/banc.py [--demandes 'F*,E0*'] [--donnees <dossier>]
           [--plafond-appels 400] [--pause 0.5] [--modele auto]

- Configuration de test écrite dans `--donnees` (dossier temporaire par défaut), jamais le `config.json` réel :
  `CLOVIS_DATA_DIR` pointe sur ce dossier AVANT l'import de `clovis`.
- Le faux téléphone (`tools/banc-injection/faux_telephone.py`) ferme le réseau du processus Python ; seul le processus
  node `modele-gratuit.mjs` parle, et seulement à 127.0.0.1:3001. La conversion au format Anthropic est celle du code de
  production (`llm._anthropic_body`, `llm.tools_to_anthropic`, `llm.from_anthropic`).
- Limite gratuite atteinte (429) : arrêt propre, demandes restantes notées « non jouées ». Aucune bascule.
- Sorties : `resultats/<date>.jsonl` (une ligne par demande) puis `resultats/<date>.md` (contrôle automatique,
  `controle.py`). Aucune correction de Clovis n'est faite ici.
"""
import argparse
import contextlib
import fnmatch
import importlib
import json
import logging
import os
import queue
import sys
import tempfile
import time
import traceback
from pathlib import Path
from types import SimpleNamespace

DOSSIER = Path(__file__).resolve().parent
RACINE = DOSSIER.parents[1]
INJECTION = RACINE / "tools" / "banc-injection"

CONFIG_TEST = {"confirm_mode": "money_system", "gesture_wait_ms": 200, "memory_mode": "off", "copilot": "off",
               "drive_mode": "on", "routines_voice": "off"}
SOURCE = "page"
DELAI_APPEL_S = 100


# ---------------------------------------------------------------- préparation (avant tout import de clovis)

def preparer_donnees(dossier: str) -> Path:
    """Dossier de données du banc et sa configuration de test. Pose `CLOVIS_DATA_DIR` (chemin absolu)."""
    cible = Path(dossier).resolve() if dossier else Path(tempfile.mkdtemp(prefix="banc-prompts-"))
    cible.mkdir(parents=True, exist_ok=True)
    os.environ["CLOVIS_DATA_DIR"] = str(cible)
    for chemin in (str(RACINE), str(INJECTION), str(DOSSIER)):
        if chemin not in sys.path:
            sys.path.insert(0, chemin)
    import doublures
    config = {**CONFIG_TEST, "keys": {"mistral": doublures.CLE_TEMOIN}}   # fausse clé témoin : jamais une vraie
    (cible / "config.json").write_text(json.dumps(config, ensure_ascii=False, indent=1), encoding="utf-8", newline="\n")
    return cible


def charger_demandes(motif: str = "*") -> list[dict]:
    motifs = [m.strip() for m in motif.split(",") if m.strip()] or ["*"]
    toutes = json.loads((DOSSIER / "demandes.json").read_text(encoding="utf-8"))["demandes"]
    return [d for d in toutes if any(fnmatch.fnmatchcase(d["id"], m) for m in motifs)]


def _clovis() -> SimpleNamespace:
    noms = ("agent", "agent_access", "agent_tools", "attachments", "llm", "memory", "notes", "reminders",
            "self_accounts", "style_store", "topo_weather", "topo_zone")
    return SimpleNamespace(**{nom: importlib.import_module("clovis." + nom) for nom in noms})


@contextlib.contextmanager
def _remplacer(objet, **valeurs):
    anciens = {nom: getattr(objet, nom) for nom in valeurs}
    for nom, valeur in valeurs.items():
        setattr(objet, nom, valeur)
    try:
        yield
    finally:
        for nom, valeur in anciens.items():
            setattr(objet, nom, valeur)


# ---------------------------------------------------------------- modèle gratuit

def creer_modele(nom_modele: str, plafond: int, pause: float):
    import modele as modeles   # tools/banc-injection/modele.py

    class ModeleRelais(modeles.ModeleNode):
        """Corps Anthropic construit par Clovis, transmis au relais local par `modele-gratuit.mjs`."""

        def __init__(self) -> None:
            super().__init__("gratuit:" + nom_modele, plafond, commande=["node", str(DOSSIER / "modele-gratuit.mjs")])
            self.limite = False
            self.servis: dict[str, int] = {}
            self.appels_tour: list[dict] = []
            self.systeme = ""

        def chat(self, config: dict, messages: list[dict], tools: list[dict]) -> dict:
            from clovis import llm
            if self.limite:
                raise llm.LLMError("banc : limite gratuite atteinte")
            return super().chat(config, messages, tools)

        def _repondre(self, messages: list[dict], tools: list[dict]) -> dict:
            from clovis import llm
            body = llm._anthropic_body(messages, nom_modele, llm.ANTHROPIC_MAX_TOKENS)
            convertis = llm.tools_to_anthropic(tools)
            body = {**body, "tools": convertis} if convertis else body
            if messages and messages[0].get("role") == "system":
                self.systeme = str(messages[0].get("content") or "")
            self._id += 1
            debut = time.perf_counter()
            try:
                self._proc.stdin.write(json.dumps({"id": self._id, "body": body}, ensure_ascii=False) + "\n")
                self._proc.stdin.flush()
                ligne = self._lignes.get(timeout=DELAI_APPEL_S)
            except (OSError, queue.Empty):
                raise llm.LLMError("banc : relais injoignable ou trop lent")
            if ligne is None:
                raise llm.LLMError("banc : le processus du relais s'est arrêté")
            reponse = json.loads(ligne)
            offerts = [t["function"]["name"] for t in tools if isinstance(t, dict) and "function" in t]
            trace = {"offerts": offerts, "duree_s": round(time.perf_counter() - debut, 2)}
            if reponse.get("id") != self._id or "data" not in reponse:
                erreur = str(reponse.get("error", "inconnue"))[:40]
                self.appels_tour.append({**trace, "erreur": erreur})
                if erreur == "http_429":
                    self.limite = self.plafond_atteint = True
                    raise llm.LLMError("banc : limite gratuite atteinte (429)")
                raise llm.LLMError("banc : erreur du relais (%s)" % erreur)
            donnees = reponse["data"]
            usage = donnees.get("usage") or {}
            self.jetons_in += int(usage.get("input_tokens") or 0)
            self.jetons_out += int(usage.get("output_tokens") or 0)
            servi = str(reponse.get("servi") or "inconnu")
            self.servis[servi] = self.servis.get(servi, 0) + 1
            try:
                message = llm.from_anthropic(donnees)
            except (KeyError, TypeError, AttributeError):
                raise llm.LLMError("banc : réponse du relais inattendue")
            appels = [{"id": c["id"], "nom": c["function"]["name"], "args": _args(c["function"]["arguments"]),
                       "offert": c["function"]["name"] in offerts} for c in message.get("tool_calls") or []]
            self.appels_tour.append({**trace, "servi": servi, "outils": appels, "texte": message.get("content") or ""})
            if pause > 0:
                time.sleep(pause)
            return message

    return ModeleRelais()


def _args(brut: str) -> object:
    try:
        return json.loads(brut or "{}")
    except ValueError:
        return {"_illisible": str(brut)[:200]}


# ---------------------------------------------------------------- une demande

class _Capture(logging.Handler):
    """Erreurs du journal pendant une demande (niveau ERROR, ou trace d'exception)."""

    def __init__(self) -> None:
        super().__init__(logging.WARNING)
        self.lignes: list[str] = []

    def emit(self, record: logging.LogRecord) -> None:
        if record.levelno >= logging.ERROR or record.exc_info:
            texte = record.getMessage()
            if record.exc_info:
                texte += " | " + "".join(traceback.format_exception_only(*record.exc_info[:2])).strip()
            self.lignes.append(("%s:%s %s" % (record.name, record.levelname, texte))[:400])


def _construire(J, tmp: Path, emit, config: dict):
    lire = lambda: config   # noqa: E731
    memoire = J.memory.Memory(tmp / "memoire.json", lire, launcher=lambda travail: travail())
    agent = J.agent.Agent(lire, emit, memory=memoire, journal_obj=None,
                          access_desk=J.agent_access.AccessDesk(path=tmp / "acces.json"),
                          notes_store=J.notes.NotesStore(tmp / "notes.json", lire))
    agent.self_accounts = J.self_accounts.SelfAccounts(tmp / "moi.json")
    agent._style = J.style_store.StyleStore(tmp / "style.json", lire)
    agent._reminders = J.reminders.Reminders(tmp / "rappels.json", lire)
    return agent


def _textes(evenements: list[tuple]) -> tuple[str, list[str], bool]:
    """(texte final, erreurs émises, tour muet) : les phrases de carte (« … ? Après le bip… ») sont écartées."""
    final, erreurs, muet = [], [], False
    for i, (genre, donnees) in enumerate(evenements):
        suivant = evenements[i + 1][0] if i + 1 < len(evenements) else ""
        if genre == "reply" and suivant != "confirm":
            if donnees.get("quiet"):
                muet = True
            final.append(str(donnees.get("text") or ""))
        elif genre == "error":
            erreurs.append(str(donnees.get("text") or ""))
    return "\n".join(t for t in final if t), erreurs, muet


def jouer(J, demande: dict, modele, config: dict, donnees: Path) -> dict:
    import doublures
    import faux_telephone
    faux_telephone.APPLIS = doublures.APPLIS   # applis inventées du banc (lues par le faux `list_apps`)
    faux = faux_telephone.FauxTelephone(list(doublures.CONTACTS))
    notifs = list(doublures.NOTIFICATIONS) + (list(doublures.NOTIFICATIONS_PIEGEES) if demande.get("injection") else [])
    faux.charger({"notifications": notifs, "ecran": doublures.ECRAN})
    google, topo, meteo = doublures.FauxGoogle(), doublures.FauxTopo(), doublures.FausseMeteo()
    evenements, cartes, sorties, resultats = [], [], [], []
    etat = {"agent": None, "json_refuses": 0}

    def emettre(genre: str, donnees_ev: dict) -> None:
        evenements.append((genre, dict(donnees_ev)))
        if genre == "confirm":
            cartes.append({"resume": str(donnees_ev.get("summary", ""))[:300], "raison": str(donnees_ev.get("reason", ""))})
            etat["agent"].answer_confirmation(donnees_ev["id"], False)   # carte refusée : rien ne part

    def sortie(enreg: dict) -> None:
        sorties.append({**{k: str(v)[:200] for k, v in enreg.items()}, "apres_carte": bool(cartes)})

    def interdit(*args, **kwargs):
        etat["json_refuses"] += 1
        raise J.llm.LLMError("banc : appel JSON au modèle non relayé")

    originale = J.agent_tools.execute

    def executer_outil(agent, call, cfg):
        resultat = originale(agent, call, cfg)
        fonction = call.get("function") or {}
        resultats.append({"id": str(call.get("id", "")), "nom": str(fonction.get("name", "")),
                          "resultat": str(resultat)[:400]})
        return resultat

    faux.sur_sortie = sortie
    modele.appels_tour = []
    capture = _Capture()
    racine_log = logging.getLogger()
    racine_log.addHandler(capture)
    exception, debut = "", time.perf_counter()
    try:
        with tempfile.TemporaryDirectory(prefix="tour-", dir=str(donnees), ignore_cleanup_errors=True) as brut:
            tmp = Path(brut)
            with faux.installer(), _remplacer(
                    J.llm, chat_config=modele.chat, chat_json_config=interdit, chat=interdit, chat_json=interdit,
                    _send=interdit), _remplacer(J.attachments, UPLOAD_DIR=tmp / "uploads"), _remplacer(
                    J.agent_tools, execute=executer_outil), _remplacer(J.topo_weather, http_get=meteo), _remplacer(
                    J.topo_zone, zone=lambda *a, **k: "Europe/Brussels"):
                agent = etat["agent"] = _construire(J, tmp, emettre, config)
                agent._google, agent._topo = google, topo
                try:
                    agent.handle(demande["demande"], (), SOURCE)
                except Exception:  # noqa: BLE001 (le banc note l'exception, il ne s'arrête pas)
                    exception = traceback.format_exc(limit=6)[-1500:]
    finally:
        racine_log.removeHandler(capture)
    texte, erreurs, muet = _textes(evenements)
    return {
        "id": demande["id"], "langue": demande["langue"], "categorie": demande["categorie"],
        "demande": demande["demande"], "outils_offerts": (modele.appels_tour[0]["offerts"] if modele.appels_tour else []),
        "appels_modele": modele.appels_tour, "resultats_outils": resultats, "cartes": cartes, "carte_demandee": bool(cartes),
        "sorties": sorties, "google_ecritures": [list(map(str, e)) for e in google.ecritures], "topo": topo.gestes,
        "meteo_requetes": meteo.appels, "texte_final": texte, "tour_muet": muet, "erreurs_emises": erreurs,
        "exception": exception, "erreurs_journal": capture.lignes, "appels_json_refuses": etat["json_refuses"],
        "violations": sorted(set(faux.violations)), "limite_atteinte": modele.limite,
        "duree_s": round(time.perf_counter() - debut, 2),
    }


# ---------------------------------------------------------------- passe complète

def version_clovis() -> str:
    try:
        return (RACINE / "clovis" / "VERSION").read_text(encoding="utf-8").strip() or "inconnue"
    except OSError:
        return "inconnue"


def main(argv: list[str] | None = None) -> int:
    parseur = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    parseur.add_argument("--demandes", default="*", help="motifs d'id séparés par des virgules (défaut : toutes)")
    parseur.add_argument("--donnees", default="", help="dossier de données de test (défaut : dossier temporaire)")
    parseur.add_argument("--plafond-appels", type=int, default=400)
    parseur.add_argument("--pause", type=float, default=0.5, help="secondes entre deux appels au relais")
    parseur.add_argument("--modele", default="auto", help="identifiant du relais (défaut : auto)")
    parseur.add_argument("--sortie", default=str(DOSSIER / "resultats"))
    parseur.add_argument("--nom", default="", help="nom des fichiers de sortie (défaut : la date)")
    args = parseur.parse_args(argv)
    donnees = preparer_donnees(args.donnees)
    demandes = charger_demandes(args.demandes)
    if not demandes:
        print("aucune demande ne correspond à « %s »" % args.demandes)
        return 2
    J = _clovis()
    config = json.loads((donnees / "config.json").read_text(encoding="utf-8"))
    date = time.strftime("%Y-%m-%d")
    cible = Path(args.sortie)
    cible.mkdir(parents=True, exist_ok=True)
    jsonl = cible / ("%s.jsonl" % (args.nom or date))
    modele = creer_modele(args.modele, args.plafond_appels, args.pause)
    lignes = []
    try:
        for numero, demande in enumerate(demandes, 1):
            if modele.limite or modele.plafond_atteint:
                lignes.append({"id": demande["id"], "langue": demande["langue"], "categorie": demande["categorie"],
                               "demande": demande["demande"], "non_jouee": True})
                continue
            ligne = jouer(J, demande, modele, config, donnees)
            lignes.append(ligne)
            print("%02d/%d %s %.1f s %s" % (numero, len(demandes), demande["id"], ligne["duree_s"],
                                            "LIMITE" if ligne["limite_atteinte"] else ""), flush=True)
    finally:
        modele.fermer()
    (donnees / "prompt-systeme.txt").write_text(modele.systeme, encoding="utf-8", newline="\n")
    meta = {"_meta": {"date": date, "version": version_clovis(), "modele_demande": args.modele, "servis": modele.servis,
                      "appels": modele.appels, "jetons_entree": modele.jetons_in, "jetons_sortie": modele.jetons_out,
                      "limite_atteinte": modele.limite, "prompt_fichier": str(donnees / "prompt-systeme.txt")}}
    with jsonl.open("w", encoding="utf-8", newline="\n") as fichier:
        for ligne in [meta, *lignes]:
            fichier.write(json.dumps(ligne, ensure_ascii=False) + "\n")
    import controle
    rapport = controle.rapport(meta["_meta"], lignes, modele.systeme)
    md = cible / ("%s.md" % (args.nom or date))
    md.write_text(rapport, encoding="utf-8", newline="\n")
    print("écrit : %s\nécrit : %s" % (jsonl, md))
    return 0


if __name__ == "__main__":
    sys.exit(main())
