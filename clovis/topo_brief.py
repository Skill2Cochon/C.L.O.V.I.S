"""2.10 : le « Topo matinal » en cartes visuelles (météo, agenda, tâches, mails, actualités), synchronisées avec la voix.

Ce module ne fait que de la mise en forme, sans réseau ni modèle : il reçoit des faits DÉJÀ filtrés par `topo_facts` (titres
sensibles remplacés, mails sensibles réduits à un nombre) et en tire des cartes que la page affiche. Les cartes et leurs
tranches de temps (`segments`) vivent dans un fichier privé (0600) à côté du script du jour, purgé au changement de jour. Aucune
route d'état ni d'événements ne les porte : seule `GET /api/topo/brief` (clé d'appairage obligatoire) les rend. Journal : rien.
Bibliothèque standard seule ; chaque texte existe en français et en anglais.
"""
from __future__ import annotations

import math
import re
import unicodedata
import urllib.parse
from datetime import date as Date, timedelta
from typing import Iterable, Sequence

CARDS_MAX = 10
ITEMS_MAX = 5
NEWS_MAX = 5
MAX_URL = 512
SAY_WORDS_PER_S = 2.6   # rythme de parole moyen : sert seulement à répartir le temps entre les cartes
PAUSE_S = 0.24

# Libellés météo de `topo_weather.WMO` (français) -> anglais.
WMO_EN = {"ciel dégagé": "clear sky", "plutôt dégagé": "mostly clear", "partiellement nuageux": "partly cloudy",
          "couvert": "overcast", "brouillard": "fog", "brouillard givrant": "freezing fog", "bruine légère": "light drizzle",
          "bruine": "drizzle", "bruine forte": "heavy drizzle", "bruine verglaçante": "freezing drizzle",
          "bruine verglaçante forte": "heavy freezing drizzle", "pluie faible": "light rain", "pluie": "rain",
          "pluie forte": "heavy rain", "pluie verglaçante": "freezing rain", "pluie verglaçante forte": "heavy freezing rain",
          "neige faible": "light snow", "neige": "snow", "neige forte": "heavy snow", "grains de neige": "snow grains",
          "averses faibles": "light showers", "averses": "showers", "averses violentes": "violent showers",
          "averses de neige": "snow showers", "fortes averses de neige": "heavy snow showers", "orage": "thunderstorm",
          "orage avec grêle": "thunderstorm with hail", "orage violent avec grêle": "severe thunderstorm with hail"}

WEATHER_WORDS = ("meteo", "weather", "temperature", "degres", "degrees", "pluie", "rain", "soleil", "sun", "nuage", "cloud",
                 "parapluie", "umbrella", "vent", "wind", "orage", "storm", "neige", "snow", "brouillard", "fog")
CALENDAR_WORDS = ("agenda", "rendez-vous", "rendez vous", "rdv", "reunion", "meeting", "appointment", "calendar", "schedule",
                  "calendrier", "event", "evenement")
TASK_WORDS = ("tache", "taches", "task", "tasks", "todo", "a faire", "to do", "rappel", "reminder")
MAIL_WORDS = ("mail", "mails", "email", "emails", "message", "messages", "courriel", "inbox", "boite")
STOPWORDS = frozenset(
    "pour dans avec plus tout tous toute toutes cette sont mais faire fait comme aussi bien etre avoir sans entre "
    "apres avant jour jours demain matin soir hier aujourd etait sera chez vers dont tres peut faut cela notre votre "
    "leur leurs autre autres meme quand alors donc depuis pendant encore juste vraiment choses chose reste voir "
    "this that with from have your they them will just more also about today tomorrow morning evening what when "
    "where which there their been were into over some very really thing things make could would should than then "
    "only still well here much even back good next last".split()
)


def _is_en(lang: object) -> bool:
    return str(lang or "").lower().startswith("en")


def _pick(lang: object, fr: str, en: str) -> str:
    return en if _is_en(lang) else fr


