"""Récolte des SMS ENVOYÉS par l'utilisateur (1.35, décision D3a) : source d'exemples de son style, sur le téléphone.

Lit `phone.sms_list` (moteur du téléphone déjà en place) dans un fil à part : 60 s après le démarrage, puis toutes les
6 h, jamais dans une requête. Seul un SMS de type `sent` est gardé : jamais un SMS reçu, jamais un brouillon ni un
envoi raté. Un code court, un destinataire non numérique (opérateur, groupe) ou un texte que `style.clean_example`
écarte (secret, trop court ou trop long) n'est pas gardé. Les SMS envoyés par Clovis (empreinte `own`) et les SMS déjà
vus (empreinte `seen`) sont écartés. Journal `clovis.style` : nombres seulement.
"""
from __future__ import annotations

import logging
import re
import threading
import time
from typing import Callable, NamedTuple

from . import people, phone, style
from .style_store import StyleStore

log = logging.getLogger("clovis.style")

FIRST_DELAY_S = 60.0
EVERY_S = 6 * 3600.0
READ_LIMIT = 500
MIN_DIGITS = 6
_NUMBER = re.compile(r"\+?[\d\s().-]+")
_STAMP = "%Y-%m-%d %H:%M:%S"


class Candidate(NamedTuple):
    register: str      # registre ou "" (personne du carnet sans registre)
    text: str
    pkey: str
    ts: float
    fp: str


def sent_rows(rows: object) -> list[dict]:
    """Les SMS de type `sent` seulement (comparaison exacte), du plus ancien au plus récent tels que rendus."""
    return [r for r in rows if isinstance(r, dict) and str(r.get("type") or "").strip().lower() == "sent"] \
        if isinstance(rows, list) else []


def recipient(row: dict) -> str:
    """Numéro du destinataire ("" si ce n'est pas un numéro de 6 chiffres au moins)."""
    for key in ("address", "number"):
        value = str(row.get(key) or "").strip()
        if value and _NUMBER.fullmatch(value) and len(re.sub(r"\D", "", value)) >= MIN_DIGITS:
            return value
    return ""


def moment_of(row: dict, default: float) -> float:
    try:
        return time.mktime(time.strptime(str(row.get("received") or ""), _STAMP))
    except (ValueError, OverflowError):
        return default


def candidates(rows: object, book: list[dict] | None, store: StyleStore, now: float = 0.0) -> tuple[list[Candidate], list[str]]:
    """(exemples à garder, empreintes vues). Pas d'écriture ici."""
    found: list[Candidate] = []
    seen: list[str] = []
    done: set[str] = set()
    seen_before, own = store.seen_set(), store.own_set()
    for row in sent_rows(rows):
        number = recipient(row)
        body = str(row.get("body") or "")
        if not number or not body.strip():
            continue
        fp = style.fingerprint(style.digits9(number), body)
        if fp in done or fp in seen_before:
            continue
        done.add(fp)
        seen.append(fp)   # aussi un SMS de Clovis (`own`) : vu une fois, il n'est plus jamais repris
        if style.fingerprint("", body) in own:
            continue
        text = style.clean_example(body)
        if text is None:
            continue
        identity = people.resolve("", number, "tel", book or None)
        pkey = style.person_key(identity, number)
        register = (store.register_of(pkey) or style.UNSORTED) if identity.known else "inconnu"
        found.append(Candidate(register, text, pkey, moment_of(row, now), fp))
    return found, seen


def harvest_once(store: StyleStore, book: Callable[[], list[dict]] | None = None,
                 clock: Callable[[], float] = time.time) -> tuple[int, int, int] | None:
    """Une lecture : (SMS envoyés lus, exemples gardés, personnes) ou None (style coupé, lecture impossible)."""
    if not store.enabled():
        return None
    try:
        rows = phone.sms_list(READ_LIMIT)
    except (phone.PhoneError, OSError, ValueError) as error:
        log.warning("style : lecture impossible (%s)", type(error).__name__)
        return None
    try:
        contacts = list(book() or []) if book is not None else []
    except Exception as error:   # carnet illisible : les personnes sont alors jugées hors carnet
        log.warning("style : carnet illisible (%s)", type(error).__name__)
        contacts = []
    found, seen = candidates(rows, contacts, store, clock())
    kept = store.add_many([(c.register, c.text, "sms", c.pkey, c.ts) for c in found])
    store.mark_seen(seen)
    sent = len(sent_rows(rows))
    people_count = len({c.pkey for c in found})
    store.note_harvest(sent, kept)
    log.info("style : %d SMS envoyés lus, %d exemples gardés, %d personnes", sent, kept, people_count)
    return sent, kept, people_count


def loop(store: StyleStore, stop: threading.Event, book: Callable[[], list[dict]] | None = None,
         clock: Callable[[], float] = time.time, first_s: float = FIRST_DELAY_S, every_s: float = EVERY_S) -> None:
    """Fil de récolte : première lecture `first_s` après le départ, puis toutes les `every_s`. S'arrête avec `stop`."""
    wait = first_s
    while not stop.wait(wait):
        try:
            harvest_once(store, book, clock)
        except Exception as error:   # le fil ne doit jamais mourir : une ligne, on retente à l'échéance suivante
            log.error("style : récolte en échec (%s)", type(error).__name__)
        wait = every_s
