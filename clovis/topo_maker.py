"""Topo autonome (version A) : chef d'orchestre sans audio. Collecte, extraction, écriture, états, un script en mémoire.

Fabrique SUR DEMANDE seulement (route de test de `topo_routes`) : `topo_auto` reste éteint, personne n'entend le script. Le
script (privé : il contient la partie « mails ») reste en mémoire et disparaît au redémarrage ; les faits ne sont jamais écrits
sur disque ; le topo n'entre ni dans la mémoire, ni dans l'historique de conversation. États : idle -> collecting -> writing ->
scripted, ou failed + code (jamais un contenu). Une journée : 2 tentatives au plus, reprise à l'étape atteinte (un script déjà
écrit n'est jamais réécrit), un seul travail à la fois, budget de temps de 10 minutes PAR TENTATIVE (deux au plus), 40 appels
au plus par jour RÉEL (compteur du serveur, `topo_quota`, hors de ce fabricant). `start` travaille dans
un fil d'arrière-plan (la route rend tout de suite) ; `make` est la forme synchrone des bancs. Toute exception inattendue
devient le code `interne` (le nom de sa classe seulement au journal).
Journal (nombres seulement) : « topo auto : collecte (…) » ici, « topo auto : ecriture (…) » dans `topo_script`.
"""
from __future__ import annotations

import logging
import re
import threading
import time
from dataclasses import dataclass, replace
from datetime import date as Date, datetime
from typing import Callable

from . import llm, policy, topo_brief, topo_facts, topo_mail, topo_news, topo_quota, topo_weather
from .i18n import lang_of
from .google_auth import GoogleError
from .topo_extract import WRITE_BUDGET_S, Brief, CallBudget, Chat, extract_one
from .topo_facts import MailPlan
from .topo_mail import MailBatch, read_mails
from .topo_script import Script, write
from .topo_weather import WeatherDay

log = logging.getLogger("clovis.topo")

ATTEMPTS_MAX = 2
BRIEFS_MAX = 3
WINDOW = (5 * 60 + 15, 6 * 60 + 45)   # fenêtre de préparation en charge, heure locale (version B)
ABANDON_HOUR = 12                      # après 12 h, le jour est abandonné (hors demande explicite)
SCRIPTS_KEPT = 2


@dataclass(frozen=True)
class Counts:
    agenda: int = 0
    mails: int = 0
    sensibles: int = 0
    breves: int = 0
    extractions: int = 0
    sources: int = 0          # sources Google lues (agenda, tâches, Gmail)
    sources_ko: int = 0
    meteo: bool = False
    appels: int = 0
    mots: int = 0
    cible: int = 0
    retirees: int = 0
    repliques: int = 0
    peu_de_matiere: bool = False
    repli_format: bool = False   # « débat » sans brève : écrit en « analyse »


@dataclass(frozen=True)
class DayState:
    date: str
    state: str = "idle"       # idle | collecting | writing | scripted | failed
    code: str = ""            # « » ou un code court : jamais un contenu
    attempts: int = 0
    counts: Counts = Counts()


@dataclass(frozen=True)
class Collected:
    meteo: tuple[WeatherDay, ...] | None
    agenda: tuple
    taches: tuple
    plan: MailPlan
    counts: Counts
    breves: tuple[Brief, ...] | None = None
    news: tuple[Brief, ...] = ()


def in_window(now_local: datetime) -> bool:
    minutes = now_local.hour * 60 + now_local.minute
    return WINDOW[0] <= minutes < WINDOW[1]


def abandoned(now_local: datetime) -> bool:
    return now_local.hour >= ABANDON_HOUR


def _sender_key(sender: str) -> str:
    found = re.search(r"<([^<>@\s]+@[^<>\s]+)>\s*$", sender.strip())
    return (found.group(1) if found else sender.strip()).lower()


