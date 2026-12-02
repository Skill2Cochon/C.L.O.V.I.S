"""Apprentissage seul du portrait d'écriture (1.63) : un fil à part, jamais dans une requête.

Le premier passage a lieu 3 minutes après le démarrage s'il n'y a aucun portrait, puis on regarde toutes les heures s'il
faut recalculer : 15 nouveaux exemples rangés, ou 7 jours avec au moins un nouvel exemple. Jamais plus d'un essai par
24 h, un seul calcul à la fois. Pour chaque registre qui a 8 textes ou plus, puis pour le portrait général (tous les textes, rangés ou non) : le profil en chiffres, puis une courte
description écrite par UN appel au modèle sans outil (sortie validée, bornée) ; si l'appel échoue, le portrait reste en
chiffres (repli déterministe). Journal `jarvis.style` : nombres et raisons seulement, jamais un texte ni une ligne.
"""
from __future__ import annotations

import logging
import secrets
import threading
import time
from typing import Callable

from . import llm, style, style_portrait
from .i18n import lang_of
from .style_store import StyleStore

log = logging.getLogger("jarvis.style")

FIRST_DELAY_S = 180.0          # après la première récolte des SMS (60 s)
CHECK_EVERY_S = 3600.0         # on regarde toutes les heures s'il faut recalculer
FRESH_MIN = 15                 # nouveaux exemples rangés depuis le dernier calcul
REFRESH_S = 7 * 24 * 3600.0    # recalcul après 7 jours s'il y a au moins 1 nouvel exemple
TRY_EVERY_S = 24 * 3600.0      # jamais deux essais à moins de 24 h (réussi ou non)
RETRY_WEAK_S = 900.0           # 1.64 : portrait général « en chiffres » (repli) : nouvel essai après 15 min
WEAK_TRIES_MAX = 6             # au plus 6 essais « faibles » de suite, puis la règle de 24 h
CALL_WAIT_S = 45.0             # attente d'une description par le modèle
_RUNNING = threading.Lock()    # un seul calcul à la fois


def due(info: dict, has_portrait: bool, has_material: bool, now: float,
        general_how: str | None = None, has_key: bool = True) -> bool:
    """Faut-il recalculer ? (pure) 1.64 : portrait général « en chiffres », clé présente, moins de 6 essais faibles de
    suite : nouvel essai dès 15 minutes, sans texte nouveau."""
    since = now - float(info.get("try") or 0)
    if general_how == "chiffres" and has_key and has_material and int(info.get("weak") or 0) < WEAK_TRIES_MAX:
        if since >= RETRY_WEAK_S:
            return True
    if since < TRY_EVERY_S:
        return False
    fresh = int(info.get("fresh") or 0)
    if not has_portrait and has_material:
        return True
    return fresh >= FRESH_MIN or (now - float(info.get("at") or 0) >= REFRESH_S and fresh >= 1)


def _call(config: dict, messages: list[dict], box: dict) -> None:
    try:
        box["raw"] = llm.chat_json_config(config, messages, max_tokens=style_portrait.MAX_TOKENS)
    except Exception as error:   # jamais d'exception hors du fil : le type suffit
        box["error"] = type(error).__name__


def _describe(config: dict, texts: list[str], p: style.Profile,
              skip: frozenset[str], register: str = "") -> tuple[tuple[str, ...] | None, str]:
    """(lignes, raison) : `ok`, `sans_cle`, `erreur`, `delai`, `json`, `invalide`."""
    if not llm.has_key(config):
        return None, "sans_cle"
    messages = style_portrait.build_messages(texts, style.profile_line(p), secrets.token_hex(4), lang_of(config))
    box: dict = {}
    worker = threading.Thread(target=_call, args=(config, messages, box), daemon=True, name="jarvis-style-portrait")
    try:
        worker.start()
    except RuntimeError:
        return None, "erreur"
    worker.join(CALL_WAIT_S)
    if worker.is_alive():
        return None, "delai"
    if "error" in box:
        log.warning("style : appel du portrait en échec (%s)", box["error"])
        return None, "erreur"
    lines = style_portrait.parse(box.get("raw"))
    if lines is None:
        return None, "json"
    clean, given, summary = style_portrait.validate_report(lines, texts, skip)
    if not clean:
        log.info("style : portrait refusé (%s)", summary)
        return None, "invalide"
    log.info("style : portrait %s, %d lignes gardées sur %d",
             "général" if register == style_portrait.GENERAL else "de registre", len(clean), given)
    return clean, "ok"


def _config(get_config: Callable[[], dict]) -> dict:
    try:
        config = get_config()
    except Exception as error:
        log.warning("style : configuration illisible (%s)", type(error).__name__)
        return {}
    return config if isinstance(config, dict) else {}


