"""Magasin du style d'écriture (1.35) : `~/.clovis/style.json`, droits 600, réécriture atomique, relu à chaque opération.

Même mécanique que `notes.NotesStore`. Contenu : exemples par registre (60 au plus chacun), exemples d'une personne du
carnet sans registre (`unsorted`, 200), table personne -> registre (500), questions de registre posées (24 h), empreintes
des SMS envoyés par Clovis (`own`, 90 jours : jamais récoltés) et des SMS déjà vus par la récolte (`seen`).
Aucun nom : les personnes sont des clés hachées (`style.person_key`). Un fichier illisible ou trop gros est traité comme
vide et n'est JAMAIS réécrit. Trop gros à l'écriture : on retire d'abord les plus anciens exemples `sms`, sinon on refuse.
"""
from __future__ import annotations

import json
import logging
import threading
import time
from pathlib import Path
from typing import Callable, Iterable

from . import policy, privacy, style, style_portrait

log = logging.getLogger("clovis.style")

SEEN_MAX = 2000
OWN_MAX = 1000
OWN_LIFE_S = 90 * 24 * 3600.0   # au moins la fenêtre de lecture des SMS (500 derniers)
ASKED_MAX = 500
UNSORTED_KEY = "unsorted"
Add = tuple[str, str, str, str, float]   # (registre ou "" = sans registre, texte, source, clé de personne, instant)


def _empty() -> dict:
    return {"version": 1, "examples": {r: [] for r in style.REGISTERS}, "unsorted": [], "people": {}, "asked": {},
            "own": [], "seen": [], "harvest": {"at": 0, "read": 0, "kept": 0}, "portraits": {}, "learn": _empty_learn()}


def _empty_learn() -> dict:
    return {"at": 0, "try": 0, "fresh": 0, "gen": 0, "weak": 0}


def _num(value: object) -> bool:
    return isinstance(value, (int, float)) and not isinstance(value, bool) and value == value and abs(value) < 1e15


def _int(value: object) -> int:
    return int(value) if _num(value) else 0


def _valid_example(item: object) -> bool:
    return (isinstance(item, dict) and isinstance(item.get("t"), str) and item.get("s") in style.SOURCES
            and isinstance(item.get("p", ""), str) and _num(item.get("ts", 0)))


def _normalized(raw: object) -> dict | None:
    """Contenu relu et nettoyé (les entrées de mauvaise forme sont ignorées) ; None si ce n'est pas un objet."""
    if not isinstance(raw, dict):
        return None
    data = _empty()
    examples = raw.get("examples")
    for register in style.REGISTERS:
        items = examples.get(register) if isinstance(examples, dict) else None
        data["examples"][register] = [e for e in items if _valid_example(e)] if isinstance(items, list) else []
    unsorted = raw.get("unsorted")
    data["unsorted"] = [e for e in unsorted if _valid_example(e)] if isinstance(unsorted, list) else []
    people = raw.get("people")
    data["people"] = {k: {"r": v["r"], "ts": v["ts"] if _num(v.get("ts")) else 0} for k, v in people.items()
                      if isinstance(v, dict) and v.get("r") in style.REGISTERS} if isinstance(people, dict) else {}
    asked = raw.get("asked")
    data["asked"] = {k: v for k, v in asked.items() if _num(v)} if isinstance(asked, dict) else {}
    own = raw.get("own")
    data["own"] = [o for o in own if isinstance(o, dict) and isinstance(o.get("f"), str) and _num(o.get("ts"))] \
        if isinstance(own, list) else []
    seen = raw.get("seen")
    data["seen"] = [s for s in seen if isinstance(s, str)] if isinstance(seen, list) else []
    harvest = raw.get("harvest")
    if isinstance(harvest, dict):
        data["harvest"] = {k: _int(harvest.get(k)) for k in ("at", "read", "kept")}
    data["portraits"] = style_portrait.normalize_portraits(raw.get("portraits"))
    learn = raw.get("learn")
    if isinstance(learn, dict):
        data["learn"] = {k: _int(learn.get(k)) for k in ("at", "try", "fresh", "gen", "weak")}
    return data


def _bucket(data: dict, register: str) -> list:
    return data["unsorted"] if register == style.UNSORTED else data["examples"][register]


def _cap(register: str) -> int:
    return style.UNSORTED_MAX if register == style.UNSORTED else style.PER_REGISTER_MAX


def _oldest(items: list, only_not_manual: bool) -> int:
    """Indice du plus ancien exemple (non écrit à la main si demandé) ; -1 s'il n'y en a pas."""
    pool = [(float(e.get("ts") or 0), i) for i, e in enumerate(items) if not (only_not_manual and e.get("s") == "manuel")]
    return min(pool)[1] if pool else -1


