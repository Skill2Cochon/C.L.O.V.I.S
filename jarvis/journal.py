"""Journal des conversations de Jarvis (cahier 1.15 §4.1-§4.2, décisions 2 et 3).

Fichiers : `~/.jarvis/journal/AAAA-MM-JJ.jsonl` (jour local), une ligne JSON par événement, fichiers en 600 dans un
dossier en 700. Champs communs : `t` (heure locale ISO à la seconde), `kind`, `topic` (id ou ""), `src`. Les lignes
de l'agent portent aussi `turn` ("<boot>-<n>", topic toujours "") ; la ligne `sujet` du gardien porte `turns` : c'est
par elles que la compaction (et `assign_topics`) retrouve le sujet de chaque ligne.

Tout texte écrit passe par `privacy.redact` puis est borné. Un résultat d'outil n'est jamais recopié : il est réduit
à un statut (`tool_status`). Jamais de texte lu à l'écran ni de texte brut d'un message reçu.

API pour le copilote (étape S2) — sans effet tant que `configure()` n'a pas été appelé (tests) ou si
`journal_mode` vaut `off` ; ne lève jamais d'exception :

    journal.copilot_event(event: str, app: str, person: str, summary: str = "") -> bool
        event : "recu" | "pret" | "question" | "livre" | "expire" | "annule" (COPILOT_EVENTS)
        app : libellé lisible de l'appli (ou paquet) ; person : nom du carnet, sinon nom affiché neutralisé ;
        summary : résumé de l'analyse, jamais le texte reçu ("" pour `recu`).
    journal.current() -> Journal ;  Journal.write(kind, fields, topic="", src="") -> bool

Un seul verrou de module (`_LOCK`) protège l'ajout ET la réécriture des fichiers.
"""
import json
import logging
import re
import threading
import time
from dataclasses import dataclass
from pathlib import Path
from typing import Callable

from . import policy, privacy

log = logging.getLogger("jarvis.journal")

_LOCK = threading.Lock()
DAY_FILE = re.compile(r"(\d{4})-(\d{2})-(\d{2})\.jsonl")
FIELD_LIMITS = {
    "demande": {"text": 2000}, "reponse": {"text": 2000}, "geste": {"args": 200, "result": 120},
    "carte": {"summary": 200}, "erreur": {"text": 300}, "budget": {},
    "sujet": {"title": 60, "summary": 300}, "copilote": {"app": 60, "person": 60, "summary": 300},
    "traite": {"title": 60, "summary": 300},
    # File de demandes (2.0) : event queued | dropped | videe ; le texte de la demande est coupé à 80 et masqué.
    "file": {"text": 80},
    # Lot L4 : outil `notes` ; event = action, status = ok ou raison ; jamais un nom ni un contenu.
    "note": {},
    # Lot S1 (partie B) : rappels datés ; event, status, rappel_id, gap_s (écart en secondes) ; jamais le texte.
    "rappel": {},
    # 1.35 : style d'écriture ; event = action ou « reecriture », status = raison, ms, count (exemples) ; jamais un texte ni un nom.
    "style": {},
    # 1.58 : outil `routine` ; event = action, status = ok ou raison, routine_id, actions, effets ; jamais un nom ni un texte.
    "routine": {},
}
TOKEN_FIELDS = frozenset({"turn", "tool", "answer", "reason", "status", "event", "priority", "rappel_id", "routine_id"})
TOKEN_MAX = 40
COPILOT_EVENTS = ("recu", "pret", "question", "livre", "expire", "annule")
RAW_KINDS = frozenset({"demande", "reponse", "geste", "carte", "budget"})
CLOSED_STATUSES = frozenset({"traite", "sans_suite"})
COUNTED = {"demande": "demandes", "reponse": "reponses", "geste": "gestes"}
MAX_TURNS_FIELD = 50
DAY_S = 86400

# Statuts des résultats d'outils (décision 3) : jamais le texte de l'écran ni d'un tiers.
SCREEN_TOOLS = frozenset({"read_screen", "tap", "type_text", "swipe", "press", "open_app", "open_link"})
FIXED_STATUS = {"call": "Appel lancé.", "send_sms": "SMS envoyé."}
PLAIN_STATUS_TOOLS = frozenset({"device", "wait", "set_wallpaper"})
NUMBER_ARG_TOOLS = frozenset({"call", "send_sms"})
STATUS_MAX = 80
ARG_VALUE_MAX = 80


