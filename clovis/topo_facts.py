"""Topo autonome (version A) : faits du matin, filtre sensible FR / NL / EN, partie « mails du jour » composée par le CODE.

Données gelées (dataclasses). Règle d'or (cahier § 6, § 10) : AUCUN texte de mail personnel ne part au modèle. Les mails de
personnes sont filtrés ici (expéditeur, domaine, objet ET corps lu localement), puis ceux qui restent sont dits par le code
dans des phrases fixes (`compose_mails`) ; un mail sensible devient seulement un nombre (« un mail t'attend »). Les titres
d'agenda et de tâches passent par le même filtre avant tout envoi au modèle : « un rendez-vous à 10 h », « une tâche à faire ».
Journal : des nombres seulement (le journal de collecte est écrit par `topo_maker`).
"""
from __future__ import annotations

import re
from dataclasses import dataclass
from datetime import date as Date, timedelta
from typing import Iterable

from . import gcal, gtasks, notif_levels, policy, topo_formats
from .copilot_analysis import neutralize
from .google_auth import GoogleAuth
from .topo_extract import Brief, starts_with_order, strip_tokens
from .topo_mail import MailBatch, RawMail
from .topo_weather import WeatherDay

GMAIL_PACKAGE, CALENDAR_PACKAGE = "com.google.android.gm", "com.google.android.calendar"
MAIL_LINES_MAX = 5
AGENDA_MAX, TASKS_MAX = 30, 10
MATTER_FLOOR = 300          # sous ce nombre de mots de matière : « Peu de choses ce matin »
WORDS_PER_FACT = 4          # mots dits par mot de matière (cahier § 19.2)
# Tons permis pour une réplique (liste fermée) : tout autre mot devient « neutre ». Le moteur audio les traduit en style.
TONES = ("neutre", "chaleureux", "curieux", "pensif", "amuse", "surpris", "sceptique", "enthousiaste", "rassurant", "serieux")
JOURS = ("lundi", "mardi", "mercredi", "jeudi", "vendredi", "samedi", "dimanche")
JOURS_EN = ("Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday")
REACTIONS = ("D'accord, merci.", "Noté.", "Je vois.", "Très bien.", "Merci de me le dire.")
REACTIONS_EN = ("Understood, thank you.", "Noted.", "I see.", "Very well.", "Thank you for letting me know.")
# Termes sensibles propres au topo (sans accents) : un terme de 5 caractères ou plus est cherché dans le texte, un terme plus
# court comme début de mot. `policy.looks_sensitive_message` ajoute codes, mots de passe, IBAN, virements, banques.
# Relecture 04 (constat 1) : lexique juridique FR / NL / EN complété (une fuite est critique).
SENSITIVE_TERMS = tuple("""avocat avocate maitre litige tribunal huissier medecin docteur hopital sante mutuelle mutualite
banque bancaire divorce impot advocaat geschil rechtbank deurwaarder arts dokter gezondheid ziekenfonds ziekenhuis bank
echtscheiding belasting advocaten advocatuur ziekenhuizen lawyer attorney solicitor lawsuit litigation dispute subpoena bailiff doctor physician hospital
medical divorce
cabinet conclusions audience procedure juridique jugement plainte notaire notaris assignation greffier greffe mtre
meester dagvaarding vonnis juridisch gerechtelijk gerechtshof rechter klacht notariskantoor
counsel judge hearing complaint paralegal plaintiff defendant verdict""".split())
# Mots ENTIERS (un mot courant les contient : « courte », « illégal », « merci » ne sont pas visés) et expressions.
SENSITIVE_WORDS = frozenset({"mr", "court", "legal", "juge", "juges"})
SENSITIVE_PHRASES = ("partie adverse", "mise en demeure")
_TITLE = re.compile(r"(?<![\w'’])(?:Me|ME|Mtre)\.?\s+(?=[A-ZÀ-ÝÉ])")   # « Me Dupont » (titre), jamais le pronom « me »


@dataclass(frozen=True)
class Replique:
    n: int
    partie: str
    qui: str
    texte: str
    ton: str = "neutre"


@dataclass(frozen=True)
class AgendaItem:
    jour: str
    debut: str
    fin: str
    titre: str


@dataclass(frozen=True)
class TaskItem:
    titre: str
    echeance: str


@dataclass(frozen=True)
class MailLine:
    de: str
    objet: str


@dataclass(frozen=True)
class MailPlan:
    """Partie « mails du jour » : phrases fixes à partir de ces seuls champs ; `sensibles` = un nombre."""
    lines: tuple[MailLine, ...] = ()
    sensibles: int = 0
    newsletters: tuple[RawMail, ...] = ()   # candidates à l'extraction : déjà filtrées, jamais personnelles


@dataclass(frozen=True)
class Sources:
    gmail: bool
    calendar: bool
    tasks: bool


