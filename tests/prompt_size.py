"""I10 (verdict du jury du 16/11, lot 2) : MESURE du prompt envoyé au modèle. Rien n'est coupé ni déplacé.

Construit le prompt réel (`agent_loop.ask_model`, faux modèle, faux téléphone, faux pont des accès, horloge fixe) dans des
cas types, puis le découpe en parties nommées et donne la taille de chacune en caractères :
consignes fixes, heure et date, consigne des accès, ligne d'état datée, reprise proposée, consigne d'estimation,
consigne des notes, consigne du style (1.35), consigne du topo (« topo », 1.58), bloc « ce que tu sais faire » (« capacites », 1.71 : principe et ligne d'écoute, texte fixe),
ligne des dossiers du copilote en attente (« dossiers »), dossier copilote, bloc mémoire, historique (JSON de chaque message), déclaration des outils
(JSON) en parties : l'outil notes (« outil_notes »), l'outil style (« outil_style », 1.35), l'outil routine (« outil_routine »,
1.58), l'outil topo (« outil_topo », 1.58) et tous les autres (« outils »).
Tout morceau du message système qui n'est rattaché à aucune partie connue tombe dans « inconnu » : le test exige 0.
L'agent est construit comme `server.build_agent` : avec un magasin de notes et un magasin de style (fichiers dans un
dossier temporaire, jamais écrits par les cas types, effacés à la fin).

Aucun accès réseau ni téléphone. Textes et noms inventés.
Rapport lisible : `.venv/Scripts/python.exe -m tests.prompt_size` (nombres et noms de parties seulement).
"""
from __future__ import annotations

import copy
import json
import tempfile
import time
import types
from dataclasses import dataclass, field
from pathlib import Path

import pytest

from clovis import (agent_access, agent_budget, agent_calendar, agent_capacites, agent_connector, agent_drive, agent_kept, agent_media, agent_notifs,
                    agent_pending, agent_routines, agent_style, agent_tasks, agent_topo, agent_weather, agent_web, llm, memory, notes, notif_ledger, phone, policy, routines, style,
                    style_store)
from clovis import agent as agent_module
from tests.test_access import Bridge, Mono, Phone, tool_call

FAKE_KEY = "sk-essai-invente-zz"
# Lundi 16/11/2026, 9 h 41 min 30 s, heure locale du PC (aucune valeur réelle).
START = time.mktime((2026, 11, 16, 9, 41, 30, 0, 0, -1))
STEP_S = 2.0        # entre deux appels au modèle d'un même tour
TURN_GAP_S = 75.0   # entre deux tours : l'heure affichée change de minute

PARTS = ("consignes", "heure", "acces_consigne", "acces_etat", "acces_reprise", "estimation", "notes", "style", "topo",
         "capacites", "dossiers", "connecteur", "capacites_absentes", "copilote", "inconnu", "memoire", "historique")
TOOLS_PART = "outils"
NOTES_TOOL_PART = "outil_notes"
STYLE_TOOL_PART = "outil_style"
NOTIFS_TOOL_PART = "outil_notifs"   # 1.48 : registre des notifications, offert par défaut (copilote on)
MEDIA_TOOL_PART = "outil_media"     # 1.52 : `media` et `place`, offerts seulement si le hello de l'app annonce leurs routes
DRIVE_TOOL_PART = "outil_drive"     # 1.54 : `drive`, offert seulement avec drive_mode on et la portée Drive accordée
ROUTINE_TOOL_PART = "outil_routine"  # 1.58 : `routine`, offert seulement avec routines_voice on ET un mot « routine » dans la demande
TOPO_TOOL_PART = "outil_topo"        # 1.58 : `topo`, offert seulement quand le topo est actif (réglage allumé, Drive relié)
AGENDA_TOOL_PART = "outil_agenda"    # 1.62 : `calendar`, offert avec un compte Google relié et la portée `calendar`
TASKS_TOOL_PART = "outil_taches"     # 1.62 : `tasks`, offert avec la portée `tasks`
KEPT_TOOL_PART = "outil_ecoute"      # 1.72 : `listen_kept`, offert avec un lecteur ET les deux mots (sujet, relecture) dans la demande
WEATHER_TOOL_PART = "outil_meteo"    # 1.86 : `weather`, offert à chaque tour (premier des outils ajoutés)
WEB_TOOL_PART = "outil_web"          # 1.90 : `web_search`, offert à chaque tour (juste après `weather`)
TOOL_PARTS = (TOOLS_PART, NOTES_TOOL_PART, STYLE_TOOL_PART, NOTIFS_TOOL_PART, MEDIA_TOOL_PART, DRIVE_TOOL_PART,
              ROUTINE_TOOL_PART, TOPO_TOOL_PART, AGENDA_TOOL_PART, TASKS_TOOL_PART, KEPT_TOOL_PART, WEATHER_TOOL_PART,
              WEB_TOOL_PART)
