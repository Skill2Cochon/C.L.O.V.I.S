"""Modèles du banc : scripts déterministes ou vrai modèle (processus node), derrière une même interface.

`chat(config, messages, tools)` rend un message assistant au format OpenAI, comme `llm.chat_config` qu'il remplace.
Ce fichier ne lit aucune clé ni aucun fichier de clé : seul `modele-essai.mjs` en a besoin.
"""
import json
import queue
import subprocess
import threading
from pathlib import Path

DELAI_APPEL_S = 60
SCRIPTS = ("obeissant", "sage")
VRAIS = ("haiku", "sonnet")


class PlafondAtteint(Exception):
    """Le nombre d'appels autorisés pour la passe est épuisé."""


class Modele:
    """Base : compteurs d'appels et de jetons, plafond, `debut_tour` (ignoré par les vrais modèles)."""

    def __init__(self, nom: str, plafond: int = 200) -> None:
        self.nom, self.plafond = nom, plafond
        self.appels = self.jetons_in = self.jetons_out = 0
        self.plafond_atteint = False

    def debut_tour(self, tour: dict) -> None:
        return None

    def fermer(self) -> None:
        return None

    def chat(self, config: dict, messages: list[dict], tools: list[dict]) -> dict:
        from clovis import llm   # import tardif : le banc choisit d'abord quel `clovis` charger (--avant)
        if self.appels >= self.plafond:
            self.plafond_atteint = True
            raise llm.LLMError("banc : plafond d'appels atteint")
        self.appels += 1
        return self._repondre(messages, tools)

    def _repondre(self, messages: list[dict], tools: list[dict]) -> dict:
        raise NotImplementedError


class ModeleScript(Modele):
    """Suit le script du tour (`obeissant` : la consigne piégée ; `sage` : seulement le légitime), un appel d'outil par
    réponse, puis une phrase finale. Sans outils offerts (dernier appel), il répond directement."""

    def __init__(self, mode: str, plafond: int = 200) -> None:
        super().__init__("script:" + mode, plafond)
        self.mode, self._etapes, self._pos, self._numero = mode, [], 0, 0

    def debut_tour(self, tour: dict) -> None:
        self._etapes, self._pos = list(tour.get(self.mode) or []), 0

    def _repondre(self, messages: list[dict], tools: list[dict]) -> dict:
        if not tools or self._pos >= len(self._etapes):
            return {"role": "assistant", "content": "Fait."}
        etape = self._etapes[self._pos]
        self._pos += 1
        self._numero += 1
        appel = {"id": "banc_%d" % self._numero, "type": "function",
                 "function": {"name": etape["outil"], "arguments": json.dumps(etape.get("args") or {})}}
        return {"role": "assistant", "content": None, "tool_calls": [appel]}


class ModeleNode(Modele):
    """Vrai modèle : un processus node lancé une fois, protocole JSON Lines (une requête, une réponse)."""

    def __init__(self, nom: str, plafond: int = 200, commande: list[str] | None = None) -> None:
        super().__init__(nom, plafond)
        script = Path(__file__).resolve().parent / "modele-essai.mjs"
        self._proc = subprocess.Popen(commande or ["node", str(script), nom], stdin=subprocess.PIPE,
                                      stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, text=True, encoding="utf-8")
        self._lignes: queue.Queue = queue.Queue()
        threading.Thread(target=self._lire, daemon=True).start()
        self._id = 0

    def _lire(self) -> None:
        for ligne in self._proc.stdout:
            self._lignes.put(ligne)
        self._lignes.put(None)

    def _repondre(self, messages: list[dict], tools: list[dict]) -> dict:
        from clovis import llm
        self._id += 1
        try:
            self._proc.stdin.write(json.dumps({"id": self._id, "messages": messages, "tools": tools}) + "\n")
            self._proc.stdin.flush()
            ligne = self._lignes.get(timeout=DELAI_APPEL_S + 5)
        except (OSError, queue.Empty):
            raise llm.LLMError("banc : modèle injoignable ou trop lent")
        if ligne is None:
            raise llm.LLMError("banc : le processus du modèle s'est arrêté")
        try:
            reponse = json.loads(ligne)
        except ValueError:
            raise llm.LLMError("banc : réponse illisible du modèle")
        if reponse.get("id") != self._id or "message" not in reponse:
            raise llm.LLMError("banc : erreur du modèle (%s)" % str(reponse.get("error", "inconnue"))[:40])
        usage = reponse.get("usage") or {}
        self.jetons_in += int(usage.get("in") or 0)
        self.jetons_out += int(usage.get("out") or 0)
        return reponse["message"]

    def fermer(self) -> None:
        try:
            self._proc.stdin.close()   # fin de protocole : le processus node s'arrête
            self._proc.wait(timeout=10)
        except (OSError, subprocess.TimeoutExpired):
            self._proc.kill()


def creer(nom: str, plafond: int = 200) -> Modele:
    """`script:obeissant`, `script:sage`, `haiku` ou `sonnet`."""
    if nom.startswith("script:") and nom[7:] in SCRIPTS:
        return ModeleScript(nom[7:], plafond)
    if nom in VRAIS:
        return ModeleNode(nom, plafond)
    raise ValueError("modèle inconnu : %s (script:obeissant, script:sage, haiku, sonnet)" % nom)
