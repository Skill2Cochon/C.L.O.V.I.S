"""Topo autonome (version A) : écriture du dialogue en 3 à 7 appels, contrôles du code, aucun complément.

L'écrivain ne voit JAMAIS un texte de mail personnel ni le texte brut d'un tiers : seulement les faits validés (`topo_facts`,
brèves de `topo_extract`) dans un bloc à nonce. La partie « mails » est composée par le code, n'entre dans aucun message au
modèle et n'est pas dite : `spoken_lines` la remplace par une phrase fixe qui ne porte qu'un nombre. Appels sans outil, JSON
strict ; toute sortie non JSON est refusée. Longueur = `Facts.cible_mots` (min(plafond ; 4 x matière)) ; trop court = livré
court. Les consignes sont dans `topo_prompts`. Le journal ne porte que des nombres.
"""
from __future__ import annotations

import json
import logging
import re
import secrets
from dataclasses import dataclass, replace
from datetime import date as Date, timedelta

from . import policy, topo_formats, topo_numbers, topo_prompts
from .topo_prompts import (CONCLUDE, DISCUSS, EXAMPLE, MODE, PART_TEXT, SYSTEM, THINK, TONES_TEXT, VOICES,  # noqa: F401
                           mails_sentence)
from .topo_extract import (Brief, CallBudget, Chat, TopoModelError, ask, has_order, leaks, neutral_tree, numbers_in,
                           parse_json_object)
from .topo_facts import TONES, Facts, Replique, is_sensitive
from .topo_numbers import Bound

log = logging.getLogger("clovis.topo")

SCHEMA = 1
REPLY_CHARS, REPLIES_MAX = 600, 120
OVER = 1.15                 # au-dessus de 115 % de la cible : coupe des dernières répliques
RAPPEL_SHARE = 0.10
OPENING_SHARE, DISCUSS_SHARE, LINKS_SHARE = 0.40, 0.35, 0.25   # parts de la matière de base (avec `liens`)
Row = tuple[str, str, str]   # (qui, texte, ton)
MIN_PART_WORDS = 20
WRITE_TOKENS = 6000
CONTEXT_REPLIES = 6
BAD_LIMIT = 3               # 3 répliques fautives dans une partie : réécrite une fois, puis abandonnée
FORBIDDEN = frozenset({"routine", "routines", "automatisation", "automatisations"})
ALWAYS_WORDS = frozenset(policy.normalize_words(
    "lundi mardi mercredi jeudi vendredi samedi dimanche janvier fevrier mars avril mai juin juillet aout septembre octobre "
    "novembre decembre monday tuesday wednesday thursday friday saturday sunday january february march april june july "
    "august september october november december today tomorrow week google gmail clovis ia ai sms tv pc usb wifi gps "
    "tva ue usa uk eu ok api topic watch veille "
    "agenda tasks calendar drive meteo open newsletter actualite news podcast briefing topo rdv android pixel"))
CITY_ALIASES = {
    "brussels": "bruxelles", "bruxelles": "brussels",
    "antwerp": "anvers", "anvers": "antwerp",
    "ghent": "gand", "gand": "ghent",
    "bruges": "brugge", "brugge": "bruges",
    "liege": "luik", "luik": "liege",
    "london": "londres", "londres": "london",
    "geneva": "geneve", "geneve": "geneva",
}
_WORD = re.compile(r"[^\W\d_]+")
LINK_MATTERS = ("meteo", "agenda", "taches")   # les matières que `liens` croise (deux au moins)


@dataclass(frozen=True)
class Script:
    date: str
    mode: str
    parties: tuple[str, ...]
    repliques: tuple[Replique, ...]
    schema: int = SCHEMA
    mails: int = 0   # mails retenus + sensibles : posé par le fabricant, dit par `spoken_lines`
    lang: str = "fr"
    mail_lines: tuple[Replique, ...] = ()


@dataclass(frozen=True)
class WriteStats:
    appels: int = 0
    mots: int = 0
    cible: int = 0
    retirees: int = 0
    repliques: int = 0
    peu_de_matiere: bool = False
    repli_format: bool = False   # « débat » demandé sans brève : écrit en « analyse »