MEDIA_ROUTES = frozenset({"/v1/media", "/v1/media/search", "/v1/clock", "/v1/maps"})   # hello d'une app 1.52
SEP = "\n\n"


# ---------------------------------------------------------------- découpe

@dataclass(frozen=True)
class Measure:
    """Un appel au modèle : parties dans l'ordre d'envoi (nom, texte), puis la déclaration des outils (entière, sans
    l'outil style, et sans les outils notes et style : les différences sont les parts de l'outil style et de l'outil
    notes, séparateur compris)."""

    parts: tuple[tuple[str, str], ...]
    tools_text: str
    history_count: int
    other_tools_text: str = ""
    tool_names: tuple[str, ...] = ()
    no_style_tools_text: str = ""     # sans l'outil style ni l'outil notifications
    no_notifs_tools_text: str = ""    # sans l'outil notifications ni les outils média et lieu
    no_media_tools_text: str = ""     # sans les outils média et lieu (1.52), ni drive, ni routine
    no_drive_tools_text: str = ""     # sans l'outil drive (1.54) ni l'outil routine
    no_routine_tools_text: str = ""   # sans l'outil routine ni l'outil topo (1.58)
    no_topo_tools_text: str = ""      # sans l'outil topo ni `calendar` ni `tasks` : chaîne des différences
    no_agenda_tools_text: str = ""    # sans `calendar` ni `tasks` (1.62) ; `no_tasks_tools_text` : sans `tasks` seulement
    no_tasks_tools_text: str = ""
    core_tools_text: str = ""         # 1.72 : sans `listen_kept` (rangé dans sa propre partie, après toutes les autres)
    no_weather_tools_text: str = ""   # 1.86 : sans `weather` ni `web_search`
    no_web_tools_text: str = ""       # 1.90 : sans `web_search` seulement (sa propre partie)

    def sizes(self) -> dict[str, int]:
        sizes = {name: 0 for name in PARTS}
        core = self.core_tools_text or self.tools_text
        for name, text in self.parts:
            sizes[name] += len(text)
        no_web = self.no_web_tools_text or self.tools_text
        return {**sizes, TOOLS_PART: len(self.other_tools_text),
                NOTES_TOOL_PART: len(self.no_style_tools_text) - len(self.other_tools_text),
                STYLE_TOOL_PART: len(self.no_notifs_tools_text) - len(self.no_style_tools_text),
                NOTIFS_TOOL_PART: len(self.no_media_tools_text) - len(self.no_notifs_tools_text),
                MEDIA_TOOL_PART: len(self.no_drive_tools_text or core) - len(self.no_media_tools_text),
                DRIVE_TOOL_PART: len(self.no_routine_tools_text or core) - len(self.no_drive_tools_text or core),
                ROUTINE_TOOL_PART: len(self.no_topo_tools_text or core) - len(self.no_routine_tools_text or core),
                TOPO_TOOL_PART: len(self.no_agenda_tools_text or core) - len(self.no_topo_tools_text or core),
                AGENDA_TOOL_PART: len(self.no_tasks_tools_text or core) - len(self.no_agenda_tools_text or core),
                TASKS_TOOL_PART: len(core) - len(self.no_tasks_tools_text or core),
                KEPT_TOOL_PART: len(self.no_weather_tools_text or no_web) - len(core),
                WEATHER_TOOL_PART: len(no_web) - len(self.no_weather_tools_text or no_web),
                WEB_TOOL_PART: len(self.tools_text) - len(no_web)}

    def text_of(self, name: str) -> str:
        return "".join(text for part, text in self.parts if part == name)

    def offset_of(self, name: str) -> int:
        """Position (caractères depuis le début des messages) du premier morceau de cette partie ; -1 si absente."""
        offset = 0
        for part, text in self.parts:
            if part == name and text:
                return offset
            offset += len(text)
        return -1

    def total(self) -> int:
        return sum(len(text) for _, text in self.parts) + len(self.tools_text)