def _cut(text: str, limit: int) -> str:
    return text if len(text) <= limit else text[:max(0, limit - 1)].rstrip() + "…"


def _iso(moment: float) -> str:
    return time.strftime("%Y-%m-%dT%H:%M:%S", time.localtime(moment))


def _parse_iso(text: object) -> float | None:
    try:
        return time.mktime(time.strptime(str(text)[:19], "%Y-%m-%dT%H:%M:%S"))
    except (ValueError, OverflowError):
        return None


# ---------------------------------------------------------------- statuts et arguments des gestes

def _error_status(text: str) -> str:
    first = text.splitlines()[0] if text else ""
    detail = first.split(":", 1)[1].strip() if ":" in first else first
    return _cut("erreur : " + detail, STATUS_MAX)


def _count_rows(text: str, empty_prefix: str) -> int:
    """Nombre de vraies notifications : une ligne « - paquet | titre | texte » chacune (agent_tools)."""
    if not text or text.startswith(empty_prefix):
        return 0
    return len([line for line in text.splitlines() if line.startswith("- ")])


def _contacts_count(text: str) -> int:
    if not text or text.startswith("Aucun contact trouvé"):
        return 0
    lines = [line for line in text.splitlines() if line.strip()]
    return len(lines) - 1 if lines and lines[0].startswith("Aucun contact nommé") else len(lines)


def tool_status(tool: str, result: object, package: str | None = None) -> str:
    """Statut court d'un résultat d'outil, seul écrit sur disque (journal, note de compactage, tours des sujets)."""
    text = str(result or "")
    for prefix, status in (("Refusé", "refusé"), ("Pas de réponse de l'utilisateur", "sans réponse"),
                           ("Non exécuté", "non exécuté"), ("Arrêté", "arrêté")):
        if text.startswith(prefix):
            return status
    if text.startswith("Erreur"):
        return _error_status(text)
    if tool in SCREEN_TOOLS:
        return "écran " + (package or "inconnu")
    if tool == "list_notifications":   # 1.76 : seulement les lignes « - … » (le bloc NOTIFS a un en-tête et deux bornes)
        return "%d notifications" % _count_rows(text, "Aucune notification")
    if tool == "find_contact":
        return "%d contacts" % _contacts_count(text)
    if tool == "recall":
        return "%d lignes" % len([line for line in text.splitlines() if line.startswith("- ")])
    if tool in FIXED_STATUS:
        return FIXED_STATUS[tool]
    if tool in PLAIN_STATUS_TOOLS:
        return _cut(text.splitlines()[0] if text else "fait", STATUS_MAX)
    return "fait"


def gesture_args(tool: str, args: object) -> str:
    """Arguments d'un geste pour le journal (≤ 200) : le numéro reste pour call / send_sms, le reste est masqué."""
    if not isinstance(args, dict):
        return ""
    kept = {}
    for key in sorted(args):
        value = args[key]
        if key in policy.ORDER_ARGS:
            continue
        if key == "number" and tool in NUMBER_ARG_TOOLS:
            kept[key] = str(value)[:30]
        elif isinstance(value, bool) or isinstance(value, (int, float)) or value is None:
            kept[key] = value
        else:
            kept[key] = _cut(privacy.redact(str(value)), ARG_VALUE_MAX)
    return _cut(json.dumps(kept, ensure_ascii=False, sort_keys=True), FIELD_LIMITS["geste"]["args"])


# ---------------------------------------------------------------- écriture

def _clean_field(kind: str, key: str, value: object, tool: str) -> tuple[bool, object]:
    """(garder ?, valeur nettoyée) ; un champ inconnu n'est jamais écrit."""
    limits = FIELD_LIMITS.get(kind, {})
    if kind == "geste" and key == "args":
        return True, gesture_args(tool, value) if isinstance(value, dict) else _cut(privacy.redact(value), 200)
    if key in limits:
        return True, _cut(privacy.redact(value), limits[key])
    if key in TOKEN_FIELDS:
        return True, str(value)[:TOKEN_MAX]
    if key == "expects_answer":
        return True, value is True
    if key in ("limit", "used", "position", "count", "start", "asked", "granted", "planned", "note_id", "items",
                  "words", "off_request", "gap_s", "ms", "kept", "actions", "effets"):
        return True, int(value) if type(value) is int else 0
    if key == "counts" and isinstance(value, dict):
        return True, {str(k)[:TOKEN_MAX]: int(v) for k, v in value.items() if type(v) is int}
    if key == "turns" and isinstance(value, (list, tuple)):
        return True, [str(turn)[:TOKEN_MAX] for turn in value][-MAX_TURNS_FIELD:]
    return False, None