@dataclass(frozen=True)
class WriteResult:
    script: Script | None
    stats: WriteStats
    error: str = ""   # « » | budget | modele | ecriture | vide


@dataclass(frozen=True)
class PartPlan:
    name: str
    target: int
    payload: dict
    source: str = ""
    brief: Brief | None = None   # la brève de cette partie (discussion2) : ses mots et nombres ne valent que là
    sujet: str = ""              # 2.12 : carte visuelle associée (ex. "news-0", "calendar", "tasks")


@dataclass(frozen=True)
class Allowed:
    numbers: frozenset[str]
    words: frozenset[str]
    bound: Bound = Bound()


def words_of(text: str) -> int:
    return len(text.split())


# ------------------------------------------------------------------ plan des appels
def _minutes(hhmm: str) -> int | None:
    return int(hhmm[:2]) * 60 + int(hhmm[3:5]) if re.fullmatch(r"\d\d:\d\d", hhmm) else None


def allowed_for(facts: Facts, brief: Brief | None = None) -> Allowed:
    """Nombres et mots permis : ceux des faits, leurs dérivés calculés par le code, et une liste blanche courte.

    Les mots et nombres d'une BRÈVE ne valent que dans sa propre `discussion2` (`brief`), jamais ailleurs (constat 6). Les heures
    de l'agenda, les degrés et les pourcentages de la météo ne servent pas de « nombres libres » : ils sont liés à leur unité
    (`topo_numbers.Bound`, constat 5)."""
    data = facts.as_dict()
    texts: list[str] = []

    def walk(value: object) -> None:
        if isinstance(value, str):
            texts.append(value)
        elif isinstance(value, dict):
            [walk(v) for v in value.values()]
        elif isinstance(value, list):
            [walk(v) for v in value]
        elif isinstance(value, (int, float)) and not isinstance(value, bool):
            texts.append(str(value))
    shown = {k: v for k, v in data.items() if k not in ("mode", "matiere_mots", "cible_mots", "format", "length", "breves")}
    shown["agenda"] = [{"jour": a["jour"], "titre": a["titre"]} for a in data["agenda"]]   # sans les heures (jetons à part)
    walk(shown)
    if brief is not None:
        walk([brief.source, brief.titre, brief.resume])
    numbers = set(numbers_in(" ".join(texts)))
    meteo = facts.meteo or ()
    numbers |= {str(len(facts.agenda)), str(len(facts.taches)), str(len(facts.breves)), str(len(meteo)), str(max(0, len(meteo) - 1))}
    for day in {a.jour for a in facts.agenda}:
        numbers.add(str(sum(1 for a in facts.agenda if a.jour == day)))
    stamps = [(a.jour, _minutes(a.debut), _minutes(a.fin)) for a in facts.agenda]
    spans = {e - b for _, b, e in stamps if b is not None and e is not None and e > b}
    spans |= {b2 - b1 for (d1, b1, _), (d2, b2, _) in zip(stamps, stamps[1:]) if d1 == d2 and b1 is not None and b2 is not None}
    hours = {m for _, b, e in stamps for m in (b, e) if m is not None}
    bound = Bound(frozenset(hours), frozenset(s for s in spans if s > 0),
                  frozenset(abs(t) for d in meteo for t in (d.tmin, d.tmax)),
                  frozenset(d.pluie_pct for d in meteo if d.pluie_pct is not None))
    words = {w for text in texts for w in policy.normalize_words(text)} | ALWAYS_WORDS
    for city in list(words & set(CITY_ALIASES)):
        words.add(CITY_ALIASES[city])
    return Allowed(frozenset(numbers), frozenset(words), bound)