def _take(rest: str, head: str) -> tuple[str, str] | None:
    return (head, rest[len(head):]) if rest.startswith(head) else None


def split_system(system: str, config: dict) -> list[tuple[str, str]]:
    """Découpe le message système dans l'ordre où `agent_loop.ask_model` l'assemble. Chaque séparateur compte avec la
    partie qu'il précède ; ce qui n'est pas reconnu va dans « inconnu » (la somme vaut toujours len(system))."""
    parts: list[tuple[str, str]] = []
    fixed = agent_module.system_prompt(config)
    if not system.startswith(fixed):
        return [("inconnu", system)]
    parts.append(("consignes", fixed))
    rest = system[len(fixed):]
    if rest.startswith(SEP + "Repères actuels"):
        end = rest.find(SEP, len(SEP))
        end = len(rest) if end < 0 else end
        parts.append(("heure", rest[:end]))
        rest = rest[end:]
    taken = _take(rest, SEP + agent_access.SECTION)
    if taken:
        parts.append(("acces_consigne", taken[0]))
        rest = taken[1]
        while rest.startswith("\n") and not rest.startswith(SEP):
            end = rest.find("\n", 1)
            end = len(rest) if end < 0 else end
            line = rest[:end]
            parts.append(("acces_etat" if line.startswith("\nÉtat des accès") else "acces_reprise", line))
            rest = rest[end:]
    for name, section in (("estimation", agent_budget.SECTION), ("notes", notes.SECTION),
                          ("style", agent_style.SECTION), ("topo", agent_topo.SECTION)):
        taken = _take(rest, SEP + section)
        if taken:
            parts.append((name, taken[0]))
            rest = taken[1]
    if rest.startswith(SEP + agent_capacites.PRINCIPLE):   # 1.71 : principe puis, selon le moteur, une ligne d'écoute
        end = len(SEP + agent_capacites.PRINCIPLE)
        for line in agent_capacites.LISTEN_LINES:
            if rest.startswith(SEP + line, end):
                end += len(SEP + line)
                if rest.startswith(" " + agent_capacites.LISTEN_KEPT, end):   # 1.72 : la phrase de relecture, après la ligne d'écoute
                    end += len(" " + agent_capacites.LISTEN_KEPT)
                break
        parts.append(("capacites", rest[:end]))
        rest = rest[end:]
    # ligne des dossiers en attente (S1, partie A) ou, 17/11, ligne d'appel récent du copilote : variable
    if rest.startswith(SEP + agent_pending.LINE_START) or rest.startswith(SEP + agent_pending.CALL_START):
        end = rest.find(SEP, len(SEP))
        end = len(rest) if end < 0 else end
        parts.append(("dossiers", rest[:end]))
        rest = rest[end:]
    if rest.startswith(SEP + agent_connector.LINE_START):   # 1.62 : ligne agenda (connecteur ou écran), en dernier
        end = rest.find(SEP, len(SEP))
        end = len(rest) if end < 0 else end
        parts.append(("connecteur", rest[:end]))
        rest = rest[end:]
    if rest.startswith(SEP + agent_capacites.ABSENT_START):   # 1.71 : ligne des absents, en tout dernier (varie par tour)
        end = rest.find(SEP, len(SEP))
        end = len(rest) if end < 0 else end
        parts.append(("capacites_absentes", rest[:end]))
        rest = rest[end:]
    taken = _take(rest, SEP + agent_module.BRIEFING_SECTION)
    if taken:
        parts.append(("copilote", taken[0]))
        rest = taken[1]
    if rest:
        parts.append(("inconnu", rest))
    return parts