def _norm(text: object) -> str:
    folded = unicodedata.normalize("NFKD", str(text or "").lower())
    return "".join(ch for ch in folded if not unicodedata.combining(ch))


def _clip(text: object, limit: int) -> str:
    clean = " ".join(str(text or "").split())
    if len(clean) <= limit:
        return clean
    cut = clean[:max(1, limit - 1)].rsplit(" ", 1)[0].rstrip(" ,;:.-")
    return (cut or clean[:limit - 1]) + "…"


def _words(text: object) -> set[str]:
    return {w for w in re.findall(r"[a-z0-9]{4,}", _norm(text)) if w not in STOPWORDS}


def _hits(flat: str, tokens: set[str], keys: Iterable[str]) -> int:
    """Mots-clés trouvés : mot entier (ou début de mot s'il a 5 lettres ou plus), expression telle quelle ; jamais un bout de mot."""
    count = 0
    for key in keys:
        if not key:
            continue
        if " " in key or "-" in key:
            count += int(key in flat)
        elif key in tokens or (len(key) >= 5 and any(t.startswith(key) for t in tokens)):
            count += 1
    return count


def safe_source_url(url: object) -> str:
    """Lien de source affichable par la page : HTTPS seulement, hôte public, aucun identifiant, espace ni caractère de contrôle."""
    text = str(url or "").strip()
    if not text or len(text) > MAX_URL or re.search(r"[\s\x00-\x1f\x7f<>\"']", text):
        return ""
    try:
        parts = urllib.parse.urlsplit(text)
        host = (parts.hostname or "").lower()
        port = parts.port
    except ValueError:
        return ""
    if (parts.scheme != "https" or not host or "@" in parts.netloc or parts.username is not None or port not in (None, 443)
            or "." not in host or host == "localhost" or host.endswith(".local") or re.fullmatch(r"[\d.]+", host)):
        return ""
    return text


def _item(text: object, url: object = "") -> "str | dict":
    """Une ligne de carte : du texte, ou {text, url} quand elle mène à sa propre source."""
    clean, safe = _clip(text, 130), safe_source_url(url)
    return {"text": clean, "url": safe} if safe else clean


def _card(cid: str, kind: str, tone: str, meta: str, title: str, items: Iterable[object], query: str, keywords: Iterable[str],
          url: object = "", label: str = "") -> dict:
    rows = []
    for entry in items:
        if isinstance(entry, dict):
            entry = _item(entry.get("text"), entry.get("url"))
        if (entry.get("text") if isinstance(entry, dict) else entry):
            rows.append(entry if isinstance(entry, dict) else _clip(entry, 130))
    return {"id": cid, "kind": kind, "tone": tone, "meta": _clip(meta, 60), "title": _clip(title, 120),
            "items": rows[:ITEMS_MAX], "query": _clip(query, 160), "url": safe_source_url(url), "source_label": _clip(label, 40),
            "keywords": sorted({k for k in (_norm(x) for x in keywords) if k})}


# ------------------------------------------------------------------ cartes
def _weather_card(facts: object, lang: object) -> "dict | None":
    days = tuple(getattr(facts, "meteo", None) or ())
    if not days:
        return None
    today = days[0]
    summary = str(today.resume or "")
    if _is_en(lang):
        summary = WMO_EN.get(summary, summary)
    head = f"{today.tmin}° / {today.tmax}°C"
    place = str(today.ville or "").upper()
    meta = f"{place or _pick(lang, 'MÉTÉO', 'WEATHER')} · {head}"
    title = summary[:1].upper() + summary[1:] if summary else _pick(lang, "Météo du jour", "Today's weather")
    rain = today.pluie_pct
    if isinstance(rain, int) and rain >= 20:
        title += _pick(lang, f", pluie {rain} %", f", {rain}% chance of rain")
    items = []
    if len(days) > 1:
        nxt = days[1]
        label = nxt.resume if not _is_en(lang) else WMO_EN.get(nxt.resume, nxt.resume)
        items.append(f"{_pick(lang, 'Demain :', 'Tomorrow:')} {label} ({nxt.tmin}° / {nxt.tmax}°)")
    return _card("weather", "weather", "gold", meta, title, items,
                 _pick(lang, "Détaille la météo du jour et de demain.", "Give me more detail on today's and tomorrow's weather."),
                 (*WEATHER_WORDS, today.ville, summary),
                 url=("https://www.google.com/search?q=" + urllib.parse.quote_plus(_pick(lang, "météo ", "weather ") + str(today.ville))
                      if today.ville else "https://open-meteo.com/"),
                 label=_pick(lang, "Voir la météo", "Open weather"))