@dataclass(frozen=True)
class Facts:
    date: str
    jour: str
    meteo: tuple[WeatherDay, ...] | None
    agenda: tuple[AgendaItem, ...]
    taches: tuple[TaskItem, ...]
    breves: tuple[Brief, ...]
    mode: str
    matiere_mots: int
    cible_mots: int
    format: str = "analyse"
    length: str = "defaut"
    lang: str = "fr"

    def as_dict(self) -> dict:
        """Forme du cahier § 5.6. Aucun texte de mail personnel dedans."""
        return {"date": self.date, "jour": self.jour,
                "meteo": None if self.meteo is None else [d.as_dict() for d in self.meteo],
                "agenda": [{"jour": a.jour, "debut": a.debut, "fin": a.fin, "titre": a.titre} for a in self.agenda],
                "taches": [{"titre": t.titre, "echeance": t.echeance} for t in self.taches],
                "breves": [{"source": b.source, "titre": b.titre, "resume": b.resume} for b in self.breves],
                "mode": self.mode, "matiere_mots": self.matiere_mots, "cible_mots": self.cible_mots,
                "format": self.format, "length": self.length}


# ------------------------------------------------------------------ sources permises
def sources(config: dict, auth: object) -> Sources:
    """Droit OAuth ET case de l'appli (§ 6). Gmail décoché ou absent de `notif_levels` = aucun mail. Agenda : seulement
    refusé s'il est PRÉSENT et décoché (l'entrée absente reste permise par le droit OAuth). Tâches : le droit seul."""
    levels = notif_levels.levels_of(config)

    def granted(service: str) -> bool:
        try:
            return bool(auth.has_scope(service))
        except Exception:  # noqa: BLE001
            return False
    return Sources(
        gmail=granted("gmail") and levels.get(GMAIL_PACKAGE, notif_levels.IGNORE) != notif_levels.IGNORE,
        calendar=granted("calendar") and levels.get(CALENDAR_PACKAGE) != notif_levels.IGNORE,
        tasks=granted("tasks"))


# ------------------------------------------------------------------ filtre sensible FR / NL / EN
def _spaced(text: str) -> str:
    return " ".join(policy.normalize_words(text))


def is_sensitive(*parts: str, sender: str = "", excluded: Iterable[str] = ()) -> bool:
    """Vrai si l'expéditeur, le domaine, l'objet ou le corps (texte entier) touche un sujet sensible, ou la liste dictée."""
    text = " ".join(parts)
    spaced = _spaced(f"{sender} {text}")
    words = spaced.split()
    for term in SENSITIVE_TERMS:
        if len(term) >= 5 and term in spaced:
            return True
        if len(term) < 5 and any(word.startswith(term) for word in words):
            return True
    padded = f" {spaced} "
    if SENSITIVE_WORDS.intersection(words) or any(f" {phrase} " in padded for phrase in SENSITIVE_PHRASES) or _TITLE.search(
            f"{sender} {text}"):
        return True
    for term in excluded:
        key = _spaced(term)
        if key and f" {key} " in padded:
            return True
    return policy.looks_sensitive_message(sender, text)


def display_name(sender: str) -> str:
    """Nom affiché de l'expéditeur, sans adresse, neutralisé ; une donnée non vérifiable (cahier § 10.3)."""
    name = re.sub(r"<[^>]*>", "", sender).strip(" \"'")
    if not name or "@" in name:   # adresse seule : la partie avant @, sans l'adresse
        local = re.search(r"[\w.+-]+(?=@)", sender)
        name = re.sub(r"[._+-]+", " ", local.group(0)) if local else ""
    return strip_tokens(neutralize(name, 60, one_line=True))


# ------------------------------------------------------------------ agenda et tâches (titres filtrés)
def _hour_text(hhmm: str) -> str:
    hour, minute = int(hhmm[:2]), hhmm[3:5]
    return f"{hour} h" if minute == "00" else f"{hour} h {minute}"


def collect_agenda(auth: GoogleAuth, today: Date, excluded: Iterable[str] = ()) -> tuple[AgendaItem, ...]:
    """Aujourd'hui et demain (`gcal.list_events`). Un titre sensible devient « un rendez-vous à 10 h »."""
    wanted = {today.isoformat(), (today + timedelta(days=1)).isoformat()}
    items = []
    for event in gcal.list_events(auth, f"{today.isoformat()}T00:00", days=2, limit=AGENDA_MAX):
        start, end = str(event.get("start", "")), str(event.get("end", ""))
        day = start[:10]
        if day not in wanted:
            continue
        begin = start[11:16] if len(start) >= 16 else ""
        finish = end[11:16] if len(end) >= 16 and end[:10] == day else ""
        title = neutralize(str(event.get("title", "")), gcal.TITLE_MAX, one_line=True)
        if is_sensitive(title, excluded=excluded) or not title:
            title = f"un rendez-vous à {_hour_text(begin)}" if begin else "un rendez-vous dans la journée"
        items.append(AgendaItem(day, begin, finish, strip_tokens(title)))
    return tuple(sorted(items, key=lambda a: (a.jour, a.debut)))