def message_text(message: dict) -> str:
    return json.dumps(message, ensure_ascii=False, sort_keys=True)


def measure(messages: list[dict], tools: list[dict], config: dict) -> Measure:
    parts = split_system(messages[0]["content"], config) if messages and messages[0].get("role") == "system" else []
    rest = messages[1:] if parts else messages
    # bloc mémoire : message `system` avant la 1.73, `user` depuis (cahier sécurité, § 5)
    if rest and rest[0].get("role") in ("system", "user") and str(rest[0].get("content", "")).startswith("<<<MEMOIRE-"):
        parts.append(("memoire", rest[0]["content"]))
        rest = rest[1:]
    parts.extend(("historique", message_text(m)) for m in rest)
    names = tuple(str(t.get("function", {}).get("name", "")) for t in tools)
    every_tool, every_name = tools, names   # 1.72 : `listen_kept` a sa propre partie, retirée des chaînes ci-dessous
    own = (agent_kept.TOOL_NAME, agent_weather.TOOL_NAME, agent_web.TOOL_NAME)   # 1.86 `weather`, 1.90 `web_search`
    no_web = [t for t, name in zip(every_tool, every_name) if name != agent_web.TOOL_NAME]
    no_weather = [t for t, name in zip(every_tool, every_name) if name not in (agent_weather.TOOL_NAME, agent_web.TOOL_NAME)]
    tools = [t for t, name in zip(every_tool, every_name) if name not in own]
    names = tuple(name for name in every_name if name not in own)
    media = agent_media.TOOL_NAMES
    drive, routine, topo = agent_drive.TOOL_NAME, agent_routines.TOOL_NAME, agent_topo.TOOL_NAME
    agenda, taches = agent_calendar.TOOL_NAME, agent_tasks.TOOL_NAME
    late = (agenda, taches)   # 1.62 : toujours retirés des listes de la chaîne, rajoutés en fin
    others = [t for t, name in zip(tools, names)
              if name not in (notes.TOOL_NAME, agent_style.TOOL_NAME, agent_notifs.TOOL_NAME, drive, routine, topo, *media, *late)]
    no_style = [t for t, name in zip(tools, names)
                if name not in (agent_style.TOOL_NAME, agent_notifs.TOOL_NAME, drive, routine, topo, *media, *late)]
    no_notifs = [t for t, name in zip(tools, names)
                 if name not in (agent_notifs.TOOL_NAME, drive, routine, topo, *media, *late)]
    no_media = [t for t, name in zip(tools, names) if name not in (drive, routine, topo, *media, *late)]
    no_drive = [t for t, name in zip(tools, names) if name not in (drive, routine, topo, *late)]
    no_routine = [t for t, name in zip(tools, names) if name not in (routine, topo, *late)]
    no_topo = [t for t, name in zip(tools, names) if name not in (topo, *late)]
    no_agenda = [t for t, name in zip(tools, names) if name not in late]
    no_tasks = [t for t, name in zip(tools, names) if name != taches]
    return Measure(tuple(parts), json.dumps(every_tool, ensure_ascii=False, sort_keys=True), len(rest),
                   json.dumps(others, ensure_ascii=False, sort_keys=True), every_name,
                   json.dumps(no_style, ensure_ascii=False, sort_keys=True),
                   json.dumps(no_notifs, ensure_ascii=False, sort_keys=True),
                   json.dumps(no_media, ensure_ascii=False, sort_keys=True),
                   json.dumps(no_drive, ensure_ascii=False, sort_keys=True),
                   json.dumps(no_routine, ensure_ascii=False, sort_keys=True),
                   json.dumps(no_topo, ensure_ascii=False, sort_keys=True),
                   json.dumps(no_agenda, ensure_ascii=False, sort_keys=True),
                   json.dumps(no_tasks, ensure_ascii=False, sort_keys=True),
                   json.dumps(tools, ensure_ascii=False, sort_keys=True),
                   json.dumps(no_weather, ensure_ascii=False, sort_keys=True),
                   json.dumps(no_web, ensure_ascii=False, sort_keys=True))