def plan_parts(facts: Facts, mail_words: int = 0) -> list[PartPlan]:
    """Appels d'écriture : ouverture, discussion1, liens, une discussion2 par brève, rappel. Aucun complément.

    `mail_words` est ignoré (gardé pour les appelants) : la partie « mails » n'est plus dite, elle ne prend aucun mot."""
    base = facts.as_dict()
    plain = {"date": base["date"], "jour": base["jour"]}
    has_plan = bool(facts.agenda or facts.taches) and facts.format != "briefing"
    linked = {key: base[key] for key in LINK_MATTERS if base[key]}
    has_links = has_plan and len(linked) >= 2
    base_words = facts.matiere_mots - sum(words_of(f"{b.titre} {b.resume}") for b in facts.breves)
    pending: list[tuple[str, float, dict, str, Brief | None, str]] = []
    d1_sujet = "calendar" if facts.agenda and not facts.taches else ("tasks" if facts.taches and not facts.agenda else "")
    if base_words > 0:
        shares = ((OPENING_SHARE, DISCUSS_SHARE, LINKS_SHARE) if has_links else (0.5, 0.5, 0.0)) if has_plan else (1.0, 0.0, 0.0)
        pending.append(("ouverture", base_words * shares[0], {**plain, "meteo": base["meteo"], "agenda": base["agenda"],
                                                              "taches": base["taches"]}, "", None, ""))
        if has_plan:
            pending.append(("discussion1", base_words * shares[1], {"agenda": base["agenda"], "taches": base["taches"]}, "", None, d1_sujet))
        if has_links:
            pending.append(("liens", base_words * shares[2], linked, "", None, ""))
    for idx, brief in enumerate(facts.breves):
        pending.append(("discussion2", float(words_of(f"{brief.titre} {brief.resume}")),
                        {"breve": {"titre": brief.titre, "resume": brief.resume}}, brief.source, brief, f"news-{idx}"))
    musts = [a for a in base["agenda"] if a["jour"] == facts.date]
    dues = [t for t in base["taches"] if t["echeance"] and t["echeance"] <= facts.date]
    if pending and (musts or dues):
        r_sujet = "calendar" if musts and not dues else ("tasks" if dues and not musts else "")
        pending.append(("rappel", 0.0, {"agenda_aujourdhui": musts, "taches_du_jour": dues}, "", None, r_sujet))
    total_target = max(0, facts.cible_mots)
    weights = sum(w for _, w, _, _, _, _ in pending) or 1.0
    plans = []
    for name, weight, payload, source, brief, sujet in pending:
        target = total_target * RAPPEL_SHARE if name == "rappel" else total_target * (1 - RAPPEL_SHARE) * weight / weights
        plans.append(PartPlan(name, max(MIN_PART_WORDS, round(target)), payload, source, brief, sujet))
    return plans


# ------------------------------------------------------------------ validations
def parse_replies(raw: str, mode: str) -> list[Row] | None:
    """`{"repliques":[{"qui","texte"[,"ton"]}]}` strict ; rend des triplets (qui, texte, ton), sinon None (appel refusé).

    Un `ton` inconnu ou qui n'est pas un texte devient « neutre » (jamais un refus)."""
    data = parse_json_object(raw)
    rows = data.get("repliques") if data is not None and set(data) == {"repliques"} else None
    if not isinstance(rows, list) or not rows or len(rows) > REPLIES_MAX:
        return None
    out = []
    for row in rows:
        if not isinstance(row, dict) or set(row) not in ({"qui", "texte"}, {"qui", "texte", "ton"}):
            return None
        who, text, tone = row["qui"], row["texte"], row.get("ton", "neutre")
        if who not in (("A",) if mode == "solo" else ("A", "B")) or not isinstance(text, str):
            return None
        if not text.strip() or len(text) > REPLY_CHARS:
            return None
        out.append((who, " ".join(text.split()), tone if isinstance(tone, str) and tone in TONES else "neutre"))
    return out


def _capitalized_unknown(text: str, words: frozenset[str]) -> bool:
    for found in _WORD.finditer(text):
        word = found.group(0)
        if not word[0].isupper() or len(word) < 2:
            continue
        before = text[:found.start()].rstrip(" \t\"«»(—–")
        joined = text[:found.start()].endswith(("'", "’", "-")) and found.start() > 0
        if (not before or before[-1] in ".!?…:") and not joined:
            continue   # début de phrase : la majuscule ne prouve rien
        if not set(policy.normalize_words(word)) <= words:
            return True
    return False


def reply_ok(text: str, allowed: Allowed) -> bool:
    """Une réplique passe si elle n'a ni fuite, ni ordre, ni mot interdit, ni nombre ou nom absent des faits."""
    if "<" in text or ">" in text:   # balises de voix : refusées dans un texte
        return False
    if leaks(text) or has_order(text) or FORBIDDEN.intersection(policy.normalize_words(text)):
        return False
    valid, rest = topo_numbers.consume(text, allowed.bound)   # heures, degrés, pourcentages, durées : liés à leur unité
    if not valid or not numbers_in(rest) <= allowed.numbers | {"0", "1", "2"}:
        return False
    return not _capitalized_unknown(text, allowed.words)