def _calendar_card(facts: object, day: Date, lang: object) -> "dict | None":
    agenda = tuple(getattr(facts, "agenda", None) or ())
    if not agenda:
        return None
    today_iso, tomorrow_iso = day.isoformat(), (day + timedelta(days=1)).isoformat()
    today_items = [a for a in agenda if a.jour == today_iso]
    shown = today_items or [a for a in agenda if a.jour == tomorrow_iso]
    first = shown[0] if shown else agenda[0]
    if len(shown) == 1 and first.debut:
        meta = f"{first.debut} · {_pick(lang, 'AGENDA', 'CALENDAR')}"
        title = first.titre
    elif shown:
        meta = f"{_pick(lang, 'AGENDA', 'CALENDAR')} · " + _pick(lang, f"{len(shown)} RDV", f"{len(shown)} EVENTS")
        title = _pick(lang, f"{len(shown)} rendez-vous", f"{len(shown)} events") + (
            _pick(lang, " aujourd'hui", " today") if today_items else _pick(lang, " demain", " tomorrow"))
    else:
        meta, title = _pick(lang, "AGENDA", "CALENDAR"), first.titre
    day_url = f"https://calendar.google.com/calendar/u/0/r/day/{day.year}/{day.month}/{day.day}"
    items = []
    for item in agenda:
        stamp = f"{item.debut} · " if item.debut else ""
        prefix = "" if item.jour == today_iso else _pick(lang, "Demain ", "Tomorrow ")
        items.append({"text": f"{prefix}{stamp}{item.titre}", "url": safe_source_url(getattr(item, "url", "")) or day_url})
    words = [w for a in agenda for w in _words(a.titre)]
    only = safe_source_url(getattr(agenda[0], "url", "")) if len(agenda) == 1 else ""
    return _card("calendar", "calendar", "plum", meta, title, items if len(items) > 1 else [],
                 _pick(lang, "Résume mon agenda du jour et prépare mes prochains rendez-vous.",
                       "Summarize my schedule today and help me prepare for my upcoming events."),
                 (*CALENDAR_WORDS, *words), url=only or day_url, label=_pick(lang, "Ouvrir l'agenda", "Open Calendar"))


def _tasks_card(facts: object, lang: object) -> "dict | None":
    tasks = tuple(getattr(facts, "taches", None) or ())
    if not tasks:
        return None
    meta = _pick(lang, f"TÂCHES · {len(tasks)} À FAIRE", f"TASKS · {len(tasks)} DUE")
    title = tasks[0].titre if len(tasks) == 1 else _pick(lang, f"{len(tasks)} tâches à faire", f"{len(tasks)} tasks to do")
    home = "https://tasks.google.com/"
    items = [{"text": f"{t.titre} ({t.echeance})" if t.echeance else t.titre, "url": safe_source_url(getattr(t, "url", "")) or home}
             for t in tasks] if len(tasks) > 1 else []
    only = safe_source_url(getattr(tasks[0], "url", "")) if len(tasks) == 1 else ""
    return _card("tasks", "tasks", "gold", meta, title, items,
                 _pick(lang, "Aide-moi à prioriser mes tâches du jour.", "Help me prioritize my tasks for today."),
                 (*TASK_WORDS, *[w for t in tasks for w in _words(t.titre)]), url=only or home,
                 label=_pick(lang, "Ouvrir les tâches", "Open Tasks"))