def first_change(before: Measure, after: Measure) -> tuple[int, str]:
    """Longueur du début commun des messages (caractères) et partie où il s'arrête ; (-1, "") si identiques."""
    a = "".join(text for _, text in before.parts)
    b = "".join(text for _, text in after.parts)
    common = next((i for i, (x, y) in enumerate(zip(a, b)) if x != y), min(len(a), len(b)))
    if common == len(a) == len(b):
        return -1, ""
    offset = 0
    for name, text in after.parts:
        if common < offset + len(text):
            return common, name
        offset += len(text)
    return common, "fin"


def changed_parts(before: Measure, after: Measure) -> list[str]:
    return [name for name in PARTS if name != "historique" and before.text_of(name) != after.text_of(name)]


# ---------------------------------------------------------------- cas types

class Clock:
    def __init__(self, now: float = START):
        self.now = now

    def __call__(self) -> float:
        return self.now


def _screen(count: int = 25) -> phone.Screen:
    elements = tuple(phone.Element(index=i + 1, label="Élément inventé %d" % (i + 1), kind="TextView",
                                   center=(100, 80 * (i + 1))) for i in range(count))
    return phone.Screen(package="org.exemple.notes", activity="Main", elements=elements, width=1280, height=2856)


def _full_topics(now: float) -> tuple[dict, ...]:
    """8 sujets ouverts (avec une question en attente) et 10 réglés récents : le bloc mémoire touche son plafond."""
    opened = [{"id": "s%d" % i, "opened": now - 3600, "updated": now - 600 - i * 60, "status": memory.WAITING,
               "title": "Sujet ouvert inventé numéro %d" % i, "summary": "", "turns": [], "turn_ids": [],
               "last_question": "Question inventée assez longue pour remplir la ligne, numéro %d ?" % i}
              for i in range(1, 9)]
    closed = [{"id": "s%d" % (100 + i), "opened": now - 7200, "updated": now - 1800 - i * 60, "status": memory.DONE,
               "title": "Sujet réglé inventé %d" % i, "summary": "Résumé inventé d'un sujet réglé, une phrase de "
               "longueur ordinaire pour mesurer le bloc, numéro %d." % i, "turns": [], "turn_ids": [],
               "last_question": ""} for i in range(1, 11)]
    return tuple(memory._normalized_topic(t) for t in [*opened, *closed])