def _drop_oldest_of(data: dict, pkey: str) -> None:
    """Fait sortir le plus ancien exemple de la personne (tous seaux confondus)."""
    found = [(float(e.get("ts") or 0), name, i) for name, items in _buckets(data) for i, e in enumerate(items)
             if e.get("p") == pkey]
    if found:
        _, name, i = min(found)
        del _bucket(data, name)[i]


def _buckets(data: dict) -> list[tuple[str, list]]:
    return [(style.UNSORTED, data["unsorted"]), *((r, data["examples"][r]) for r in style.REGISTERS)]


def _insert(data: dict, register: str, text: str, source: str, pkey: str, moment: float) -> bool:
    """Ajoute un exemple dans `data` (copie de travail). Faux : texte écarté, doublon, seau plein de textes manuels."""
    if register != style.UNSORTED and register not in style.REGISTERS or source not in style.SOURCES:
        return False
    clean = style.clean_example(text)
    items = _bucket(data, register)
    if clean is None or any(style.fingerprint("", e["t"]) == style.fingerprint("", clean) for e in items):
        return False
    if pkey and sum(1 for _, b in _buckets(data) for e in b if e.get("p") == pkey) >= style.PER_PERSON_MAX:
        _drop_oldest_of(data, pkey)
    if len(items) >= _cap(register):
        victim = _oldest(items, only_not_manual=source != "manuel")
        if victim < 0:
            return False
        del items[victim]
    items.append({"t": clean, "s": source, "p": pkey, "ts": int(moment)})
    return True


def _trim_people(data: dict) -> None:
    people = data["people"]
    while len(people) > style.PEOPLE_MAX:
        oldest = min(people, key=lambda k: float(people[k].get("ts") or 0))
        del people[oldest]