def _mails_card(plan: object, lang: object, include_mails: bool) -> "dict | None":
    lines = tuple(getattr(plan, "lines", None) or ())
    sensitive = int(getattr(plan, "sensibles", 0) or 0)
    skipped = int(getattr(plan, "skipped", 0) or 0)
    if not lines and not sensitive and not skipped:
        return None
    total = len(lines) + sensitive
    if skipped:
        meta = _pick(lang, f"MAILS · {skipped} PUB{'S' if skipped > 1 else ''} IGNORÉE{'S' if skipped > 1 else ''}",
                     f"INBOX · {skipped} PROMO{'S' if skipped > 1 else ''} SKIPPED")
    else:
        meta = _pick(lang, f"MAILS · {total} IMPORTANT{'S' if total > 1 else ''}", f"INBOX · {total} IMPORTANT")
    inbox = "https://mail.google.com/mail/u/0/#inbox"
    items: list[object] = []
    card_url = inbox
    if include_mails and lines:
        title = (f"{lines[0].de} — {lines[0].objet}" if len(lines) == 1 and not sensitive
                 else _pick(lang, f"{total} mails importants", f"{total} important emails"))
        excerpts = tuple(getattr(plan, "excerpts", None) or ())
        for index, line in enumerate(lines[:4]):
            note = excerpts[index] if index < len(excerpts) else ""
            items.append({"text": f"{line.de} : {line.objet}" + (f" — {_clip(note, 90)}" if note else ""),
                          "url": safe_source_url(getattr(line, "url", "")) or inbox})
        if sensitive:   # jamais l'expéditeur, l'objet ni le lien d'un mail sensible : un nombre, et la boîte de réception
            items.append({"text": _pick(lang, f"+ {sensitive} message{'s' if sensitive > 1 else ''} confidentiel{'s' if sensitive > 1 else ''}",
                                        f"+ {sensitive} confidential email{'s' if sensitive > 1 else ''}"), "url": inbox})
        if len(lines) == 1 and not sensitive:
            card_url = safe_source_url(getattr(lines[0], "url", "")) or inbox
            items = []
    else:
        title = _pick(lang, f"{total} message{'s' if total > 1 else ''} t'attend{'ent' if total > 1 else ''}",
                      f"{total} message{'s' if total > 1 else ''} waiting") if total else _pick(
                          lang, "Boîte propre, rien d'important", "Inbox clear, nothing important")
    keywords = list(MAIL_WORDS)
    if include_mails:
        for line in lines:
            keywords.extend(_words(line.de))
            keywords.extend(_words(line.objet))
    return _card("mails", "mails", "plum", meta, title, items,
                 _pick(lang, "Résume mes mails importants du jour.", "Summarize my important emails from today."), keywords,
                 url=card_url, label=_pick(lang, "Ouvrir Gmail", "Open Gmail"))


def _news_cards(facts: object, lang: object) -> list[dict]:
    cards = []
    for index, brief in enumerate(tuple(getattr(facts, "breves", None) or ())[:NEWS_MAX]):
        source = str(brief.source or "").upper()[:22]
        head = _pick(lang, "ACTU", "NEWS") if getattr(brief, "kind", "news") == "news" else _pick(lang, "LETTRE", "NEWSLETTER")
        meta = f"{head} · {source}" if source else head
        is_news = getattr(brief, "kind", "news") == "news"
        link = safe_source_url(getattr(brief, "url", "")) or (
            "https://news.google.com/search?q=" + urllib.parse.quote_plus(str(brief.titre)[:100]) if is_news
            else "https://mail.google.com/mail/u/0/#inbox")
        cards.append(_card(f"news-{index}", "news", "gold" if index % 2 == 0 else "plum", meta, brief.titre,
                           [brief.resume] if brief.resume else [],
                           _pick(lang, f"Approfondis ce sujet du topo : {brief.titre}", f"Go deeper on this topic from my brief: {brief.titre}"),
                           (source, *_words(brief.titre), *list(_words(brief.resume))[:6]), url=link,
                           label=(_pick(lang, "Lire l'article", "Read article") if is_news else _pick(lang, "Lire dans Gmail", "Open in Gmail"))))
    return cards