def screen(replies: list[Row], allowed: Allowed) -> tuple[list[Row], int, int]:
    """(répliques gardées, retirées, fautives). Une réplique fautive part avec la suivante si celle-ci lui répond."""
    bad = [i for i, (_, text, _) in enumerate(replies) if not reply_ok(text, allowed)]
    drop: set[int] = set()
    for i in bad:
        drop.add(i)
        if i + 1 < len(replies) and replies[i + 1][0] != replies[i][0]:
            drop.add(i + 1)
    return [r for i, r in enumerate(replies) if i not in drop], len(drop), len(bad)


# ------------------------------------------------------------------ écriture
def _context_notes(plan: PartPlan, facts: Facts) -> str:
    """Repères explicites (date du jour, origine et temporalité de chaque bloc présent) pour éviter toute confusion."""
    day = Date.fromisoformat(facts.date)
    tomorrow = day + timedelta(days=1)
    is_en = str(getattr(facts, "lang", "fr") or "fr").lower().startswith("en")
    keys = set(plan.payload)
    if is_en:
        days_en = ["Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday"]
        notes = [f"Today: {facts.jour} {facts.date}; tomorrow: {days_en[tomorrow.weekday()]} {tomorrow.isoformat()}."]
        if "meteo" in keys:
            notes.append("`meteo` = Open-Meteo forecast (today, tomorrow, day after tomorrow).")
        if "agenda" in keys or "agenda_aujourdhui" in keys:
            notes.append("`agenda` = Google Calendar events (each entry includes its day and time).")
        if "taches" in keys or "taches_du_jour" in keys:
            notes.append(
                f"`taches` = Google Tasks list (empty `echeance` = undated task, never say it is due today; "
                f"`echeance` before {facts.date} = overdue task; `echeance` = {facts.date} = due today)."
            )
        if "breve" in keys:
            notes.append("`breve` = external brief (news or newsletter, separate from the personal calendar).")
        if facts.mode == "duo" and plan.name in ("discussion1", "liens", "discussion2"):
            notes.append("Brainstorming rule: A throws out one crisp point or hunch, B jumps straight in to test or counter it; fast 1-2 sentence turns, zero lecturing, zero filler.")
        return "Context cues:\n- " + "\n- ".join(notes)
    notes = [
        f"Date du jour : {facts.jour} {facts.date} ; demain : {facts.JOURS[tomorrow.weekday()] if hasattr(facts, 'JOURS') else ['lundi','mardi','mercredi','jeudi','vendredi','samedi','dimanche'][tomorrow.weekday()]} {tomorrow.isoformat()}."
    ]
    if "meteo" in keys:
        notes.append("`meteo` = prévisions Open-Meteo (aujourd'hui, demain, après-demain).")
    if "agenda" in keys or "agenda_aujourdhui" in keys:
        notes.append("`agenda` = rendez-vous de Google Agenda (chaque entrée indique son jour et son heure).")
    if "taches" in keys or "taches_du_jour" in keys:
        notes.append(
            f"`taches` = liste Google Tasks (`echeance` vide = sans date précise, ne dis jamais que c'est prévu aujourd'hui ; "
            f"`echeance` antérieure au {facts.date} = tâche en retard ; `echeance` = {facts.date} = à faire aujourd'hui)."
        )
    if "breve" in keys:
        notes.append("`breve` = information externe (actualité ou newsletter, distincte de l'agenda personnel).")
    if facts.mode == "duo" and plan.name in ("discussion1", "liens", "discussion2"):
        notes.append("Réflexe brainstorming : A lance une info nette ou une piste concrète, B rebondit au quart de tour avec un doute, un exemple ou une parade ; échanges courts (1 à 2 phrases), zéro exposé récité, zéro broderie.")
    return "Repères de contexte :\n- " + "\n- ".join(notes)