def _line(kind: str, fields: dict, topic: str, src: str, moment: float) -> dict:
    line = {"t": _iso(moment), "kind": kind, "topic": str(topic or "")[:TOKEN_MAX], "src": str(src or "")[:TOKEN_MAX]}
    tool = str(fields.get("tool") or "")
    for key, value in fields.items():
        keep, cleaned = _clean_field(kind, key, value, tool)
        if keep and key not in line:
            line[key] = cleaned
    return line


class Journal:
    """Écrit le journal d'un dossier ; `directory` None = journal inerte (tests, journal non configuré)."""

    def __init__(self, directory: Path | None, get_config: Callable[[], dict],
                 clock: Callable[[], float] = time.time) -> None:
        self._dir = directory
        self._get_config = get_config
        self._clock = clock

    @property
    def directory(self) -> Path | None:
        return self._dir

    def _config(self) -> dict:
        try:
            config = self._get_config()
        except Exception as error:  # configuration illisible : on n'écrit rien plutôt que de casser l'appelant
            log.warning("journal : configuration illisible (%s)", type(error).__name__)
            return {}
        return config if isinstance(config, dict) else {}

    def enabled(self) -> bool:
        return self._dir is not None and policy.setting(self._config(), "journal_mode") == "on"

    def file_for(self, moment: float) -> Path:
        return self._dir / time.strftime("%Y-%m-%d.jsonl", time.localtime(moment))

    def write(self, kind: str, fields: dict | None = None, topic: str = "", src: str = "") -> bool:
        """Ajoute une ligne `kind` (voir FIELD_LIMITS) ; faux si le journal est coupé, inconnu ou en échec.
        Jamais pour l'écoute muette (`src` commençant par « listen ») : refusé en dur, sans texte au journal."""
        if str(src).startswith("listen"):
            log.warning("journal : refusé (écoute)")
            return False
        if kind not in FIELD_LIMITS or not self.enabled():
            return False
        moment = self._clock()
        try:
            text = json.dumps(_line(kind, dict(fields or {}), topic, src, moment), ensure_ascii=False) + "\n"
            with _LOCK:
                privacy.append_private(self.file_for(moment), text)
        except (OSError, TypeError, ValueError) as error:
            log.warning("journal : écriture impossible (%s, %s)", kind, type(error).__name__)
            return False
        return True

    def mask_turn(self, kind: str, turn: str, text: str, moments: tuple[float, ...] = ()) -> bool:
        """Remplace le champ `text` des lignes `kind` du tour `turn` déjà écrites (fichiers des instants `moments` et
        d'aujourd'hui), par une réécriture atomique ; vrai si une ligne a changé. Sert au lot L4 : une demande qui a
        écrit une note ne reste pas en clair dans le journal."""
        if self._dir is None or kind not in FIELD_LIMITS or "text" not in FIELD_LIMITS[kind] or not turn:
            return False
        replacement = _cut(privacy.redact(str(text or "")), FIELD_LIMITS[kind]["text"])
        paths = {self.file_for(moment) for moment in (*moments, self._clock())}
        changed_any = False
        with _LOCK:
            for path in sorted(paths):
                try:
                    changed_any = _mask_file(path, kind, str(turn), replacement) or changed_any
                except (OSError, UnicodeDecodeError) as error:
                    log.warning("journal : masquage impossible (%s, %s)", kind, type(error).__name__)
        return changed_any

    def copilot(self, event: str, app: str, person: str, summary: str = "") -> bool:
        """Ligne `copilote` (§4.1) ; `event` hors COPILOT_EVENTS : rien n'est écrit."""
        if event not in COPILOT_EVENTS:
            return False
        return self.write("copilote", {"event": event, "app": app, "person": person, "summary": summary},
                          src="copilote")

    def maintain(self, now: float | None = None) -> dict:
        """Au démarrage puis toutes les 6 h (fil à part) : fichiers trop vieux supprimés, sujets fermés compactés."""
        if self._dir is None:
            return {"deleted": 0, "compacted": 0}
        config = self._config()
        moment = self._clock() if now is None else now
        days = policy.setting(config, "journal_days")
        raw_days = policy.setting(config, "journal_raw_days")
        with _LOCK:
            return _maintain_locked(self._dir, moment, days, raw_days)


