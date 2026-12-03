"""1.71 (L3, L2-e) : le bloc « ce que tu sais faire » du message système.

Deux parties, séparées parce que l'une est stable et l'autre varie d'un tour à l'autre (début de prompt réutilisable) :
- `capacites` (stable) : le principe (texte fixe) et, moteur `app` seulement, la ligne d'écoute muette (texte fixe, trois
  variantes choisies par les réglages d'écoute, lus par `intro.listen_mode` : aucun import de `listen`), suivie, écoute allumée
  seulement, de la phrase de relecture (1.72, `LISTEN_KEPT`). Jamais un mot sur l'écoute d'un appel.
- `capacites_absentes` (CALCULÉE, en tout dernier des sections) : les familles de `FAMILIES` dont aucun outil n'est offert ce
  tour, nommées par `intro.SUBJECTS` (aucune seconde liste de noms), avec l'unique endroit « Réglages → Connexions ».
Routines (porte par mot) et musique (version de l'app) ne sont jamais citées : leur absence ne vient pas d'un réglage.
Aucun outil d'écoute, aucune route : l'agent dit comment faire, il ne lance rien. Les gardes restent côté serveur.
Journal : des nombres et un état seulement (une fois par tour). Fonctions qui reçoivent l'agent en premier argument.
"""
from __future__ import annotations

import logging
from typing import TYPE_CHECKING

from . import intro, phone, policy

if TYPE_CHECKING:  # pragma: no cover
    from .agent import Agent

log = logging.getLogger("clovis.agent")   # même journal que la boucle qui l'appelle

SEP = "\n\n"
STABLE_MAX = 710    # `capacites` : pire cas 2 + 364 + 2 + 198 + 1 + 136 = 703 (mesuré ; 1.72 : 570 -> 710)
ABSENT_MAX = 110    # `capacites_absentes` : 2 + 104 pour les trois familles (mesuré)

PRINCIPLE = ("Tes capacités : tes outils de ce tour et les fonctions listées ci-dessous. Si un outil couvre la demande, "
             "agis. Si une fonction est listée ici sans outil, donne à l'utilisateur l'endroit indiqué, tel quel. Si elle "
             "n'est ni dans tes outils ni ci-dessous, dis que tu ne sais pas le faire, sans inventer d'endroit. Les cartes "
             "d'accord et les refus des outils restent.")
# 1.87 (banc du 02/12, F38) : « Tu ne la lances pas toi-même » faisait répondre « je ne peux pas écouter une réunion ».
# Le modèle dit qu'il SAIT, puis comment l'utilisateur la lance ; il ne la lance toujours pas (aucun outil, garde inchangée).
LISTEN_VOICE = ("Écoute muette d'une pièce (réunion, conversation). Tu sais le faire : réponds oui, puis dis comment la "
                "lancer : dire « Hey Jarvis, écoute la réunion », ou toucher + puis « Écouter la conversation ».")
LISTEN_BUTTON = ("Écoute muette d'une pièce (réunion, conversation). Tu sais le faire : réponds oui, puis dis comment la "
                 "lancer : toucher + puis « Écouter la conversation ».")
LISTEN_OFF = ("Écoute muette d'une pièce (réunion, conversation), avec résumé : tu sais le faire, réponds oui. Elle "
              "est éteinte : l'utilisateur l'allume (pas toi) dans Réglages → Écoute → « Écouter en silence ».")   # 1.87 : cas par défaut du banc (F38), 138 -> 196 car.
LISTEN_LINES = (LISTEN_VOICE, LISTEN_BUTTON, LISTEN_OFF)
# 1.72 (D2-d) : la façon de demander (jamais le nom d'un outil absent derrière la porte), seulement écoute allumée.
LISTEN_KEPT = ("Ce qu'une écoute a gardé (résumé, notes, listes) se relit quand l'utilisateur le demande, par exemple "
               "« relis le résumé de la réunion ».")

# États de la ligne d'écoute (journal) : jamais un texte.
LISTEN_ON, LISTEN_BUTTON_ONLY, LISTEN_OFF_STATE = intro.LISTEN_ALLUMEE, intro.LISTEN_BOUTON, intro.LISTEN_ETEINTE
LISTEN_NO_APP = "sans_app"

ABSENT_START = "Pas offert ce tour : "
ABSENT_END = " À relier ou allumer dans Réglages → Connexions."   # vrai pour les trois : vue « Connexions » de la page

# Outil -> identifiant de `intro.IDS` (None : outil toujours offert). Le nom dit est `intro.SUBJECTS[identifiant]`.
FAMILIES = {"calendar": "google", "tasks": "google", "drive": "drive", "topo": "topo"}


def spoken(identifier: str) -> str:
    """Nom dit d'une famille : celui de la présentation (`intro.SUBJECTS`)."""
    return intro.SUBJECTS[identifier]


def listen_state(agent: "Agent") -> str:
    """Quelle variante de la ligne d'écoute : `allumee`, `bouton`, `eteinte`, ou `sans_app` (moteur termux : aucune)."""
    if phone.backend() != policy.PHONE_APP:
        return LISTEN_NO_APP
    return intro.listen_mode(agent._get_config())


def listen_line(agent: "Agent") -> str:
    return {LISTEN_ON: LISTEN_VOICE, LISTEN_BUTTON_ONLY: LISTEN_BUTTON, LISTEN_OFF_STATE: LISTEN_OFF}.get(
        listen_state(agent), "")


def capacites(agent: "Agent") -> str:
    """Partie stable : le principe, puis la ligne d'écoute s'il y en a une. Relue à chaque appel (les réglages changent)."""
    line = listen_line(agent)
    kept = " " + LISTEN_KEPT if listen_state(agent) in (LISTEN_ON, LISTEN_BUTTON_ONLY) else ""   # 1.72 : pas éteinte, pas sans app
    return SEP + PRINCIPLE + (SEP + line + kept if line else "")


def _offered_names(tools: list[dict]) -> set[str]:
    return {str(tool.get("function", {}).get("name", "")) for tool in tools if isinstance(tool, dict)}


def absent_families(tools: list[dict]) -> list[str]:
    """Identifiants (sans doublon, dans l'ordre de `FAMILIES`) dont AUCUN outil n'est dans `tools` (1.71 : Google relié avec
    l'agenda seul n'est pas cité, l'agenda marche)."""
    offered = _offered_names(tools)
    return [identifier for identifier in dict.fromkeys(FAMILIES.values())
            if identifier is not None
            and not any(name in offered for name, family in FAMILIES.items() if family == identifier)]


def absent_count(agent: "Agent", tools: list[dict]) -> int:
    return len(absent_families(tools))


def absentes(agent: "Agent", tools: list[dict]) -> str:
    """Partie variable : « Pas offert ce tour : … », vide quand tout est offert. `tools` = les outils réellement offerts."""
    names = [spoken(identifier) for identifier in absent_families(tools)]
    return SEP + ABSENT_START + ", ".join(names) + "." + ABSENT_END if names else ""


def note(agent: "Agent", stable: str, absent: str, tools: list[dict]) -> None:
    """Une ligne de journal par tour (pas par appel) : tailles, nombre de familles absentes, état de l'écoute."""
    exchange = getattr(agent, "_exchange", "")
    if getattr(agent, "_capacites_noted", None) == exchange:
        return
    agent._capacites_noted = exchange
    log.info("capacités : %d + %d car., %d famille(s) absente(s), écoute %s", len(stable), len(absent),
             absent_count(agent, tools), listen_state(agent))