class StyleStore:
    """Exemples de la façon d'écrire de l'utilisateur, sur disque ; chaque écriture relit le fichier."""

    def __init__(self, path: Path, get_config: Callable[[], dict], clock: Callable[[], float] = time.time) -> None:
        self._path = Path(path)
        self._get_config = get_config
        self._clock = clock
        self._lock = threading.Lock()

    # ------------------------------------------------------------ réglages
    def mode(self) -> str:
        try:
            config = self._get_config()
        except Exception as error:  # configuration illisible : fonction coupée plutôt qu'une erreur
            log.warning("style : configuration illisible (%s)", type(error).__name__)
            return "off"
        return str(policy.setting(config if isinstance(config, dict) else {}, "style_mode"))

    def enabled(self) -> bool:
        return self.mode() != "off"

    # ------------------------------------------------------------ disque
    def _load(self) -> dict | None:
        """Contenu (vide si le fichier n'existe pas) ; None s'il est illisible ou trop gros (jamais réécrit)."""
        try:
            if not self._path.exists():
                return _empty()
            if self._path.stat().st_size > style.FILE_MAX:
                return None
            return _normalized(json.loads(self._path.read_text(encoding="utf-8")))
        except Exception as error:   # fichier mal formé quel qu'il soit : traité comme vide, jamais réécrit
            log.warning("style : fichier illisible (%s)", type(error).__name__)
            return None

    def _view(self) -> dict:
        return self._load() or _empty()

    def _save(self, data: dict) -> bool:
        data = {**data, "seen": data["seen"][-SEEN_MAX:], "own": data["own"][-OWN_MAX:]}
        text = json.dumps(data, ensure_ascii=False, separators=(",", ":"))
        while len(text.encode("utf-8")) > style.FILE_MAX:
            sms = [(float(e.get("ts") or 0), name, i) for name, items in _buckets(data) for i, e in enumerate(items)
                   if e.get("s") == "sms"]
            if not sms:
                log.warning("style : fichier trop gros, rien n'a été écrit")
                return False
            _, name, i = min(sms)
            del _bucket(data, name)[i]
            text = json.dumps(data, ensure_ascii=False, separators=(",", ":"))
        try:
            privacy.write_atomic(self._path, text)
            return True
        except OSError as error:
            log.warning("style : fichier non écrit (%s)", type(error).__name__)
            return False

    def _change(self, edit: Callable[[dict], object]) -> object:
        """Relit, applique `edit(copie)` sous le verrou puis réécrit ; None si le fichier est illisible ou non écrit."""
        with self._lock:
            data = self._load()
            if data is None:
                return None
            result = edit(data)
            return result if self._save(data) else None

    # ------------------------------------------------------------ lecture
    def total(self) -> int:
        data = self._view()
        return len(data["unsorted"]) + sum(len(v) for v in data["examples"].values())

    def person_count(self) -> int:
        return len(self._view()["people"])

    def register_of(self, pkey: str) -> str:
        entry = self._view()["people"].get(pkey)
        return str(entry["r"]) if entry else ""

    def person_examples(self, pkey: str) -> list[dict]:
        data = self._view()
        return [dict(e) for _, items in _buckets(data) for e in items if pkey and e.get("p") == pkey]

    def register_examples(self, register: str) -> list[dict]:
        data = self._view()   # `unsorted` : les textes d'une personne sans registre
        return [dict(e) for e in (data["unsorted"] if register == style.UNSORTED else data["examples"].get(register, []))]

    def asked_recently(self, pkey: str) -> bool:
        moment = self._view()["asked"].get(pkey)
        return moment is not None and self._clock() - float(moment) < style.ASK_EVERY_S

    def own_set(self) -> frozenset:
        """Empreintes des SMS envoyés par Clovis depuis moins de 7 jours."""
        now = self._clock()
        return frozenset(o["f"] for o in self._view()["own"] if now - float(o.get("ts") or 0) < OWN_LIFE_S)

    def seen_set(self) -> frozenset:
        return frozenset(self._view()["seen"])

    def is_own(self, fp: str) -> bool:
        return fp in self.own_set()

    def seen(self, fp: str) -> bool:
        return fp in self.seen_set()

    def counts(self) -> dict:
        data = self._view()
        return {r: {"total": len(data["examples"][r]),
                    **{s: sum(1 for e in data["examples"][r] if e.get("s") == s) for s in style.SOURCES}}
                for r in style.REGISTERS}

    def manual(self) -> dict:
        data = self._view()
        return {r: [e["t"] for e in data["examples"][r] if e.get("s") == "manuel"] for r in style.REGISTERS}

    def portraits(self) -> dict[str, dict]:
        return {r: {**e, "l": list(e["l"])} for r, e in self._view()["portraits"].items()}

    def portrait_text(self, register: str) -> str:
        """Lignes du portrait d'un registre, jointes par « / » (600 caractères au plus) ; "" sans portrait."""
        entry = self._view()["portraits"].get(register)
        return " / ".join(entry["l"])[:style_portrait.PROMPT_MAX] if entry else ""

    def portrait_for(self, registered: str, fallback: str = "inconnu") -> str:
        """Portrait de réécriture : registre de la personne (`registered`), SINON le général, SINON `fallback` ; "" si aucun."""
        found = self._view()["portraits"]
        for key in (registered, style_portrait.GENERAL, fallback):
            if key and key in found:
                return " / ".join(found[key]["l"])[:style_portrait.PROMPT_MAX]
        return ""

    def learn_info(self) -> dict:
        return dict(self._view()["learn"])

    def harvest_info(self) -> dict:
        return dict(self._view()["harvest"])

    # ------------------------------------------------------------ écriture
    def add(self, register: str, text: str, source: str, pkey: str = "") -> bool:
        """Un exemple ("" = sans registre). Faux : écarté (bornes, secret), doublon, ou fichier non écrit."""
        return self.add_many([(register, text, source, pkey, self._clock())]) > 0

    def add_many(self, items: Iterable[Add]) -> int:
        """Plusieurs exemples en une seule écriture ; rend le nombre gardé."""
        batch = list(items)
        if not batch:
            return 0
        def edit(data: dict) -> int:
            kept = 0
            for item in batch:
                if _insert(data, *item[:4], item[4]):
                    kept += 1
                    data["learn"]["fresh"] += 1   # 1.63 : un texte non rangé nourrit le portrait général
            return kept
        return int(self._change(edit) or 0)

    def set_register(self, pkey: str, register: str) -> bool:
        """Classe une personne ; ses exemples sans registre passent dans celui-ci."""
        if register not in style.REGISTERS or not pkey:
            return False

        def edit(data: dict) -> bool:
            data["people"][pkey] = {"r": register, "ts": int(self._clock())}
            _trim_people(data)
            moving = [e for e in data["unsorted"] if e.get("p") == pkey]
            data["unsorted"] = [e for e in data["unsorted"] if e.get("p") != pkey]
            for e in sorted(moving, key=lambda e: float(e.get("ts") or 0)):
                if _insert(data, register, e["t"], e["s"], pkey, float(e.get("ts") or 0)):
                    data["learn"]["fresh"] += 1
            return True
        return bool(self._change(edit))

    def mark_asked(self, pkey: str) -> bool:
        def edit(data: dict) -> bool:
            now = self._clock()
            fresh = {k: v for k, v in data["asked"].items() if now - float(v) < style.ASK_EVERY_S}
            data["asked"] = dict(sorted({**fresh, pkey: int(now)}.items(), key=lambda kv: kv[1])[-ASKED_MAX:])
            return True
        return bool(self._change(edit))

    def mark_own(self, fp: str) -> bool:
        def edit(data: dict) -> bool:
            now = self._clock()
            kept = [o for o in data["own"] if now - float(o.get("ts") or 0) < OWN_LIFE_S and o["f"] != fp]
            data["own"] = [*kept, {"f": fp, "ts": int(now)}][-OWN_MAX:]
            return True
        return bool(self._change(edit))

    def mark_seen(self, fps: Iterable[str]) -> bool:
        wanted = list(fps)

        def edit(data: dict) -> bool:
            known = set(data["seen"])
            data["seen"] = [*data["seen"], *[f for f in dict.fromkeys(wanted) if f not in known]][-SEEN_MAX:]
            return True
        return bool(self._change(edit))

    def replace_manual(self, register: str, texts: list[str]) -> tuple[int, int]:
        """Remplace les exemples écrits à la main d'un registre ; rend (gardés, refusés)."""
        if register not in style.REGISTERS:
            return 0, len(texts)

        def edit(data: dict) -> tuple[int, int]:
            data["examples"][register] = [e for e in data["examples"][register] if e.get("s") != "manuel"]
            kept = sum(_insert(data, register, t, "manuel", "", self._clock() + i) for i, t in enumerate(texts))
            return kept, len(texts) - kept
        return self._change(edit) or (0, len(texts))

    # ------------------------------------------------------------ apprentissage du portrait (1.63)
    def begin_learn(self, now: float) -> int | None:
        """Note le début d'un essai ; rend la génération en cours, ou None si rien n'a pu être écrit."""
        def edit(data: dict) -> int:
            data["learn"]["try"] = int(now)
            return int(data["learn"]["gen"])
        result = self._change(edit)
        return None if result is None else int(result)

    def set_portraits(self, found: dict[str, dict], gen: int) -> bool:
        """Remplace les portraits ; refusé (rien d'écrit) si « Tout oublier » est passé depuis `begin_learn`."""
        def edit(data: dict) -> bool:
            if data["learn"]["gen"] != gen:
                return False
            data["portraits"] = style_portrait.normalize_portraits(found)
            data["learn"]["at"] = int(self._clock())
            data["learn"]["fresh"] = 0
            data["learn"]["weak"] = style_portrait.weak_after(data["learn"]["weak"], data["portraits"])
            return True
        return bool(self._change(edit))

    def _salvage(self) -> dict:
        """Contenu d'un fichier illisible pour « Tout oublier » : ce qui se relit encore (`own`, `seen`, `people`,
        `asked`) est gardé, jamais un exemple ; sinon un fichier vide. La génération saute (un calcul en cours est refusé)."""
        data = _empty()
        try:
            if self._path.stat().st_size <= 8 * style.FILE_MAX:
                found = _normalized(json.loads(self._path.read_text(encoding="utf-8")))
                if found is not None:
                    data = {**data, **{k: found[k] for k in ("people", "asked", "own", "seen", "harvest")}}
        except Exception as error:   # fichier tronqué ou invalide : repart de zéro
            log.warning("style : fichier abîmé, remis à zéro (%s)", type(error).__name__)
        data["learn"]["gen"] = int(self._clock())
        return data

    def forget_all(self) -> bool:
        """Efface exemples et portraits, même si le fichier est abîmé ou trop gros (il est alors remplacé). Garde
        `people`, `asked`, `own`, `seen`, `harvest` quand ils se relisent : un SMS déjà vu n'est pas récolté de nouveau,
        un SMS de Clovis n'est jamais récolté."""
        with self._lock:
            data = self._load()
            if data is None:
                data = self._salvage()
            data["examples"] = {r: [] for r in style.REGISTERS}
            data["unsorted"] = []
            data["portraits"] = {}
            data["learn"] = {**_empty_learn(), "at": int(self._clock()), "gen": data["learn"]["gen"] + 1}
            return self._save(data)

    def unsorted_count(self) -> int:
        """Textes d'une personne du carnet sans registre : ils nourrissent le portrait général, pas un portrait de registre."""
        return len(self._view()["unsorted"])

    def note_harvest(self, read: int, kept: int) -> bool:
        def edit(data: dict) -> bool:
            data["harvest"] = {"at": int(self._clock()), "read": int(read), "kept": int(kept)}
            return True
        return bool(self._change(edit))