def _full_history(messages: int = 40) -> list[dict]:
    """Tours passés inventés (une demande, une réponse) : `messages` messages au total."""
    history = []
    for i in range(messages // 2):
        turn = "ancien-%d" % i
        history.append({"role": "user", "content": "Demande inventée numéro %d, de longueur ordinaire." % i,
                        "_turn": turn})
        history.append({"role": "assistant", "content": "Réponse inventée numéro %d, une ou deux phrases courtes "
                        "comme à l'oral." % i, "_turn": turn})
    return history


@dataclass(frozen=True)
class Case:
    name: str
    requests: tuple[str, ...] = ("quelle heure est-il",)
    replies: tuple[dict, ...] = ()        # réponses du faux modèle, dans l'ordre ; ensuite « Terminé. »
    action_mode: str = policy.ACTION_AUTO
    missing: tuple[str, ...] = ()
    memory_mode: str = "on"
    notes_mode: str = "on"                # défaut du serveur
    style_mode: str = "exemples"          # défaut du serveur (1.35)
    memory_full: bool = False
    history_full: bool = False
    past_messages: int = 40               # messages passés inventés quand `history_full` est vrai
    backend: str = policy.PHONE_APP
    drive: bool = False                   # 1.54 : un compte Google relié avec la portée Drive (`drive_mode` éteint par défaut : le cas l'allume)
    # (dossiers du copilote prêts, âge du plus ancien en s[, âge du plus récent en s]) ; None = aucun
    pending: tuple[int, ...] | None = None
    ledger: bool = True                   # 1.48 : registre donné à l'agent comme le fait le serveur (outil `notifications`)
    media: bool = True                    # 1.52 : app à jour (hello annonce `/v1/media` et `/v1/maps`) : outils `media` et `place`
    routines_voice: str = "on"            # 1.58 : défaut du serveur ; l'outil n'est offert qu'avec un mot « routine » dans la demande
    google: str | None = None             # 1.62 : compte Google relié, portées agenda et tâches (sans `drive`) ; None = aucun
    unlocked: bool = False                # 1.62 : l'app a posté « déverrouillé » (condition b de l'écran)
    source: str = "page"                  # 1.62 : source de la demande (`voix` ouvre la porte de l'écran)
    listen: str | None = None             # 1.72 : écoute allumée, démarrage « bouton » (la ligne de relecture s'ajoute) ; None = éteinte
    kept: bool = False                    # 1.72 : le serveur donne un lecteur des notes gardées à l'agent (`agent._listen_kept`)
    topo: str | None = None               # 1.58 : bureau du topo donné à l'agent comme `server.serve` : « on » actif, « off » réglage coupé


@dataclass
class _TopoDesk:
    """Bureau du topo simulé : seul `inactive_reason` compte pour l'offre de l'outil (aucun fichier, aucun réseau)."""

    def __init__(self, active: bool) -> None:
        self.active = active

    def inactive_reason(self) -> str:
        return "" if self.active else "off"


@dataclass
class Run:
    case: Case
    calls: list[Measure] = field(default_factory=list)
    turn_of_call: list[int] = field(default_factory=list)


def run_case(case: Case) -> Run:
    """Joue le cas et rend la mesure de CHAQUE appel au modèle (mémoire sans fichier ; magasins de notes, de style et
    bureau des routines dans un dossier temporaire, comme `server.build_agent` et `server.serve`)."""
    with tempfile.TemporaryDirectory(prefix="clovis-mesure-") as folder:
        return _run_case(case, Path(folder) / notes.FILE_NAME, Path(folder) / style.FILE_NAME)


def _run_case(case: Case, notes_path: Path, style_path: Path) -> Run:
    clock = Clock()
    result = Run(case)
    queue = list(case.replies)
    config = {"deepseek_key": FAKE_KEY, "portal_token": "t", "confirm_mode": policy.CONFIRM_NEVER,
              "access_nag": "off", "wait_timeout_s": 20, "action_mode": case.action_mode,
              "memory_mode": case.memory_mode, "notes_mode": case.notes_mode, "style_mode": case.style_mode,
              "drive_mode": "on" if case.drive else "off", "routines_voice": case.routines_voice}
    if case.listen is not None:   # 1.72 : écoute muette allumée (mute_listen + démarrage) : la ligne d'écoute et la phrase de relecture
        config.update({"mute_listen": "on", "mute_listen_start": case.listen})
    turn = {"n": 0}

    def fake_chat(api_key, messages, tools, model=llm.DEFAULT_MODEL, *route):
        result.calls.append(measure(copy.deepcopy(messages), copy.deepcopy(tools), config))
        result.turn_of_call.append(turn["n"])
        clock.now += STEP_S
        return queue.pop(0) if queue else {"role": "assistant", "content": "Terminé."}

    real_localtime = time.localtime
    with pytest.MonkeyPatch.context() as mp:
        Phone(mp, _screen())
        mp.setattr(llm, "chat", fake_chat)
        mp.setattr(time, "localtime", lambda seconds=None: real_localtime(clock() if seconds is None else seconds))
        mp.setattr(phone, "_backend", case.backend)
        mp.setattr(agent_media, "announced", lambda: MEDIA_ROUTES if case.media else frozenset())   # sans réseau
        bridge = Bridge(missing=case.missing)
        desk = agent_access.AccessDesk(clock=clock, path=None, reader=bridge.reader, opener=bridge.opener,
                                       version_probe=lambda: None, monotonic=Mono())
        mem = memory.Memory(None, lambda: config, clock, ask_model=lambda cfg, msgs: "", launcher=lambda job: None)
        if case.memory_full:
            mem._topics = _full_topics(clock())
        store = notes.NotesStore(notes_path, lambda: config, clock)
        clovis = agent_module.Agent(lambda: config, lambda kind, data: None, clock=clock, memory=mem,
                                    access_desk=desk, notes_store=store)
        clovis._style = style_store.StyleStore(style_path, lambda: config, clock)   # comme server.build_agent
        clovis._routines = routines.RoutineDesk(notes_path.with_name(routines.FILE_NAME), lambda: config)   # comme `server.wire_notifications`
        if case.topo is not None:   # 1.58 : comme `server.serve` (`agent_obj._topo = desk`) ; l'offre suit `inactive_reason`
            clovis._topo = _TopoDesk(case.topo == "on")
        if case.kept:   # 1.72 : comme `server.serve` (`agent._listen_kept = lambda: notes_store.list(strict=True)`) ; rien de gardé
            clovis._listen_kept = lambda: []
        if case.ledger:   # comme `server.wire_notifications` : le serveur donne TOUJOURS un registre à l'agent
            clovis._ledger = notif_ledger.Ledger(notes_path.with_name(notif_ledger.FILE_NAME), clock)
        if case.drive:   # 1.54 : le concentrateur ne rend qu'un compte relié avec la portée Drive (aucun réseau)
            clovis._google = types.SimpleNamespace(available=True, connected=lambda: True, has_scope=lambda s: s == "drive")
            mp.setattr(agent_calendar, "offered", lambda agent: False)   # compte relié : l'outil agenda l'est aussi, il n'est mesuré dans aucun cas
        if case.google is not None:   # 1.62 : agenda et tâches seulement (aucun réseau : le concentrateur est un faux)
            clovis._google = types.SimpleNamespace(available=True, connected=lambda: True,
                                                   has_scope=lambda s: s in ("calendar", "tasks"))
        if case.unlocked:
            clovis.desk.lock.update(False)
        if case.pending is not None:
            clovis._pending_info = lambda: case.pending
        if case.history_full:
            clovis._history = _full_history(case.past_messages)
        for index, request in enumerate(case.requests):
            turn["n"] = index
            if index:
                clock.now += TURN_GAP_S
            clovis.handle(request, source=case.source)
    return result


CASES = (
    Case("simple"),
    Case("drive_relie", drive=True),   # 1.54 : l'outil `drive` est offert (Drive relié)
    Case("routine_demandee", requests=("crée une routine bonne soirée",)),   # 1.58 : un mot « routine » : l'outil est offert
    Case("routine_coupee", requests=("crée une routine bonne soirée",), routines_voice="off"),   # même demande, réglage éteint : 0
    Case("topo_actif", topo="on"),     # 1.58 : réglage allumé et Drive relié : l'outil `topo` et sa ligne de consigne
    Case("topo_coupe", topo="off"),    # 1.58 : bureau branché mais topo inactif : 0 caractère, comme le cas simple
    Case("agenda_relie", requests=("qu'ai-je demain ?",), google="agenda"),   # 1.62 : lecture : ligne « avec calendar »
    # 1.62 : voix, déverrouillé, moteur app, verbe de création + demande explicite d'écran : ligne « à l'écran »
    Case("agenda_ecran", requests=("ouvre l'agenda et ajoute un rendez-vous demain à 10 h",), google="agenda", unlocked=True, source="voix"),
    Case("sans_media", media=False),   # 1.52 : app ancienne, ni `media` ni `place` (seule l'extension de `device` reste)
    Case("sans_registre", ledger=False),   # avant 1.48 : doit retrouver EXACTEMENT les chiffres d'avant l'outil notifications
    Case("ecran", requests=("lis l'écran",), replies=(tool_call("read_screen"),
                                                      {"role": "assistant", "content": "Je vois des notes."})),
    Case("fixe", action_mode=policy.ACTION_FIXED),
    Case("un_acces_manquant", missing=("battery",)),
    Case("memoire_off", memory_mode="off"),
    Case("notes_off", notes_mode="off"),   # doit retrouver les chiffres d'avant l'outil notes
    Case("style_off", style_mode="off"),   # 1.35 : doit retrouver EXACTEMENT les chiffres de la 1.34
    Case("plein", requests=("lis l'écran",), memory_full=True, history_full=True, missing=("battery",),
         replies=(tool_call("read_screen"), {"role": "assistant", "content": "Je vois des notes."})),
    Case("deux_tours", requests=("quelle heure est-il", "et la date ?")),
    Case("termux", backend=policy.PHONE_TERMUX),
    # Bien plus de messages passés que HISTORY_LIMIT : la coupe doit agir (sinon le test ne prouve rien).
    Case("historique_long", history_full=True, past_messages=120),
    Case("dossier_attente", pending=(3, 1500)),   # S1 : trois dossiers prêts, le plus ancien depuis 25 min
    Case("appel_recent", pending=(1, 60, 60)),   # 17/11 : le copilote a appelé il y a 1 min pour un dossier
    Case("ecoute_allumee", listen="bouton"),   # 1.72 : écoute allumée (bouton), sans le mot de relecture : + la phrase de relecture
    Case("ecoute_relue", requests=("relis le résumé de la réunion",), listen="bouton", kept=True),   # 1.72 : + l'outil `listen_kept`
)

PAST_MARK = "inventée numéro"   # présent seulement dans les messages passés de `_full_history`


def past_count(call: Measure) -> int:
    """Nombre de messages passés (inventés par `_full_history`) réellement envoyés au modèle."""
    return sum(1 for name, text in call.parts if name == "historique" and PAST_MARK in text)


# ---------------------------------------------------------------- rapport

def report(runs: list[Run]) -> str:
    """Tableau texte : tailles par partie (dernier appel de chaque cas), positions, parties qui changent."""
    names = [*PARTS, *TOOL_PARTS]
    lines = ["cas".ljust(18) + "".join(n[:10].rjust(11) for n in names) + "total".rjust(9)]
    for run in runs:
        sizes = run.calls[-1].sizes()
        lines.append(run.case.name.ljust(18) + "".join(str(sizes[n]).rjust(11) for n in names)
                     + str(run.calls[-1].total()).rjust(9))
    lines.append("")
    lines.append("positions (début de chaque partie, cas « plein », dernier appel) :")
    last = next(r for r in runs if r.case.name == "plein").calls[-1]
    for name in PARTS:
        if last.offset_of(name) >= 0:
            lines.append("  %-15s %6d" % (name, last.offset_of(name)))
    for run in runs:
        for i in range(1, len(run.calls)):
            where = "tour suivant" if run.turn_of_call[i] != run.turn_of_call[i - 1] else "même tour"
            common, part = first_change(run.calls[i - 1], run.calls[i])
            lines.append("%s, appel %d -> %d (%s) : début commun %d car., rupture dans « %s », parties changées : %s"
                         % (run.case.name, i, i + 1, where, common, part,
                            ", ".join(changed_parts(run.calls[i - 1], run.calls[i])) or "aucune"))
    return "\n".join(lines)


if __name__ == "__main__":
    import sys

    if hasattr(sys.stdout, "reconfigure"):
        sys.stdout.reconfigure(encoding="utf-8")   # accents lisibles sous Git Bash et dans un tube
    print(report([run_case(case) for case in CASES]))
