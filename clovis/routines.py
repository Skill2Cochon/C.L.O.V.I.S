"""1.53 : le « bureau » des routines, côté serveur. Fichier privé `~/.clovis/routines.json` (600, écriture atomique), routines
livrées (r1 bonjour, r2 bonne nuit, r3 je pars), déclencheur « phrase entière » reconnu sans modèle, exécution pas à pas.

Aucun outil du modèle : une routine ne se crée ni ne se modifie que par les routes authentifiées (`routine_routes`). Aucune
action ne lève de carte d'accord ni n'appelle une autre routine. Le journal ne porte que des identifiants, des nombres et des
raisons, jamais une phrase entendue ni un titre. Contrat : notes internes § A.
"""
from __future__ import annotations

import json
import re
import logging
import os
import threading
import time
from collections import deque
from datetime import datetime, timedelta, timezone
from pathlib import Path
from typing import Callable

from . import phone as phone_module, policy, privacy, routine_events as events, routine_rules as rules

log = logging.getLogger("clovis.routines")

FILE_NAME = "routines.json"
ACTION_TIMEOUT_S = 10.0
DONE = "Fait."
MINUTEUR_FAILED = "Minuteur non lancé, ouvre Clovis."
MINUTEUR_REASONS = {"no_app": "app_absente", "locked": "verrou"}
BUSY_PHRASE = "Une routine est déjà en cours."
NOTHING_DONE = "Rien n'a pu être fait."
FAILED_PHRASES = {   # contrat 1.53 A5 : une action ratée se dit en une phrase fixe (le minuteur a la sienne)
    "musique": "Musique non lancée.", "lampe": "Lampe non modifiée.", "volume": "Volume non changé.",
    "topo": "Topo indisponible.",
}
AGENDA_PHRASES = {   # une phrase par cause : jamais un code HTTP à voix haute
    "non_relie": "Agenda non relié : relie ton compte Google dans Connexions.",
    "portee": "L'accès à l'agenda n'a pas été accordé : reconnecte Google dans Connexions.",
    "api_coupee": "L'API Agenda n'est pas activée dans le projet Google.",
    "http_403": "Google a refusé l'accès à l'agenda.",
    "revoked": "L'accès Google a expiré. Reconnecte ton compte dans Connexions.",
    "bad_client": "L'accès Google n'est plus valable. Reconnecte ton compte dans Connexions.",
    "not_connected": "Le compte Google n'est plus relié. Reconnecte-le dans Connexions.",
    "quota": "Google limite les accès à l'agenda pour l'instant.",
    "injoignable": "Agenda injoignable.",
}
CODE_RE = re.compile(r"[a-z0-9_]{1,30}")