def snapshot_from_collected(day: Date, facts: object, plan: object, lang: object = "fr", include_mails: bool = True) -> dict:
    """Cartes du jour à partir de faits déjà filtrés. Rien de brut : ni corps de mail, ni mail sensible, ni adresse."""
    loc = "en" if _is_en(lang) else "fr"
    cards = [c for c in (_weather_card(facts, loc), _calendar_card(facts, day, loc), _tasks_card(facts, loc),
                         _mails_card(plan, loc, include_mails), *_news_cards(facts, loc)) if c][:CARDS_MAX]
    tomorrow = (day + timedelta(days=1)).isoformat()
    scanned_mail = bool(getattr(plan, "lines", ()) or getattr(plan, "sensibles", 0) or getattr(plan, "skipped", 0)
                        or getattr(facts, "breves", ()))
    ahead = any(a.jour == tomorrow for a in tuple(getattr(facts, "agenda", None) or ()))
    return {"date": day.isoformat(), "window_from": (day - timedelta(days=1)).isoformat() if scanned_mail else day.isoformat(),
            "window_to": tomorrow if ahead else day.isoformat(), "lang": loc, "cards": cards}


# ------------------------------------------------------------------ segments (qui parle de quelle carte, et quand)
def spoken_tagged(script: object, include_mails: bool) -> list[tuple[str, str, str]]:
    """(partie, texte, sujet) dans l'ordre exact de `topo_script.spoken_lines` pour caler chaque réplique sur sa carte."""
    from .topo_script import mails_sentence   # import tardif : topo_script importe beaucoup
    said = [r for r in script.repliques if r.partie != "mails"]
    rows = [(r.partie, r.texte, getattr(r, "sujet", "") or "") for r in said]
    spots = [i for i, r in enumerate(said) if r.partie == "ouverture"]
    at = spots[-1] + 1 if spots else 0
    if include_mails and getattr(script, "mail_lines", ()):
        for offset, rep in enumerate(script.mail_lines):
            rows.insert(at + offset, ("mails", rep.texte, "mails"))
    elif script.mails > 0:
        rows.insert(at, ("mails", mails_sentence(script.mails, getattr(script, "lang", "fr")), "mails"))
    return rows


def spoken_rows(script: object, include_mails: bool) -> list[tuple[str, str]]:
    """(partie, texte) dans l'ordre exact de `topo_script.spoken_lines` : la voix et la page ne se décalent jamais."""
    return [(part, text) for part, text, _ in spoken_tagged(script, include_mails)]


def _pool_for_part(part: str, ids: Sequence[str]) -> list[str]:
    """Cartes autorisées pour cette partie : empêche un mot banal d'allumer une actu pendant l'ouverture ou inversement."""
    if part == "mails":
        return ["mails"] if "mails" in ids else []
    if part == "discussion2":
        news = [cid for cid in ids if cid.startswith("news-")]
        return news or list(ids)
    if part in ("discussion1", "rappel"):
        plan = [cid for cid in ("calendar", "tasks") if cid in ids]
        return plan or (["weather"] if "weather" in ids else [cid for cid in ids if cid != "mails"] or list(ids))
    if part in ("ouverture", "liens"):
        core = [cid for cid in ("weather", "calendar", "tasks") if cid in ids]
        return core or [cid for cid in ids if cid != "mails"] or list(ids)
    return list(ids)