_DISABLED = Journal(None, dict)
_current = _DISABLED


def configure(journal_obj: Journal | None) -> None:
    """Journal par défaut du processus (server.serve) ; None le rend inerte."""
    global _current
    _current = journal_obj or _DISABLED


def current() -> Journal:
    return _current


def copilot_event(event: str, app: str, person: str, summary: str = "") -> bool:
    """API du copilote (étape S2) : écrit une ligne `copilote` dans le journal configuré, sans jamais lever."""
    try:
        return _current.copilot(event, app, person, summary)
    except Exception as error:  # le copilote ne doit jamais tomber à cause du journal
        log.warning("journal : copilote en échec (%s)", type(error).__name__)
        return False


# ---------------------------------------------------------------- compaction et durée de vie (§4.2)

@dataclass(frozen=True)
class ClosedTopic:
    title: str
    summary: str
    closed_at: float


def _read(path: Path) -> list[tuple[str, dict | None]]:
    lines = []
    for raw in path.read_text(encoding="utf-8").splitlines():
        if not raw.strip():
            continue
        try:
            parsed = json.loads(raw)
        except ValueError:
            parsed = None
        lines.append((raw, parsed if isinstance(parsed, dict) else None))
    return lines


def _mask_file(path: Path, kind: str, turn: str, replacement: str) -> bool:
    """Réécrit `path` (sous _LOCK) avec le `text` des lignes `kind` du tour `turn` remplacé ; faux si rien à changer."""
    if not path.exists():
        return False
    rendered, changed = [], False
    for raw, parsed in _read(path):
        if parsed is not None and parsed.get("kind") == kind and parsed.get("turn") == turn \
                and parsed.get("text") != replacement:
            raw, changed = json.dumps({**parsed, "text": replacement}, ensure_ascii=False), True
        rendered.append(raw)
    if changed:
        privacy.write_atomic(path, "".join(line + "\n" for line in rendered))
    return changed


def turn_topics(events: list[dict]) -> dict[str, str]:
    """turn -> sujet, d'après les lignes `sujet` (champ `turns`)."""
    mapping: dict[str, str] = {}
    for event in events:
        if event.get("kind") == "sujet" and isinstance(event.get("turns"), list):
            for turn in event["turns"]:
                mapping[str(turn)] = str(event.get("topic") or "")
    return mapping


def assign_topics(events: list[dict]) -> list[dict]:
    """Copie des événements où chaque ligne de l'agent (topic "") reçoit le sujet de son `turn` (rendu, compaction)."""
    mapping = turn_topics(events)
    return [{**event, "topic": mapping.get(str(event.get("turn") or ""), "")} if not event.get("topic") else event
            for event in events]


def closed_topics(events: list[dict]) -> dict[str, ClosedTopic]:
    """Sujets dont la dernière ligne `sujet` est traite ou sans_suite, avec l'heure de cette ligne."""
    last: dict[str, dict] = {}
    for event in events:
        if event.get("kind") == "sujet" and event.get("topic"):
            last[str(event["topic"])] = event
    closed = {}
    for topic, event in last.items():
        moment = _parse_iso(event.get("t"))
        if event.get("status") in CLOSED_STATUSES and moment is not None:
            closed[topic] = ClosedTopic(str(event.get("title") or ""), str(event.get("summary") or ""), moment)
    return closed