def collect_tasks(auth: GoogleAuth, excluded: Iterable[str] = ()) -> tuple[TaskItem, ...]:
    """Tâches à faire (`gtasks.list_tasks`), les échues d'abord. Un titre sensible devient « une tâche à faire »."""
    rows = []
    for task in gtasks.list_tasks(auth, TASKS_MAX):
        title = neutralize(str(task.get("title", "")), gtasks.TITLE_MAX, one_line=True)
        if is_sensitive(title, excluded=excluded) or not title:
            title = "une tâche à faire"
        due = str(task.get("due", ""))[:10]
        rows.append(TaskItem(strip_tokens(title), due if gtasks.DATE_RE.fullmatch(due) else ""))
    return tuple(sorted(rows, key=lambda t: (t.echeance == "", t.echeance)))


# ------------------------------------------------------------------ mails du jour
def split_mails(batch: MailBatch, excluded: Iterable[str] = ()) -> MailPlan:
    """Sépare les mails lus : phrases du code (jamais envoyées au modèle), nombre de sensibles, newsletters candidates."""
    excluded = tuple(excluded)
    lines, sensibles = [], 0
    for mail in batch.personal:
        if is_sensitive(mail.subject, mail.body, sender=mail.sender, excluded=excluded):
            sensibles += 1
        elif len(lines) < MAIL_LINES_MAX:
            subject = strip_tokens(neutralize(mail.subject, 120, one_line=True))
            lines.append(MailLine(display_name(mail.sender) or "un expéditeur", subject))
    letters = tuple(m for m in batch.newsletters
                    if not is_sensitive(m.subject, m.body, sender=m.sender, excluded=excluded))
    return MailPlan(tuple(lines), sensibles, letters)


def compose_mails(plan: MailPlan, mode: str, lang: str = "fr") -> tuple[Replique, ...]:
    """Partie « mails » : phrases fixes à deux voix (A annonce, B réagit ; en solo A seul). Le modèle ne la voit jamais."""
    is_en = str(lang or "").lower().startswith("en")
    reactions = REACTIONS_EN if is_en else REACTIONS
    said: list[tuple[str, str]] = []
    for index, line in enumerate(plan.lines):
        spoken = "" if starts_with_order(line.objet) else line.objet   # l'objet d'un tiers qui donne un ordre n'est pas dit
        if is_en:
            said.append(("A", f"An email from {line.de}: {spoken}." if spoken else f"An email from {line.de}."))
        else:
            said.append(("A", f"Un mail de {line.de} : {spoken}." if spoken else f"Un mail de {line.de}."))
        if mode == "duo":
            said.append(("B", reactions[index % len(reactions)]))
    if plan.sensibles:
        if is_en:
            said.append(("A", "One email awaits you." if plan.sensibles == 1 else f"{plan.sensibles} emails await you."))
            if mode == "duo":
                said.append(("B", "Noted."))
        else:
            said.append(("A", "Un mail t'attend." if plan.sensibles == 1 else f"{plan.sensibles} mails t'attendent."))
            if mode == "duo":
                said.append(("B", "Compris."))
    return tuple(Replique(0, "mails", who, text) for who, text in said)


# ------------------------------------------------------------------ faits et longueur
def _count(text: str) -> int:
    return len(text.split())


def matter_words(meteo: tuple[WeatherDay, ...] | None, agenda: tuple[AgendaItem, ...], taches: tuple[TaskItem, ...],
                 breves: tuple[Brief, ...]) -> int:
    """Mots de matière : tout ce que les faits portent (météo, agenda, tâches, brèves), compté de façon fixe."""
    total = sum(_count(f"{d.jour} {d.ville} {d.tmin} {d.tmax} {d.pluie_pct or ''} {d.resume}") for d in meteo or ())
    total += sum(_count(f"{a.jour} {a.debut} {a.fin} {a.titre}") for a in agenda)
    total += sum(_count(f"{t.titre} {t.echeance}") for t in taches)
    return total + sum(_count(f"{b.titre} {b.resume}") for b in breves)


def build_facts(day: Date, meteo: tuple[WeatherDay, ...] | None, agenda: tuple[AgendaItem, ...],
                taches: tuple[TaskItem, ...], breves: tuple[Brief, ...], mode: str = "duo",
                format: str = "analyse", length: str = "defaut", lang: str = "fr") -> Facts:
    matter = matter_words(meteo, agenda, taches, breves)
    base = WORDS_PER_FACT * max(0, matter)
    fmt, lng = topo_formats.valid_format(format), topo_formats.valid_length(length)
    cible = topo_formats.target(base, fmt, lng)
    mode_final = "solo" if "solo" in (mode, topo_formats.mode_of(fmt)) else "duo"
    loc = "en" if str(lang or "").lower().startswith("en") else "fr"
    day_name = JOURS_EN[day.weekday()] if loc == "en" else JOURS[day.weekday()]
    return Facts(day.isoformat(), day_name, meteo, agenda, taches, breves,
                 mode_final, matter, cible, fmt, lng, loc)