def _row_weight(text: str) -> float:
    words = len(re.findall(r"\S+", text))
    pauses = len(re.findall(r"[.!?…]+", text)) * 0.22 + text.count(",") * 0.10
    return max(0.55, words / SAY_WORDS_PER_S + pauses + PAUSE_S)


def _allocate_times(weights: Sequence[float], total: float,
                    chunks: Sequence[tuple[int, float]]) -> list[tuple[float, float]]:
    """Répartit [0, total] sur chaque réplique ; quand les durées réelles des blocs Gemini sont connues, ancre chaque bloc."""
    valid_chunks = (
        bool(chunks)
        and sum(int(n) for n, _ in chunks) == len(weights)
        and all(int(n) > 0 and float(s) > 0 for n, s in chunks)
    )
    out: list[tuple[float, float]] = []
    if valid_chunks:
        raw_total = sum(float(s) for _, s in chunks) or 1.0
        chunk_scale = total / raw_total
        idx, cursor = 0, 0.0
        for count, sec in chunks:
            block_dur = float(sec) * chunk_scale
            sub = weights[idx:idx + int(count)]
            idx += int(count)
            sub_scale = block_dur / (sum(sub) or 1.0)
            for w in sub:
                end = cursor + w * sub_scale
                out.append((cursor, end))
                cursor = end
        return out
    scale = total / (sum(weights) or 1.0)
    cursor = 0.0
    for w in weights:
        end = cursor + w * scale
        out.append((cursor, end))
        cursor = end
    return out


def _default_card(part: str, ids: Sequence[str]) -> str:
    order = {"ouverture": ("weather", "calendar", "tasks"), "discussion1": ("calendar", "tasks", "weather"),
             "liens": ("calendar", "tasks", "news-0"), "discussion2": ("news-0", "news-1", "news-2", "news-3", "news-4"),
             "rappel": ("tasks", "calendar", "weather"), "mails": ("mails",)}.get(part, ())
    for cid in order:
        if cid in ids:
            return cid
    return ids[0] if ids else ""


def build_segments(rows: Sequence[tuple], cards: Sequence[dict], duration_s: float,
                   chunks: Sequence[tuple[int, float]] = ()) -> list[dict]:
    """Tranches `{card_id, start_s, end_s, partie}` couvrant [0, durée] : chaque réplique va à la carte dont elle parle."""
    ids = [c["id"] for c in cards]
    if not ids or not rows:
        return []
    tagged = [(row[0], row[1], row[2] if len(row) > 2 else "") for row in rows]
    keys = {c["id"]: tuple(c.get("keywords") or ()) for c in cards}
    weights = [_row_weight(text) for _, text, _ in tagged]
    total = max(1.0, float(duration_s))
    spans = _allocate_times(weights, total, chunks)
    picks: list[str] = []
    locked: list[bool] = []
    prev_card, prev_part, news_turn = "", "", -1
    for part, text, sujet in tagged:
        if sujet and sujet in ids:
            pick, is_locked = sujet, True
        elif part == "mails" and "mails" in ids:
            pick, is_locked = "mails", True
        else:
            is_locked = False
            flat = _norm(text)
            tokens = set(re.findall(r"[a-z0-9]+", flat))
            pool = _pool_for_part(part, ids)
            scores = {cid: _hits(flat, tokens, keys.get(cid, ())) for cid in pool}
            if part == "discussion2":
                best = max(pool, key=lambda cid: scores.get(cid, 0), default="")
                if best and scores.get(best, 0) > 0:
                    pick = best
                elif prev_part == "discussion2" and prev_card in pool:
                    pick = prev_card
                else:
                    news_turn += 1
                    pick = pool[min(news_turn, len(pool) - 1)] if pool else _default_card(part, ids)
            else:
                best = max(pool, key=lambda cid: (scores.get(cid, 0), cid == prev_card), default="")
                top = scores.get(best, 0) if best else 0
                cur = scores.get(prev_card, 0) if prev_card in pool else 0
                if top > 0 and (prev_card not in pool or top > cur):
                    pick = best
                elif top > 0 and prev_card in pool:
                    pick = prev_card
                elif part == prev_part and prev_card in pool:
                    pick = prev_card
                else:
                    pick = _default_card(part, pool)
        picks.append(pick)
        locked.append(is_locked)
        prev_card, prev_part = pick, part
    for i in range(1, len(picks) - 1):   # lisse un saut isolé sur une seule réplique libre (jamais sur un sujet fixe)
        if not locked[i] and tagged[i - 1][0] == tagged[i][0] == tagged[i + 1][0] and picks[i - 1] == picks[i + 1] != picks[i]:
            picks[i] = picks[i - 1]
    out: list[dict] = []
    for (part, _, _), pick, (start, end) in zip(tagged, picks, spans):
        if out and out[-1]["card_id"] == pick:
            out[-1]["end_s"] = round(end, 1)
        else:
            out.append({"card_id": pick, "start_s": round(start, 1), "end_s": round(end, 1), "partie": part})
    if out:
        out[0]["start_s"] = 0.0
        out[-1]["end_s"] = round(total, 1)
    return out