class TopoMaker:
    """Un exemplaire par serveur. Tout est injectable : transport Google (`auth.fetch`), modèle, météo, carnet, horloges."""

    def __init__(self, auth: object, get_config: Callable[[], dict], chat: Chat | None = None,
                 weather: topo_weather.Transport | None = None, known_sender: Callable[[str], bool] | None = None,
                 contacts_ok: "bool | Callable[[], bool]" = False, has_key: Callable[[dict], bool] | None = None,
                 clock: Callable[[], float] = time.time, mono: Callable[[], float] = time.monotonic,
                 quota: "topo_quota.DayQuota | None" = None,
                 news: topo_news.Transport | None = None) -> None:
        """`contacts_ok` : le carnet est-il lisible ? Une FONCTION est évaluée à chaque collecte (et à chaque lettre candidate) ;
        un booléen reste fixe (bancs). `quota` : le compteur du jour du serveur (défaut : en mémoire, propre à ce fabricant)."""
        self._auth, self._get_config = auth, get_config
        self._chat = chat or llm.chat_json_config
        self._weather, self._news, self._known = weather, news, known_sender or (lambda _sender: False)
        self._contacts_ok = contacts_ok
        self._quota = quota or topo_quota.DayQuota(None, clock)
        self._has_key = has_key or llm.has_key
        self._clock, self._mono = clock, mono
        self._busy = threading.Lock()
        self._days: dict[str, DayState] = {}
        self._collected: dict[str, Collected] = {}
        self._scripts: dict[str, Script] = {}
        self._brief_cards: dict[str, dict] = {}   # 2.10 : cartes visuelles du jour (faits déjà filtrés), même durée de vie que le script
        self._thread: threading.Thread | None = None

    # ------------------------------------------------------------------ lecture de l'état
    def state(self, day: str) -> DayState:
        return self._days.get(day) or DayState(day)

    def view(self, day: str) -> dict:
        """Ce que la route de test rend : l'état et des NOMBRES. Jamais le script, ni un titre, ni un expéditeur."""
        st = self.state(day)
        out = {"state": st.state, "code": st.code, "tentatives": st.attempts, "ecrit": int(day in self._scripts)}
        out.update({key: (int(value) if isinstance(value, bool) else value) for key, value in vars(st.counts).items()})
        return out

    def script_of(self, day: str) -> Script | None:
        """Usage interne (version B). Aucune route ne le rend."""
        return self._scripts.get(day)

    def brief_of(self, day: str) -> "dict | None":
        """Brouillon des cartes du jour (usage interne : le topo du matin en fait le fichier privé). Aucune route ne le rend."""
        return self._brief_cards.get(day)

    def clear(self) -> None:
        self._days.clear(), self._collected.clear(), self._scripts.clear(), self._brief_cards.clear()

    def forget(self, day: str) -> None:
        """Oublie le script/état d'une journée (ex. passage du secours local solo vers un vrai topo Gemini)."""
        self._days.pop(day, None)
        self._collected.pop(day, None)
        self._scripts.pop(day, None)
        self._brief_cards.pop(day, None)

    # ------------------------------------------------------------------ fabrication
    def make(self, day: Date, city: str = "", now_local: datetime | None = None, excluded: tuple[str, ...] = (),
             mode: str = "duo", on_demand: bool = True, format: str = "analyse", length: str = "defaut") -> DayState:
        """Fabrique le script du jour, ICI (forme synchrone). Rend l'état ; `code` vaut `en_cours` si une fabrication tourne déjà."""
        key = day.isoformat()
        if not self._busy.acquire(blocking=False):
            return replace(self.state(key), code="en_cours")
        try:
            return self._run(day, key, city, now_local or datetime.fromtimestamp(self._clock()).astimezone(),
                             tuple(excluded), "solo" if mode == "solo" else "duo", on_demand, format, length)
        finally:
            self._busy.release()

    def start(self, day: Date, city: str = "", now_local: datetime | None = None, excluded: tuple[str, ...] = (),
              mode: str = "duo", on_demand: bool = True, format: str = "analyse", length: str = "defaut") -> tuple[str, DayState]:
        """Lance la fabrication dans un fil d'arrière-plan et rend tout de suite (« started » | « busy » | « done », état).
        « done » : rien à faire (script déjà écrit, ou 2 tentatives déjà prises). Le verrou reste tenu jusqu'à la fin du fil."""
        key = day.isoformat()
        if not self._busy.acquire(blocking=False):
            return "busy", replace(self.state(key), code="en_cours")
        st = self.state(key)
        if key in self._scripts or st.attempts >= ATTEMPTS_MAX:
            self._busy.release()
            return "done", replace(st, code="" if key in self._scripts else "tentatives")
        args = (day, key, city, now_local or datetime.fromtimestamp(self._clock()).astimezone(), tuple(excluded),
                "solo" if mode == "solo" else "duo", on_demand, format, length)

        def work() -> None:
            try:
                self._run(*args)
            finally:
                self._busy.release()
        self._thread = threading.Thread(target=work, name="topo-auto", daemon=True)
        self._thread.start()
        return "started", st

    def join(self, timeout: float | None = None) -> None:
        """Attend la fin du fil d'arrière-plan en cours (bancs)."""
        thread = self._thread
        if thread is not None:
            thread.join(timeout)

    def _set(self, key: str, **fields: object) -> DayState:
        st = replace(self.state(key), **fields)
        self._days[key] = st
        return st

    def _fail(self, key: str, code: str, **fields: object) -> DayState:
        log.info("topo auto : echec (%s)", code)
        if self.state(key).attempts >= ATTEMPTS_MAX:
            self._collected.pop(key, None)   # jour perdu : les corps de lettres ne restent pas en mémoire
        return self._set(key, state="failed", code=code, **fields)

    def _config(self) -> dict:
        try:
            config = self._get_config()
        except Exception:  # noqa: BLE001
            return {}
        return config if isinstance(config, dict) else {}

    def _run(self, day: Date, key: str, city: str, now: datetime, excluded: tuple[str, ...], mode: str,
             on_demand: bool, format: str = "analyse", length: str = "defaut") -> DayState:
        """Une tentative, sans jamais laisser sortir d'exception : l'imprévu devient `interne` (classe seulement au journal)."""
        for old in [k for k in self._collected if k < key]:
            self._collected.pop(old, None)   # une date passée n'a plus rien à reprendre
        try:
            return self._attempt(day, key, city, now, excluded, mode, on_demand, format, length)
        except Exception as error:  # noqa: BLE001
            log.warning("topo auto : erreur interne (%s)", type(error).__name__)
            return self._fail(key, "interne")

    def _attempt(self, day: Date, key: str, city: str, now: datetime, excluded: tuple[str, ...], mode: str,
                 on_demand: bool, format: str = "analyse", length: str = "defaut") -> DayState:
        st = self.state(key)
        if key in self._scripts:
            return st   # script déjà écrit : jamais réécrit
        if st.attempts >= ATTEMPTS_MAX:
            return replace(st, code="tentatives")
        if not on_demand and abandoned(now):
            return self._fail(key, "abandonne")
        config = self._config()
        try:
            connected = bool(self._auth.connected())
        except Exception:  # noqa: BLE001
            connected = False
        if not connected:   # un préalable manquant ne consomme pas une tentative
            return self._fail(key, "non_relie")
        if not self._has_key(config):
            return self._fail(key, "pas_de_cle")
        self._set(key, attempts=st.attempts + 1, code="")
        budget = CallBudget(self._mono, time_s=WRITE_BUDGET_S, reserve=self._quota.reserve)   # 600 s PAR tentative
        collected = self._collected.get(key)
        if collected is None:
            self._set(key, state="collecting")
            collected = self._collect(day, config, city, excluded)
            self._collected[key] = collected
        if collected.counts.sources and collected.counts.sources_ko >= collected.counts.sources:
            return self._fail(key, "google", counts=collected.counts)   # chaque source lue a échoué : pas de faux topo
        self._set(key, state="writing", counts=collected.counts)
        if collected.breves is None:
            collected = replace(collected, breves=(*self._briefs(collected.plan, config, budget), *collected.news))
            self._collected[key] = collected
        counts = replace(collected.counts, breves=len(collected.breves or ()))
        log.info("topo auto : collecte (agenda %d, mails %d, sensibles %d, breves %d, meteo %s)", counts.agenda,
                 counts.mails, counts.sensibles, counts.breves, "oui" if counts.meteo else "non")
        loc = lang_of(config)
        facts = topo_facts.build_facts(day, collected.meteo, collected.agenda, collected.taches,
                                       collected.breves or (), mode, format, length, lang=loc)
        result = write(facts, topo_facts.compose_mails(collected.plan, facts.mode, lang=loc), self._chat, config, budget)
        counts = replace(counts, extractions=budget.extract, appels=result.stats.appels, mots=result.stats.mots,
                         cible=result.stats.cible, retirees=result.stats.retirees, repliques=result.stats.repliques,
                         peu_de_matiere=result.stats.peu_de_matiere, repli_format=result.stats.repli_format)
        if result.script is None:
            return self._fail(key, result.error or "ecriture", counts=counts)
        self._scripts[key] = replace(
            result.script,
            mails=len(collected.plan.lines) + collected.plan.sensibles,
            mail_lines=topo_facts.compose_important_mails(collected.plan, facts.mode, lang=loc),
        )
        self._brief_cards[key] = topo_brief.snapshot_from_collected(
            day, facts, collected.plan, loc, include_mails=(policy.setting(config, "topo_mails") == "on"))
        self._collected.pop(key, None)   # les faits et les corps de mails ne restent pas en mémoire une fois le script écrit
        for old in sorted(self._scripts)[:-SCRIPTS_KEPT]:
            self._scripts.pop(old, None)
            self._brief_cards.pop(old, None)
        return self._set(key, state="scripted", code="", counts=counts)

    # ------------------------------------------------------------------ étapes
    def _collect(self, day: Date, config: dict, city: str, excluded: tuple[str, ...]) -> Collected:
        allowed = topo_facts.sources(config, self._auth)
        agenda, tasks, plan, ko = (), (), MailPlan(), 0
        if allowed.calendar:
            try:
                agenda = topo_facts.collect_agenda(self._auth, day, excluded)
            except GoogleError:
                ko += 1
        if allowed.tasks:
            try:
                tasks = topo_facts.collect_tasks(self._auth, excluded)
            except GoogleError:
                ko += 1
        if allowed.gmail:   # Gmail décoché ou droit absent : aucune lecture, aucun mail, aucune newsletter
            contacts = self._contacts_ok if topo_mail.contacts_readable(self._contacts_ok) else False   # relu à CHAQUE collecte

            def sensitive(mail: topo_mail.RawMail) -> bool:
                return topo_facts.is_sensitive(mail.subject, mail.body, sender=mail.sender, excluded=excluded)
            batch = read_mails(self._auth, self._known, contacts, sensitive, datetime.fromtimestamp(self._clock()).date())
            ko += 1 if batch.error else 0
            plan = topo_facts.split_mails(batch if not batch.error else MailBatch(), excluded)
        meteo = topo_weather.forecast(city, self._weather, lang_of(config)) if city else None
        topics = tuple(policy.setting(config, "topo_news_topics"))
        queries = policy.setting(config, "topo_news_queries")
        query_briefs = topo_news.collect_queries(queries, lang=lang_of(config), excluded=excluded, transport=self._news) if queries else ()
        topic_briefs = topo_news.collect(topics, lang=lang_of(config), excluded=excluded, transport=self._news) if topics else ()
        news_briefs = (*query_briefs, *topic_briefs)[:topo_news.TOTAL_MAX]
        counts = Counts(agenda=len(agenda), mails=len(plan.lines), sensibles=plan.sensibles,
                        sources=sum((allowed.calendar, allowed.tasks, allowed.gmail)), sources_ko=ko, meteo=meteo is not None)
        return Collected(meteo, agenda, tasks, plan, counts, news=news_briefs)

    def _briefs(self, plan: MailPlan, config: dict, budget: CallBudget) -> tuple[Brief, ...]:
        """Une extraction isolée par newsletter, une par expéditeur, les plus récentes d'abord ; 3 brèves au plus."""
        briefs, senders = [], set()
        for mail in plan.newsletters:
            key = _sender_key(mail.sender)
            if len(briefs) >= BRIEFS_MAX or key in senders or not budget.allow("extract"):
                continue
            senders.add(key)
            outcome = extract_one(self._chat, config, topo_facts.display_name(mail.sender),
                                  f"{mail.subject}\n{mail.body}", budget)
            if outcome.brief is not None:
                link = topo_facts._mail_link(mail.id)   # 2.10 : lien Gmail de la lettre, pour la carte (jamais envoyé au modèle)
                briefs.append(replace(outcome.brief, url=link) if link else outcome.brief)
            elif outcome.reason in ("modele", "budget"):
                break
        return tuple(briefs)