def compact_lines(lines: list[tuple[str, dict | None]], closed: dict[str, ClosedTopic], mapping: dict[str, str],
                  limit: float) -> tuple[list[str], int]:
    """(nouvelles lignes brutes, nombre de lignes `traite` créées) : le détail d'un sujet fermé avant `limit`
    devient UNE ligne `traite`, à l'endroit de sa première ligne dans ce fichier."""
    out: list[str | tuple[str, dict]] = []
    groups: dict[str, dict] = {}
    for raw, event in lines:
        topic = (event.get("topic") or mapping.get(str(event.get("turn") or ""), "")) if event else ""
        info = closed.get(topic) if event and event.get("kind") in RAW_KINDS else None
        if info is None or info.closed_at > limit:
            out.append(raw)
            continue
        if topic not in groups:
            groups[topic] = {"t": event.get("t") or "", "counts": {"demandes": 0, "reponses": 0, "gestes": 0}}
            out.append(("traite", {"topic": topic}))
        counted = COUNTED.get(event.get("kind"))
        if counted:
            groups[topic]["counts"][counted] += 1
    rendered = []
    for item in out:
        if isinstance(item, str):
            rendered.append(item)
            continue
        topic = item[1]["topic"]
        info = closed[topic]
        rendered.append(json.dumps({
            "t": groups[topic]["t"], "kind": "traite", "topic": topic, "src": "compaction",
            "title": _cut(privacy.redact(info.title), 60), "summary": _cut(privacy.redact(info.summary), 300),
            "counts": groups[topic]["counts"]}, ensure_ascii=False))
    return rendered, len(groups)


def _file_age_days(path: Path, now: float) -> int | None:
    match = DAY_FILE.fullmatch(path.name)
    if not match:
        return None
    try:
        day = time.mktime((int(match.group(1)), int(match.group(2)), int(match.group(3)), 12, 0, 0, 0, 0, -1))
    except (OverflowError, ValueError):
        return None
    today = time.localtime(now)
    noon = time.mktime((today.tm_year, today.tm_mon, today.tm_mday, 12, 0, 0, 0, 0, -1))
    return round((noon - day) / DAY_S)


def _maintain_locked(directory: Path, now: float, days: int, raw_days: int) -> dict:
    if not directory.is_dir():
        return {"deleted": 0, "compacted": 0}
    files = sorted(path for path in directory.iterdir() if DAY_FILE.fullmatch(path.name))
    deleted = 0
    kept = []
    for path in files:
        age = _file_age_days(path, now)
        if age is not None and age > days:
            try:
                path.unlink()
                deleted += 1
            except OSError as error:
                log.warning("journal : suppression impossible (%s)", type(error).__name__)
            continue
        kept.append(path)
    parsed = {}
    for path in kept:
        try:
            parsed[path] = _read(path)
        except (OSError, UnicodeDecodeError) as error:
            log.warning("journal : lecture impossible (%s)", type(error).__name__)
    events = [event for lines in parsed.values() for _, event in lines if event]
    closed, mapping = closed_topics(events), turn_topics(events)
    compacted = 0
    for path, lines in parsed.items():
        rendered, created = compact_lines(lines, closed, mapping, now - raw_days * DAY_S)
        if not created:
            continue
        try:
            privacy.write_atomic(path, "".join(line + "\n" for line in rendered))
            compacted += created
        except OSError as error:
            log.warning("journal : réécriture impossible (%s)", type(error).__name__)
    return {"deleted": deleted, "compacted": compacted}


def _run_jobs(jobs: tuple[Callable[[], object], ...]) -> None:
    """Autres durées de vie (sujets de la mémoire, notes par personne) : une panne n'empêche jamais les suivantes."""
    for job in jobs:
        try:
            job()
        except Exception as error:  # dernier rempart du fil
            log.error("maintenance en échec (%s)", type(error).__name__)


def maintenance_loop(journal_obj: Journal, stop: threading.Event, period_s: float = 6 * 3600,
                     jobs: tuple[Callable[[], object], ...] = ()) -> None:
    """Fil de maintenance : journal, puis `jobs` (autres durées de vie), tout de suite puis toutes les 6 h ; ne meurt
    jamais sur une erreur."""
    while True:
        try:
            result = journal_obj.maintain()
            if result["deleted"] or result["compacted"]:
                log.info("journal : %d fichier(s) supprimé(s), %d sujet(s) compacté(s)",
                         result["deleted"], result["compacted"])
        except Exception as error:  # dernier rempart du fil
            log.error("journal : maintenance en échec (%s)", type(error).__name__)
        _run_jobs(jobs)
        if stop.wait(period_s):
            return