def _user(plan: PartPlan, facts: Facts, nonce: str, context: list[Row], done: list[str]) -> str:
    loc = getattr(facts, "lang", "fr")
    pset = topo_prompts.for_lang(loc)
    is_en = pset["lang"] == "en"
    block = json.dumps(neutral_tree(plan.payload), ensure_ascii=False)
    lines = [f"<<<DONNEES-{nonce}>>>", block, f"<<<FIN-{nonce}>>>",
             f"Mode: {facts.mode}. Section: {plan.name}." if is_en else f"Mode : {facts.mode}. Partie à écrire : {plan.name}.",
             pset["part_text"][plan.name].format(jour=facts.jour, date=facts.date, cible=plan.target,
                                                  discute=pset["discuss"][facts.mode], conclure=pset["conclude"][facts.mode]),
             _context_notes(plan, facts)]
    if context:
        label = "Previous lines already written:\n" if is_en else "Dernières répliques déjà écrites :\n"
        lines.append(label + "\n".join(f"{who} : {text}" for who, text, _ in context))
    if done:
        lines.append(("Topics already covered: " if is_en else "Sujets déjà traités : ") + ", ".join(done))
    return "\n".join(lines)


def _source_ok(source: str) -> bool:
    """Le nom de la source (forgé librement dans `From`) est dit par la voix : 40 caractères, ni ordre, ni fuite, ni sujet sensible."""
    return 0 < len(source) <= 40 and not (has_order(source, strict=True) or leaks(source) or is_sensitive(source))


def _prefix(source: str, replies: list[Row], kind: str = "newsletter", lang: str = "fr") -> list[Row]:
    """Attribution fixe ajoutée par le code (jamais demandée au modèle) : newsletter ou actualité."""
    is_en = str(lang or "").lower().startswith("en")
    if is_en:
        if kind == "news":
            head = f"In the news, from {source}, " if _source_ok(source) else "In the news, "
        else:
            head = f"From {source}'s newsletter, " if _source_ok(source) else "From a newsletter, "
    else:
        if kind == "news":
            head = f"Côté actualité, d'après {source}, " if _source_ok(source) else "Côté actualité, "
        else:
            head = f"D'après la lettre de {source}, " if _source_ok(source) else "D'après une lettre, "
    who, text, tone = replies[0]
    lowered = text[0].lower() + text[1:] if len(text) > 1 and text[1].islower() else text
    return [(who, head + lowered, tone), *replies[1:]]


def _write_part(plan: PartPlan, facts: Facts, allowed: Allowed, chat: Chat, config: dict, budget: CallBudget,
                context: list[Row], done: list[str]) -> tuple[list[Row] | None, int]:
    """(répliques, retirées) ; None = partie abandonnée (jamais livrée à moitié). Une reprise au plus."""
    removed = 0
    loc = getattr(facts, "lang", "fr")
    pset = topo_prompts.for_lang(loc)
    is_en = pset["lang"] == "en"
    for attempt in range(2):
        nonce = secrets.token_hex(4)
        user = _user(plan, facts, nonce, context, done)
        if attempt:
            user += ("\nPrevious output rejected: retry, strictly the JSON object requested, with nothing absent from the data."
                     if is_en else
                     "\nLa sortie précédente était refusée : recommence, uniquement l'objet JSON demandé, sans rien d'absent des données.")
        system = pset["system"].format(
            nonce=nonce, voices=pset["voices"][facts.mode], mode=pset["mode"][facts.mode], example=EXAMPLE[facts.mode],
            style=topo_formats.style(facts.format, plan.name, facts.mode, lang=loc),
            think=pset["think"][facts.mode], tones=TONES_TEXT)
        raw = ask(chat, config, system, user, WRITE_TOKENS, budget, "write")
        replies = parse_replies(raw, facts.mode)
        if replies is None:
            continue
        kept, dropped, faulty = screen(replies, allowed_for(facts, plan.brief) if plan.brief else allowed)
        removed += dropped
        if faulty < BAD_LIMIT and kept:
            kind = plan.brief.kind if plan.brief is not None else "newsletter"
            return (_prefix(plan.source, kept, kind=kind, lang=loc) if plan.name == "discussion2" else kept), removed
    return None, removed