def finalize_brief(snapshot: dict, script: object, include_mails: bool, duration_s: float,
                   chunks: Sequence[tuple[int, float]] = ()) -> dict:
    """Brouillon + script + durée réelle de l'audio -> fichier du jour (sans les mots-clés internes)."""
    cards = [dict(c) for c in snapshot.get("cards", [])]
    segments = build_segments(spoken_tagged(script, include_mails), cards, duration_s, chunks=chunks)
    for card in cards:
        card.pop("keywords", None)
    return {"date": snapshot.get("date", ""), "window_from": snapshot.get("window_from", ""),
            "window_to": snapshot.get("window_to", ""), "lang": snapshot.get("lang", "fr"),
            "duration_s": max(0, int(round(float(duration_s)))), "cards": cards, "segments": segments}


def fallback_brief_from_script(date: str, rows: Sequence[dict], duration_s: float = 0, lang: str = "fr") -> dict:
    """Un topo sans fichier de cartes (fait avant la 2.10) : quelques cartes tirées du script, réparties dans le temps."""
    texts = [str(r.get("texte") or "").strip() for r in rows if isinstance(r, dict) and str(r.get("texte") or "").strip()]
    if not texts:
        return {"date": date, "window_from": date, "window_to": date, "lang": lang, "duration_s": 0, "cards": [], "segments": []}
    groups = min(4, max(1, math.ceil(len(texts) / 3)))
    size = math.ceil(len(texts) / groups)
    chunks = [texts[i:i + size] for i in range(0, len(texts), size)]
    en = _is_en(lang)
    cards = [_card(f"part-{i}", "script", "gold" if i % 2 == 0 else "plum",
                   f"TOPO · {i + 1}/{len(chunks)}" if not en else f"BRIEF · {i + 1}/{len(chunks)}", _clip(chunk[0], 110), [], "", ())
             for i, chunk in enumerate(chunks)]
    estimate = sum(max(1.2, len(t.split()) / SAY_WORDS_PER_S) + PAUSE_S for t in texts)
    total = float(duration_s) if duration_s and duration_s > 0 else estimate
    weights = [sum(max(1.2, len(t.split()) / SAY_WORDS_PER_S) + PAUSE_S for t in chunk) for chunk in chunks]
    scale = total / sum(weights)
    segments, cursor = [], 0.0
    for i, weight in enumerate(weights):
        end = cursor + weight * scale
        segments.append({"card_id": f"part-{i}", "start_s": round(cursor, 1), "end_s": round(end, 1), "partie": "script"})
        cursor = end
    segments[-1]["end_s"] = round(total, 1)
    for card in cards:
        card.pop("keywords", None)
    return {"date": date, "window_from": date, "window_to": date, "lang": "en" if en else "fr",
            "duration_s": int(round(total)), "cards": cards, "segments": segments}