class RoutineDesk:
    def __init__(self, path: Path, get_config: Callable[[], dict], say_fixed: "Callable[[str, str], bool] | None" = None,
                 topo: object = None, hub: object = None, phone: object = phone_module,
                 clock: Callable[[], float] = time.time, action_timeout: float = ACTION_TIMEOUT_S, background: bool = False,
                 is_busy: "Callable[[], bool] | None" = None) -> None:
        self.path = Path(path)
        self._get_config, self.say_fixed, self.topo, self.hub = get_config, say_fixed, topo, hub
        self._phone, self._clock, self._timeout = phone, clock, action_timeout
        self._lock = threading.RLock()
        self._exec = threading.Lock()
        self._background = background   # vrai (serveur) : la routine tourne dans son fil, la requête répond tout de suite
        self._stuck: list[threading.Thread] = []   # actions passées au délai et encore vivantes
        self._is_busy = is_busy
        self._done: dict[str, str] = {}
        self._events_path = self.path.with_name(self.path.stem + "-events.json")
        self._events = self._load_events()
        self._signals: deque[float] = deque()
        self._rev = 1
        self._routines: list[dict] = self._load()

    # ------------------------------------------------------------------ réglages
    def _config(self) -> dict:
        try:
            config = self._get_config()
        except Exception:  # noqa: BLE001 (réglages illisibles : valeurs par défaut)
            return {}
        return config if isinstance(config, dict) else {}

    def enabled(self) -> bool:
        return policy.setting(self._config(), "routines_mode") == "on"

    def _defaults(self) -> list[dict]:
        routines = rules.defaults()
        if policy.setting(self._config(), "routine_bonjour") != "on":
            routines[0]["actif"] = False   # reprise du réglage de la 1.51 à la première lecture
        return routines

    # ------------------------------------------------------------------ fichier
    def _load(self) -> list[dict]:
        try:
            data = self.path.read_bytes()
        except FileNotFoundError:
            return self._write_defaults("absent")
        except OSError as error:
            log.warning("routine : fichier illisible (%s), routines livrées en mémoire", type(error).__name__)
            return self._defaults()
        self._dropped = False
        routines = self._parse(data)
        if self._dropped and routines is not None:
            self._keep_copy(data)
        if routines is None:
            self._set_aside()
            return self._write_defaults("abime")
        return routines

    def _parse(self, data: bytes) -> "list[dict] | None":
        if len(data) > rules.FILE_MAX_BYTES:
            return None
        try:
            value = json.loads(data.decode("utf-8"))
        except (UnicodeDecodeError, ValueError):
            return None
        if not isinstance(value, dict) or value.get("version") != rules.VERSION or not isinstance(value.get("routines"), list):
            return None
        if not 1 <= len(value["routines"]) <= rules.MAX_ROUTINES:
            return None
        name = policy.assistant_name(self._config())
        clean: list[dict] = []
        for raw in value["routines"]:
            routine, error = rules.validate(raw, name)
            if not error and (not routine["id"] or routine["id"] in {r["id"] for r in clean}):
                error = {"champ": "id"}
            if error:   # une routine fautive est écartée seule ; le reste du fichier est gardé
                ident = raw.get("id") if isinstance(raw, dict) else None
                log.warning("routine : %s écartée (%s)", ident if isinstance(ident, str) and rules.ID_RE.match(ident) else "?",
                            error.get("champ", "?"))
                self._dropped = True
                continue
            clean.append(routine)
        return clean or None

    def _keep_copy(self, data: bytes) -> None:
        """1.58 : une routine écartée au chargement serait effacée à la prochaine écriture : copie `.bad` du fichier entier."""
        try:
            self.path.with_name(self.path.name + ".bad").write_bytes(data)
            log.warning("routine : routine écartée, copie du fichier gardée (.bad)")
        except OSError as error:
            log.warning("routine : copie .bad impossible (%s)", type(error).__name__)

    def _set_aside(self) -> None:
        try:
            os.replace(self.path, self.path.with_name(self.path.name + ".bad"))
            log.warning("routine : fichier abîmé gardé de côté (.bad), routines livrées remises")
        except OSError as error:
            log.warning("routine : fichier abîmé non déplacé (%s)", type(error).__name__)

    def _write_defaults(self, why: str) -> list[dict]:
        routines = self._defaults()
        try:
            self._write(routines)
        except OSError as error:
            log.warning("routine : écriture impossible (%s), routines livrées en mémoire", type(error).__name__)
        else:
            log.info("routine : routines livrées écrites (%s)", why)
        return routines

    def _write(self, routines: list[dict]) -> None:
        text = json.dumps({"version": rules.VERSION, "routines": routines}, ensure_ascii=False, indent=1)
        if len(text.encode("utf-8")) > rules.FILE_MAX_BYTES:
            raise OSError("trop gros")
        privacy.write_atomic(self.path, text)
        log.info("routine : fichier enregistré (%d routines)", len(routines))

    def _load_events(self) -> "events.EventState":
        """1.57 : état des événements relu après une relance (garde d'une heure, jour déjà servi). Illisible : état vide."""
        try:
            value = json.loads(self._events_path.read_bytes().decode("utf-8"))
            last = {str(k): float(v) for k, v in value["last_run"].items() if type(v) in (int, float)}
            days = {str(k): str(v)[:10] for k, v in value["unlock_day"].items() if isinstance(v, str)}
        except (OSError, ValueError, KeyError, AttributeError, TypeError):
            return events.EventState()
        return events.EventState(last, days)

    def _save_events(self, state: "events.EventState") -> None:
        text = json.dumps({"last_run": dict(state.last_run), "unlock_day": dict(state.unlock_day)})
        try:
            privacy.write_atomic(self._events_path, text)
        except OSError as error:
            log.warning("routine : état des événements non écrit (%s)", type(error).__name__)

    def _commit(self, routines: list[dict]) -> "tuple[int, dict] | None":
        """Écrit puis adopte. Échec : rien ne change en mémoire, (500, …)."""
        try:
            self._write(routines)
        except OSError as error:
            log.warning("routine : enregistrement refusé (%s)", type(error).__name__)
            return 500, {"error": "ecriture"}
        self._routines = routines
        self._rev += 1
        return None

    # ------------------------------------------------------------------ routes
    def listing(self) -> dict:
        with self._lock:
            return {"routines": json.loads(json.dumps(self._routines)), "actions_permises": list(rules.ALLOWED_ACTIONS),
                    "rev": self._rev}

    def get(self, ident: object) -> tuple[int, dict]:
        with self._lock:
            found = next((r for r in self._routines if r["id"] == ident), None)
            return (200, {"routine": json.loads(json.dumps(found))}) if found else (404, {"error": "inconnue"})

    def find_by_name(self, name: object) -> "dict | None":
        """1.58 : copie de la routine dont le nom a les mêmes mots que `name` (même égalité que `_match`), sinon None."""
        if not isinstance(name, str):
            return None
        key = rules.phrase_key(name)
        if not key:
            return None
        with self._lock:
            found = next((r for r in self._routines if rules.phrase_key(r["nom"]) == key), None)
            return json.loads(json.dumps(found)) if found else None

    def toggle(self, ident: object, active: object) -> tuple[int, dict]:
        if type(active) is not bool:
            return 400, {"error": "actif : booléen", "champ": "actif"}
        with self._lock:
            routines = json.loads(json.dumps(self._routines))
            found = next((r for r in routines if r["id"] == ident), None)
            if found is None:
                return 404, {"error": "inconnue"}
            event = rules.event_key(found["declencheur"])
            if active and event and any(o["actif"] and o["id"] != found["id"] and rules.event_key(o["declencheur"]) == event
                                        for o in routines):
                return 400, {"error": "événement déjà pris par une autre routine", "champ": "declencheur"}
            found["actif"] = active
            return self._commit(routines) or (200, {"ok": True, "rev": self._rev})

    def save(self, raw: object) -> tuple[int, dict]:
        routine, error = rules.validate(raw, policy.assistant_name(self._config()))
        if error:
            return 400, error
        with self._lock:
            routines = json.loads(json.dumps(self._routines))
            index = next((i for i, r in enumerate(routines) if r["id"] == routine["id"]), -1) if routine["id"] else -1
            if routine["id"] and index < 0:
                return 404, {"error": "inconnue"}
            if index >= 0:
                routine["livree"] = routines[index]["livree"]   # on ne rend jamais « livrée » une routine ni l'inverse
            else:
                if len(routines) >= rules.MAX_ROUTINES:
                    return 409, {"error": "plein"}
                routine["id"], routine["livree"] = self._next_id(routines), False
            keys = {rules.phrase_key(p) for p in routine["declencheur"]["phrases"]}
            event = rules.event_key(routine["declencheur"])
            for other in routines:
                if other["id"] != routine["id"] and keys & {rules.phrase_key(p) for p in other["declencheur"]["phrases"]}:
                    return 400, {"error": "phrase déjà prise par une autre routine", "champ": "declencheur.phrases"}
                if (event and routine["actif"] and other["actif"] and other["id"] != routine["id"]
                        and rules.event_key(other["declencheur"]) == event):
                    return 400, {"error": "événement déjà pris par une autre routine", "champ": "declencheur"}
            if index >= 0:
                routines[index] = routine
            else:
                routines.append(routine)
            return self._commit(routines) or (200, {"ok": True, "id": routine["id"], "rev": self._rev})

    @staticmethod
    def _next_id(routines: list[dict]) -> str:
        taken = {int(r["id"][1:]) for r in routines}
        return "r%d" % next(n for n in range(4, 10000) if n not in taken)   # r1 à r3 : réservées aux livrées

    def delete(self, ident: object) -> tuple[int, dict]:
        with self._lock:
            found = next((r for r in self._routines if r["id"] == ident), None)
            if found is None:
                return 404, {"error": "inconnue"}
            if found["livree"]:
                return 409, {"error": "livree"}   # une routine livrée s'éteint, elle ne se supprime pas
            return self._commit([r for r in self._routines if r["id"] != ident]) or (200, {"ok": True, "rev": self._rev})

    def reset(self) -> tuple[int, dict]:
        """« Remettre les routines livrées » : les livrées reviennent à l'état d'usine, les routines créées sont gardées."""
        with self._lock:
            mine = [r for r in self._routines if not r["livree"]]
            keys = {rules.phrase_key(p) for r in mine for p in r["declencheur"]["phrases"]}
            fresh = self._defaults()
            for routine in fresh:   # une livrée n'est jamais retirée en silence : conflit = refus, la routine créée dit laquelle
                wanted = {rules.phrase_key(p) for p in routine["declencheur"]["phrases"]}
                clash = next((r["id"] for r in mine if wanted & {rules.phrase_key(p) for p in r["declencheur"]["phrases"]}), None)
                if clash:
                    return 409, {"error": "conflit", "id": clash}
            if len(fresh) + len(mine) > rules.MAX_ROUTINES:
                return 409, {"error": "plein"}
            return self._commit(fresh + mine) or (200, {"ok": True, "rev": self._rev})

    # ------------------------------------------------------------------ passerelle avec le topo (« bonjour » 1.51)
    def topo_serves_bonjour(self) -> bool:
        """Vrai : le « bonjour » de la 1.51 (TopoDesk) sert la phrase tel quel. Moteur coupé : comme en 1.51. Moteur allumé :
        seulement si r1 est la routine livrée intacte, quel que soit son `actif` (sans page Routines, c'est le réglage
        `routine_bonjour`, lu par le topo, qui décide) ; sinon le topo laisse la phrase au moteur (ou au modèle)."""
        if not self.enabled():
            return True
        with self._lock:
            first = next((r for r in self._routines if r["id"] == "r1"), None)
        return first is None or rules.is_pristine_r1(first)

    # ------------------------------------------------------------------ voix
    def voice(self, text: str, deferred: bool = False, check: object = None, greet: bool = True) -> bool:
        """Phrase ENTIÈRE d'une routine allumée, prise sans modèle. Faux : la phrase suit son chemin et rien n'a été fait.
        `deferred` (tour en cours ou carte d'accord) et `greet` faux (réponse à une question de Clovis) : jamais prise."""
        if not self.enabled():
            return False
        name = policy.assistant_name(self._config())
        key, launch = rules.phrase_key(text, name), rules.launch_key(text, name)
        with self._lock:
            routine = self._match(key, launch)
            routine = json.loads(json.dumps(routine)) if routine else None
        if routine is None:
            return False
        ident = routine["id"]
        if deferred or not greet:
            log.info("routine : refus (%s)", "carte_ou_tour" if deferred else "reponse")
            return False
        now = datetime.fromtimestamp(self._clock())
        why = rules.conditions_ok(routine["conditions"], now, self._done.get(ident) == now.date().isoformat())
        if why:
            log.info("routine : refus (%s)", why)
            return False
        if not self._exec.acquire(blocking=False):
            log.info("routine : refus (occupe)")
            return self._busy_answer(text)   # une 2e demande pendant l'exécution ne part jamais au modèle (contrat A5)
        if self._stuck_alive():
            self._exec.release()
            log.info("routine : refus (occupe)")
            return self._busy_answer(text)
        self._done[ident] = now.date().isoformat()
        if not self._background:
            self._run(routine, text, check, now)
            return True
        try:
            threading.Thread(target=self._run, args=(routine, text, check, now), name="clovis-routine", daemon=True).start()
        except RuntimeError:
            self._exec.release()
            raise
        return True

    def _busy_answer(self, text: str) -> bool:
        """La phrase est prise (jamais rendue au modèle) mais elle reçoit une réponse : elle n'est plus avalée en silence."""
        if callable(self.say_fixed):
            try:
                self.say_fixed(text, BUSY_PHRASE)
            except Exception as error:  # noqa: BLE001
                log.warning("routine : parole en échec (%s)", type(error).__name__)
        return True

    def _run(self, routine: dict, text: str, check: object, now: datetime, trigger: str = "phrase") -> None:
        """Exécute puis libère `_exec` (pris par l'appelant) quoi qu'il arrive."""
        try:
            self._execute(routine, text, check, now, trigger)
        except Exception as error:  # noqa: BLE001
            log.warning("routine : %s en échec (%s)", routine["id"], type(error).__name__)
        finally:
            self._exec.release()

    def _stuck_alive(self) -> bool:
        self._stuck = [t for t in self._stuck if t.is_alive()]
        return bool(self._stuck)

    def _match(self, key: tuple, launch: "tuple | None") -> "dict | None":
        for routine in self._routines:
            if not routine["actif"]:
                continue
            if launch is not None and rules.phrase_key(routine["nom"]) == launch:
                return routine
            if rules.is_pristine_r1(routine):
                continue   # le « bonjour » de la 1.51 (TopoDesk) la sert déjà, avec son propre réglage
            if routine["id"] == "r1" and routine["livree"] and key == ("salut",):
                return routine   # r1 modifiée garde aussi « salut », que le topo servait en 1.51
            if key and key in {rules.phrase_key(p) for p in routine["declencheur"]["phrases"]}:
                return routine
        return None

    # ------------------------------------------------------------------ exécution
    def _execute(self, routine: dict, text: str, check: object, now: datetime, trigger: str = "phrase") -> None:
        ident = routine["id"]
        log.info("routine : %s déclenchée (%s)", ident, trigger)
        config = self._config()
        locked, blocked = self._gate(check)
        context = {"config": config, "now": now, "check": check,
                   "content": rules.content_allowed(trigger, policy.setting(config, "routines_private"), locked, blocked)}
        if trigger != "phrase":
            text = "(routine : %s)" % rules.trigger_label(routine["declencheur"])   # libellé fixe, aucun contenu
        spoken: list[str] = []
        after: list[Callable[[], None]] = []
        okay, skipped, reasons = 0, 0, []
        for action in routine["actions"]:
            result = self._guarded(action, context)
            if result[1]:
                spoken.append(result[1])   # la phrase fixe d'un minuteur raté se dit même si l'action est « sautée »
            if result[0] == "ok":
                okay += 1
                if result[2] is not None:
                    after.append(result[2])
            else:
                skipped += 1
                reasons.append("%s %s" % (action["type"], result[0]))
        line = " ".join(spoken) or (DONE if okay else NOTHING_DONE)
        if callable(self.say_fixed) and (spoken or trigger == "phrase"):
            try:
                if not self.say_fixed(text, line) and trigger != "phrase":
                    log.info("routine : parole sautée (occupe)")
            except Exception as error:  # noqa: BLE001
                log.warning("routine : parole en échec (%s)", type(error).__name__)
        for start in after:
            try:
                start()
            except Exception as error:  # noqa: BLE001
                log.warning("routine : démarrage en échec (%s)", type(error).__name__)
        log.info("routine : %s finie (%d actions, ok %d, sautées %d : %s)", ident, len(routine["actions"]), okay, skipped,
                 ", ".join(reasons) or "aucune")

    def _gate(self, check: object) -> tuple[bool, bool]:
        gate = getattr(self.topo, "routine_gate", None)
        if not callable(gate):
            return True, True   # état du verrou inconnu : verrouillé
        try:
            return gate(check)
        except Exception:  # noqa: BLE001
            return True, True

    def _guarded(self, action: dict, context: dict) -> tuple:
        """Une action avec un délai de 10 s : ("ok", phrase, démarrage|None) ou (raison, "", None)."""
        box: dict = {}

        def work() -> None:
            try:
                box["result"] = self._do(action, context)
            except Exception as error:  # noqa: BLE001 (une action ratée ne casse pas la suite)
                box["result"] = ("echec_" + type(error).__name__[:20], "", None)

        thread = threading.Thread(target=work, name="clovis-routine-action", daemon=True)
        thread.start()
        thread.join(self._timeout)
        if thread.is_alive():
            self._stuck.append(thread)   # encore en cours : aucune autre routine ne démarre tant qu'il tourne
            result = ("delai", "", None)
        else:
            result = box.get("result") if "result" in box else ("delai", "", None)
        if result[0] != "ok" and not result[1] and action.get("type") in FAILED_PHRASES:
            result = (result[0], FAILED_PHRASES[action["type"]], None)   # geste raté : dit en une phrase fixe
        return result

    def _do(self, action: dict, context: dict) -> tuple:
        kind, config = action["type"], context["config"]
        if kind == "saluer":
            return "ok", rules.hello(context["now"], policy.setting(config, "address_form")), None
        if kind == "dire":
            return "ok", action["texte"], None
        if kind == "topo":
            topo = getattr(self.topo, "routine_topo", None)
            if not callable(topo):
                return "indisponible", "", None
            tail, start = topo(context["check"])
            return "ok", tail, start
        if kind == "agenda_jour":
            return self._agenda(context)
        if kind == "musique":
            self._phone.media_control("pause" if action["geste"] == "pause" else "play")
            return "ok", "", None
        if kind == "volume":
            return self._volume(action, config)
        if kind == "lampe":
            self._phone.torch(action["etat"] == "on")
            return "ok", "", None
        skip_ui = policy.setting(config, "clock_skip_ui") == "on"
        try:
            self._phone.clock("timer", seconds=action["secondes"], label=action["libelle"], skip_ui=skip_ui)
        except Exception as error:  # noqa: BLE001 (le minuteur raté se dit, il ne casse pas la suite)
            reason = MINUTEUR_REASONS.get(getattr(error, "code", ""), "echec_" + type(error).__name__[:20])
            return reason, MINUTEUR_FAILED, None
        return "ok", "", None

    def _agenda(self, context: dict) -> tuple:
        hub = self.hub
        if hub is None or not getattr(hub, "available", False) or not hub.connected():
            return "non_relie", AGENDA_PHRASES["non_relie"], None
        has_scope = getattr(hub, "has_scope", None)
        if callable(has_scope) and not has_scope("calendar"):
            return "portee", AGENDA_PHRASES["portee"], None
        start = context["now"].strftime("%Y-%m-%dT00:00")
        try:
            rows = hub.list_events(start, 1)
        except Exception as error:  # noqa: BLE001 (le code seul au journal, jamais le message du fournisseur)
            code = str(getattr(error, "code", "") or "")
            code = code if CODE_RE.fullmatch(code) else "autre"
            return "echec_" + code, AGENDA_PHRASES.get(code, AGENDA_PHRASES["injoignable"]), None
        titles = [(str(row.get("start", ""))[11:16] if "T" in str(row.get("start", "")) else "", str(row.get("title", ""))[:60])
                  for row in rows if isinstance(row, dict)]
        return "ok", rules.agenda_phrase(titles, len(rows), context["content"]), None

    def _volume(self, action: dict, config: dict) -> tuple:
        entry = self._phone.volume_levels().get(action["flux"])
        high = entry.get("max") if isinstance(entry, dict) else None
        if type(high) is not int or high < 1:
            return "illisible", "", None
        target = round(high * action["niveau"] / 100)
        target, _ = policy.volume_floor(action["flux"], target, config)   # sonnerie et alarme jamais à zéro en silence
        self._phone.set_volume(action["flux"], target)
        return "ok", "", None

    # ------------------------------------------------------------------ signaux de l'app (1.57)
    def signal(self, body: object) -> tuple[int, dict]:
        """Signal du chargeur, du casque ou du premier déverrouillage. 202 {ok, pris, raison, id, jour_fait} ; 400 si le corps
        sort du schéma. Éteint (`routines_mode` ou `routines_events`), débit ou refus : rien ne tourne."""
        sig, error = rules.signal_body(body)
        if error:
            return 400, error
        label = "%s (%s)" % (sig["type"], ", ".join(p for p in (sig["etat"], sig["genre"]) if p) or "-")
        unlock = sig["type"] == "deverrouillage_jour"
        if not self.enabled() or policy.setting(self._config(), "routines_events") != "on":
            return self._answer(label, "eteint", "", True)
        now_ts = self._clock()
        if not self._rate_ok(now_ts):
            return self._answer(label, "debit", "", False)
        offset = sig.get("decalage_min")   # 1.57 (M4) : l'heure du téléphone, pas celle de Termux
        now = datetime.fromtimestamp(now_ts, timezone(timedelta(minutes=offset)) if offset is not None else None)
        with self._lock:
            candidates = [json.loads(json.dumps(r)) for r in self._routines
                          if r["actif"] and rules.event_matches(r["declencheur"], sig)]
            state = self._events
        locked, _ = self._gate(None)
        busy = self._busy_now()
        routine, why = None, "aucune"
        for index, candidate in enumerate(candidates):
            verdict = events.decide(candidate, sig, now, state, locked, busy)
            if index == 0 or verdict == "lancee":
                routine, why = candidate, verdict
            if verdict == "lancee":
                break
            if verdict not in events.CONDITION_REFUSALS:
                break   # refus propre à la routine (rebond, verrou, calme…) : on ne passe pas à la suivante
        served = routine is None or state.unlock_day.get(routine["id"]) == now.date().isoformat()
        if why != "lancee":
            return self._answer(label, why, routine["id"] if routine else "", unlock and served)
        return self._launch(routine, sig, now, label, unlock)

    def _busy_now(self) -> bool:
        if not callable(self._is_busy):
            return False
        try:
            return bool(self._is_busy())
        except Exception:  # noqa: BLE001
            return True

    def _rate_ok(self, now_ts: float) -> bool:
        with self._lock:
            while self._signals and now_ts - self._signals[0] >= events.RATE_WINDOW_S:
                self._signals.popleft()
            if len(self._signals) >= events.RATE_MAX:
                return False
            self._signals.append(now_ts)
            return True

    def _answer(self, label: str, why: str, ident: str, day_done: bool) -> tuple[int, dict]:
        log.info("routine : signal %s : %s", label, why)
        return 202, {"ok": True, "pris": why == "lancee", "raison": why, "id": ident, "jour_fait": bool(day_done)}

    def _launch(self, routine: dict, sig: dict, now: datetime, label: str, unlock: bool) -> tuple[int, dict]:
        ident = routine["id"]
        if not self._exec.acquire(blocking=False):
            return self._answer(label, "occupe", ident, False)
        if self._stuck_alive():
            self._exec.release()
            return self._answer(label, "occupe", ident, False)
        with self._lock:
            self._events = self._events.with_run(ident, now.timestamp(), now.date().isoformat(), unlock)
            self._save_events(self._events)
        args = (routine, "", None, now, sig["type"])
        if not self._background:
            self._run(*args)
        else:
            try:
                threading.Thread(target=self._run, args=args, name="clovis-routine", daemon=True).start()
            except RuntimeError:
                self._exec.release()
                raise
        return self._answer(label, "lancee", ident, unlock)