def _contacts(book: Callable[[], list[dict]] | None) -> list[dict]:
    try:
        return list(book() or []) if book is not None else []
    except Exception as error:   # carnet illisible : comme la récolte, on continue sans
        log.warning("style : carnet illisible (%s)", type(error).__name__)
        return []


def _recent(items: list[dict]) -> list[str]:
    return [str(e["t"]) for e in sorted(items, key=lambda e: float(e.get("ts") or 0), reverse=True)]


def _texts(store: StyleStore, register: str) -> list[str]:
    return _recent(store.register_examples(register))


def _all_texts(store: StyleStore) -> list[str]:
    """Tous les textes de l'utilisateur (5 registres et sans registre), les plus récents d'abord."""
    return _recent([e for r in (style.UNSORTED, *style.REGISTERS) for e in store.register_examples(r)])


def _build(store: StyleStore, config: dict, skip: frozenset[str], now: float) -> tuple[dict, int, int]:
    """(portraits, par le modèle, en chiffres). Après un délai, les registres suivants passent en chiffres sans appel."""
    found: dict[str, dict] = {}
    by_model = by_numbers = 0
    stuck = False
    # les 5 registres, puis le portrait général (tous les textes) : mêmes règles, même fil, mêmes délais
    for register in (*style.REGISTERS, style_portrait.GENERAL):
        texts = _all_texts(store) if register == style_portrait.GENERAL else _texts(store, register)
        if len(texts) < style_portrait.MIN_TEXTS:
            continue
        p = style.profile(texts, skip)
        lines, reason = (None, "delai") if stuck else _describe(config, texts, p, skip, register)
        stuck = stuck or reason == "delai"
        how = "modele" if lines else "chiffres"
        if not lines:
            log.info("style : portrait en chiffres (%s)", reason)
            lines = style_portrait.fallback(p)
        by_model += how == "modele"
        by_numbers += how == "chiffres"
        found[register] = {"l": list(lines), "n": len(texts), "at": int(now), "how": how}
    return found, by_model, by_numbers


def learn_once(store: StyleStore, get_config: Callable[[], dict], book: Callable[[], list[dict]] | None = None,
               clock: Callable[[], float] = time.time) -> dict | None:
    """Un calcul si l'échéance est là ; None sinon (style coupé, calcul déjà en cours, pas l'heure, magasin illisible)."""
    if not store.enabled() or not _RUNNING.acquire(blocking=False):
        return None
    try:
        now = clock()
        material = store.total() >= style_portrait.MIN_TEXTS   # le portrait général compte tous les textes
        portraits = store.portraits()
        general = portraits.get(style_portrait.GENERAL) or {}
        config = _config(get_config)
        if not material or not due(store.learn_info(), bool(portraits), material, now,
                                   general.get("how"), llm.has_key(config)):
            return None   # sous 8 textes rien n'est calculable : pas d'essai noté, pas d'attente de 24 h au 8e texte
        gen = store.begin_learn(now)
        if gen is None:
            return None
        started = time.perf_counter()
        found, by_model, by_numbers = _build(store, config, style.name_words(_contacts(book)), now)
        if not store.set_portraits(found, gen):
            return None
        millis = int((time.perf_counter() - started) * 1000)
        registers = sum(1 for key in found if key != style_portrait.GENERAL)
        log.info("style : portraits appris, %d registres, %s portrait général, %d par le modèle, %d en chiffres, %d ms",
                 registers, "un" if style_portrait.GENERAL in found else "pas de", by_model, by_numbers, millis)
        return {"registres": registers, "modele": by_model, "chiffres": by_numbers, "ms": millis}
    finally:
        _RUNNING.release()


def _weak_pending(store: StyleStore, get_config: Callable[[], dict]) -> bool:
    """1.64 : un nouvel essai rapide est possible (général en chiffres, moins de 6 essais faibles, clé présente)."""
    general = store.portraits().get(style_portrait.GENERAL) or {}
    if general.get("how") != "chiffres" or int(store.learn_info().get("weak") or 0) >= WEAK_TRIES_MAX:
        return False
    return llm.has_key(_config(get_config))


def loop(store: StyleStore, stop: threading.Event, get_config: Callable[[], dict],
         book: Callable[[], list[dict]] | None = None, clock: Callable[[], float] = time.time,
         first_s: float = FIRST_DELAY_S, every_s: float = CHECK_EVERY_S) -> None:
    """Fil d'apprentissage : premier passage après `first_s`, puis toutes les `every_s` (toutes les RETRY_WEAK_S au
    plus tant qu'un essai rapide est possible, sinon l'attente d'une heure annulerait les 15 min). S'arrête avec `stop`."""
    wait = first_s
    while not stop.wait(wait):
        wait = every_s
        try:
            learn_once(store, get_config, book, clock)
            if _weak_pending(store, get_config):
                wait = min(every_s, RETRY_WEAK_S)
        except Exception as error:   # le fil ne doit jamais mourir
            log.error("style : apprentissage en échec (%s)", type(error).__name__)