def _spoken_words(parts: Sequence[tuple]) -> int:
    """Mots dits : la partie « mails » n'est pas dite, elle ne compte pas."""
    return sum(words_of(t) for _, rows, *_ in parts if _ != "mails" for _, t, _ in rows)


def _trim(parts: list[tuple], limit: int) -> int:
    """Coupe les dernières répliques (dernière discussion2, puis liens, discussion1, ouverture) ; `rappel` et `mails` restent."""
    cut = 0
    for target in ("discussion2", "liens", "discussion1", "ouverture"):
        for name, rows, *_ in reversed(parts):
            while name == target and len(rows) > 1 and _spoken_words(parts) > limit:
                rows.pop()
                cut += 1
    return cut


def write(facts: Facts, mails: tuple[Replique, ...], chat: Chat, config: dict, budget: CallBudget) -> WriteResult:
    """Écrit le script. Jamais d'exception : `error` porte le code. Journal : nombres seulement."""
    repli = facts.format == "debat" and not facts.breves   # un débat a besoin d'une brève : sans elle, une analyse (notée)
    if repli:
        facts = replace(facts, format="analyse")
    plans = plan_parts(facts)
    stats = WriteStats(cible=facts.cible_mots, peu_de_matiere=facts.matiere_mots < 300, repli_format=repli)
    if not plans and not mails:
        return WriteResult(None, stats, "vide")
    allowed, context, done = allowed_for(facts), [], []
    written: list[tuple[str, list[Row], str]] = []
    kept_mails: list[Row] = [(r.qui, r.texte, r.ton) for r in mails]
    retirees = 0
    try:
        for plan in plans:
            rows, removed = _write_part(plan, facts, allowed, chat, config, budget, context, done)
            retirees += removed
            if rows is None:
                continue
            written.append((plan.name, rows, plan.sujet))
            context = (context + rows)[-CONTEXT_REPLIES:]
            done.append(plan.name if not plan.source else "brève")
            if plan.name == "ouverture" and mails:
                written.append(("mails", kept_mails, "mails"))
    except TopoModelError as error:
        return WriteResult(None, replace(stats, appels=budget.write, retirees=retirees), error.code)
    if plans and not any(name != "mails" for name, _, _ in written):
        return WriteResult(None, replace(stats, appels=budget.write, retirees=retirees), "ecriture")
    if mails and not any(name == "mails" for name, _, _ in written):
        written.insert(0, ("mails", kept_mails, "mails"))
    retirees += _trim(written, int(facts.cible_mots * OVER))
    out, order = [], []
    for name, rows, sujet in written:
        if name not in order:
            order.append(name)
        for who, text, tone in rows:
            out.append(Replique(len(out) + 1, name, who, text, tone, sujet=sujet))
    total = sum(words_of(r.texte) for r in out if r.partie != "mails")
    stats = replace(stats, appels=budget.write, mots=total, retirees=retirees, repliques=len(out))
    log.info("topo auto : ecriture (appels %d, mots %d, cible %d, retirees %d)", stats.appels, stats.mots, stats.cible, stats.retirees)
    return WriteResult(Script(facts.date, facts.mode, tuple(order), tuple(out), lang=getattr(facts, "lang", "fr")), stats)


def spoken_lines(script: Script, include_mails: bool = False) -> tuple:
    """Ce que la voix dit : les répliques SANS la partie « mails », plus la partie mails importants (si activée)
    ou la phrase fixe du nombre de messages (`script.mails`), placées après la dernière réplique de l'ouverture."""
    from .topo_engine import Line   # module de l'autre agent du lot : importé ici seulement
    said = [r for r in script.repliques if r.partie != "mails"]
    lines = [Line(r.qui, r.texte, r.ton) for r in said]
    spots = [i for i, r in enumerate(said) if r.partie == "ouverture"]
    insert_at = spots[-1] + 1 if spots else 0
    if include_mails and getattr(script, "mail_lines", ()):
        for offset, mail_rep in enumerate(script.mail_lines):
            lines.insert(insert_at + offset, Line(mail_rep.qui, mail_rep.texte, mail_rep.ton))
    elif script.mails > 0:
        lines.insert(insert_at, Line("A", mails_sentence(script.mails, getattr(script, "lang", "fr")), "neutre"))
    return tuple(lines)
