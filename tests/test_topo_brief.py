"""2.10 : topo matinal en cartes (`topo_brief`), compteur de mails écartés, fichier privé du jour, route `GET /api/topo/brief` et
fonctions pures de la page (`clovis/ui/src/js/topo-brief.js`, exécutées sous node). Aucun réseau."""
from __future__ import annotations

import json
import shutil
import subprocess
from datetime import date
from pathlib import Path
from types import SimpleNamespace

import pytest

from clovis import topo_brief, topo_facts, topo_mail, topo_script
from clovis.topo_extract import Brief
from clovis.topo_facts import AgendaItem, MailLine, MailPlan, Replique, TaskItem
from clovis.topo_weather import WeatherDay
from tests.test_topo_routes import env  # noqa: F401  (fixture)
from tests.topo_auto_harness import FakeAuth, FakeGoogle

ROOT = Path(__file__).resolve().parent.parent
JS = (ROOT / "clovis" / "ui" / "src" / "js" / "topo-brief.js").read_bytes().decode("utf-8")
NODE = shutil.which("node")
DAY = date(2026, 12, 9)


def facts(**over) -> SimpleNamespace:
    base = dict(
        meteo=(WeatherDay("2026-12-09", "Liège", 3, 8, 60, "pluie"), WeatherDay("2026-12-10", "Liège", 1, 6, 10, "couvert")),
        agenda=(AgendaItem("2026-12-09", "11:30", "12:30", "Coiffeur"), AgendaItem("2026-12-10", "09:00", "10:00", "Dentiste")),
        taches=(TaskItem("Acheter du pain", "2026-12-09"), TaskItem("Appeler Marc", "")),
        breves=(Brief("Le Monde", "Budget voté", "Le Parlement a voté le budget cette nuit.", kind="news"),
                Brief("Tech Hebdo", "Nouvelle puce", "Un fabricant annonce une puce plus sobre.", kind="newsletter")))
    base.update(over)
    return SimpleNamespace(**base)


PLAN = MailPlan(lines=(MailLine("Alice Martin", "Projet Q1"), MailLine("Bob", "Déjeuner")), sensibles=2,
                excerpts=("Le client confirme la réunion à 14 heures.", ""), skipped=14)


# ---------------------------------------------------------------- mails écartés
def test_read_mails_counts_the_mails_it_set_aside():
    google = FakeGoogle()
    google.add_mail("m_human", "Alice <alice@example.org>", "Contrat signé", "On signe demain à 10h.", labels=("INBOX", "IMPORTANT"), date_ms=1000)
    google.add_mail("m_noreply", "Service <no-reply@tool.example>", "Vérification", "Votre code", labels=("INBOX",), date_ms=950)
    google.add_mail("m_bulk", "Updates <team@service.example>", "Digest", "Nouveautés", extra={"Precedence": "bulk"}, labels=("INBOX",), date_ms=900)
    google.add_mail("m_promo", "Shop <promo@shop.example>", "Promo -50%", "Offre", labels=("INBOX", "CATEGORY_PROMOTIONS"), date_ms=800)
    batch = topo_mail.read_mails(FakeAuth(google), lambda sender: False, contacts_ok=True)
    assert [m.id for m in batch.personal] == ["m_human"] and batch.skipped == 3
    assert topo_facts.split_mails(batch).skipped == 3


# ---------------------------------------------------------------- cartes FR / EN
def cards_of(snapshot: dict) -> dict:
    return {c["id"]: c for c in snapshot["cards"]}


def texts(items: list) -> list:
    return [i["text"] if isinstance(i, dict) else i for i in items]


def test_cards_in_french():
    snap = topo_brief.snapshot_from_collected(DAY, facts(), PLAN, "fr", include_mails=True)
    cards = cards_of(snap)
    assert list(cards) == ["weather", "calendar", "tasks", "mails", "news-0", "news-1"]
    assert cards["weather"]["meta"] == "LIÈGE · 3° / 8°C" and cards["weather"]["title"] == "Pluie, pluie 60 %"
    assert cards["weather"]["items"] == ["Demain : couvert (1° / 6°)"]
    assert texts(cards["calendar"]["items"]) == ["11:30 · Coiffeur", "Demain 09:00 · Dentiste"]
    assert cards["tasks"]["meta"] == "TÂCHES · 2 À FAIRE" and "Acheter du pain (2026-12-09)" in texts(cards["tasks"]["items"])
    assert cards["mails"]["meta"] == "MAILS · 14 PUBS IGNORÉES" and cards["mails"]["title"] == "4 mails importants"
    assert "Alice Martin : Projet Q1 — Le client confirme la réunion à 14 heures." in texts(cards["mails"]["items"])
    assert texts(cards["mails"]["items"])[-1] == "+ 2 messages confidentiels"
    assert cards["news-0"]["meta"] == "ACTU · LE MONDE" and cards["news-1"]["meta"].startswith("LETTRE")
    assert snap["window_from"] == "2026-12-08" and snap["window_to"] == "2026-12-10" and snap["lang"] == "fr"


def test_cards_in_english_translate_the_weather_and_labels():
    snap = topo_brief.snapshot_from_collected(DAY, facts(), PLAN, "en", include_mails=True)
    cards = cards_of(snap)
    assert cards["weather"]["meta"] == "LIÈGE · 3° / 8°C" and cards["weather"]["title"] == "Rain, 60% chance of rain"
    assert cards["weather"]["items"] == ["Tomorrow: overcast (1° / 6°)"]
    assert texts(cards["calendar"]["items"])[1] == "Tomorrow 09:00 · Dentiste"
    assert cards["tasks"]["meta"] == "TASKS · 2 DUE"
    assert cards["mails"]["meta"] == "INBOX · 14 PROMOS SKIPPED" and texts(cards["mails"]["items"])[-1] == "+ 2 confidential emails"
    assert cards["news-0"]["meta"] == "NEWS · LE MONDE" and cards["news-1"]["meta"].startswith("NEWSLETTER")
    assert snap["lang"] == "en"


def test_mail_card_never_names_a_sensitive_mail_and_hides_everything_when_mails_are_off():
    only_private = MailPlan(lines=(), sensibles=3, skipped=0)
    snap = topo_brief.snapshot_from_collected(DAY, facts(), only_private, "fr", include_mails=True)
    mails = cards_of(snap)["mails"]
    assert mails["title"] == "3 messages t'attendent" and mails["items"] == [] and mails["meta"] == "MAILS · 3 IMPORTANTS"
    off = cards_of(topo_brief.snapshot_from_collected(DAY, facts(), PLAN, "fr", include_mails=False))["mails"]
    assert off["items"] == [] and "Alice" not in json.dumps(off, ensure_ascii=False) and off["title"] == "4 messages t'attendent"


def test_no_data_means_no_card_and_a_single_day_window():
    snap = topo_brief.snapshot_from_collected(DAY, facts(meteo=None, agenda=(), taches=(), breves=()), MailPlan(), "fr")
    assert snap["cards"] == [] and snap["window_from"] == snap["window_to"] == "2026-12-09"


# ---------------------------------------------------------------- segments
def script(mail_lines=(), mails=0) -> topo_script.Script:
    rows = [("ouverture", "Bonjour Alex, il pleut à Liège, prends un parapluie."), ("ouverture", "Et ce matin, ton rendez-vous chez le coiffeur."),
            ("discussion1", "Tu dois aussi acheter du pain avant ce soir."), ("liens", "Passons à l'actualité."),
            ("discussion2", "Le Monde annonce que le budget est voté."), ("discussion2", "Reste à voir ce que cela change."),
            ("discussion2", "Tech Hebdo parle d'une puce plus sobre."), ("rappel", "N'oublie pas ton rendez-vous.")]
    return topo_script.Script("2026-12-09", "solo", ("ouverture", "discussion1", "liens", "discussion2", "rappel"),
                              tuple(Replique(i + 1, p, "A", text) for i, (p, text) in enumerate(rows)), mails=mails, mail_lines=mail_lines)


def test_spoken_rows_follow_the_voice_line_for_line():
    for include, mail_lines, mails in ((False, (), 0), (False, (), 2), (True, (Replique(0, "mails", "A", "Un mail d'Alice."),), 1)):
        built = script(mail_lines, mails)
        assert [t for _, t in topo_brief.spoken_rows(built, include)] == [l.texte for l in topo_script.spoken_lines(built, include)]


def test_segments_cover_the_whole_audio_and_follow_each_subject():
    snap = topo_brief.snapshot_from_collected(DAY, facts(), PLAN, "fr")
    brief = topo_brief.finalize_brief(snap, script((Replique(0, "mails", "A", "Un mail d'Alice Martin : Projet Q1."),), 1), True, 120)
    segs = brief["segments"]
    assert segs[0]["start_s"] == 0 and segs[-1]["end_s"] == 120 and brief["duration_s"] == 120
    assert all(a["end_s"] == b["start_s"] for a, b in zip(segs, segs[1:])) and all(s["end_s"] > s["start_s"] for s in segs)
    order = [s["card_id"] for s in segs]
    assert order[0] == "weather" and "calendar" in order and "mails" in order and "tasks" in order
    assert "news-0" in order and "news-1" in order and order.index("news-0") < order.index("news-1")
    assert all("keywords" not in c for c in brief["cards"])
    assert next(s for s in segs if s["card_id"] == "mails")["partie"] == "mails"


def test_segments_do_not_confuse_a_word_inside_another_word():
    cards = [{"id": "weather", "keywords": ["sun"]}, {"id": "tasks", "keywords": ["tache"]}]
    rows = [("ouverture", "Sunday is quiet")]
    assert topo_brief.build_segments(rows, cards, 10)[0]["card_id"] == "weather"   # défaut de la partie, pas un mot trouvé
    assert topo_brief._hits("sunday is quiet", {"sunday", "is", "quiet"}, ["sun"]) == 0


def test_fallback_brief_from_a_script_without_cards():
    rows = [{"qui": "A", "texte": f"Phrase numéro {i} du topo."} for i in range(10)]
    brief = topo_brief.fallback_brief_from_script("2026-12-09", rows, 90, "en")
    assert 1 <= len(brief["cards"]) <= 4 and brief["cards"][0]["meta"].startswith("BRIEF") and brief["duration_s"] == 90
    assert brief["segments"][0]["start_s"] == 0 and brief["segments"][-1]["end_s"] == 90
    assert topo_brief.fallback_brief_from_script("2026-12-09", [], 0)["cards"] == []


# ---------------------------------------------------------------- fichier du jour (TopoMorning)
def test_morning_writes_the_private_brief_and_sweeps_old_ones(tmp_path):
    from tests.test_topo_morning import Rig
    rig = Rig(tmp_path)
    day = rig.auto._today()
    rig.maker.brief_of = lambda key: topo_brief.snapshot_from_collected(date.fromisoformat(day), facts(), PLAN, "fr")
    old = rig.dir / "topo-2020-01-01-brief.json"
    old.write_text("{}", encoding="utf-8")
    rig.kick("minuteur")
    written = json.loads((rig.dir / f"topo-{day}-brief.json").read_text(encoding="utf-8"))
    assert written["date"] == day and written["duration_s"] == 300 and written["cards"] and written["segments"]
    rig.auto._sweep(day)
    assert not old.exists() and (rig.dir / f"topo-{day}-brief.json").exists()


# ---------------------------------------------------------------- route
def test_brief_route_needs_the_key_and_a_desk(env):  # noqa: F811
    harness, world = env
    assert harness.call("/api/topo/brief", None, key=None)[0] == 401
    assert harness.call("/api/topo/brief", None, key="mauvaise")[0] == 401


def test_brief_route_states(env):  # noqa: F811
    harness, world = env
    status, body = harness.call("/api/topo/brief")
    assert status == 200 and body["available"] is False and body["status"] == "empty" and body["cards"] == [] and body["audio"] is None
    today = world.desk._now_local().date().isoformat()
    auto = world.desk.dir / "auto"
    auto.mkdir(parents=True, exist_ok=True)
    (auto / f"topo-{today}-script.json").write_text(json.dumps({"date": today, "lines": [{"qui": "A", "texte": "Bonjour Alex."}]}), encoding="utf-8")
    body = harness.call("/api/topo/brief")[1]
    assert body["available"] is True and body["status"] == "ready" and body["cards"][0]["id"] == "part-0"
    snap = topo_brief.snapshot_from_collected(date.fromisoformat(today), facts(), PLAN, "fr")
    full = topo_brief.finalize_brief(snap, script(), True, 100)
    (auto / f"topo-{today}-brief.json").write_text(json.dumps(full, ensure_ascii=False), encoding="utf-8")
    body = harness.call("/api/topo/brief")[1]
    assert body["cards"][0]["id"] == "weather" and body["duration_s"] == 100 and body["segments"][-1]["end_s"] == 100
    assert set(body) == {"available", "status", "error_code", "date", "window_from", "window_to", "lang", "duration_s", "audio", "cards", "segments", "can_play", "weather_now"}
    assert body["error_code"] == ""
    world.desk.audio_state = lambda: {"date": today, "state": "paused", "position_s": 12, "age_s": 1.5, "duration_s": 100}
    body = harness.call("/api/topo/brief")[1]
    assert body["status"] == "paused" and body["audio"] == {"id": "topo:" + today, "state": "paused", "position_s": 12, "age_s": 1.5, "duration_s": 100}


def test_state_and_events_stay_free_of_card_content(env):  # noqa: F811
    harness, world = env
    body = harness.call("/api/topo/state")[1]
    assert set(body) == {"enabled", "reason", "today", "last_fetch", "rev", "auto"}


# ---------------------------------------------------------------- page : fonctions pures sous node
HEAD = JS[:JS.index("  // --- affichage")]


def run_js(steps: str):
    if NODE is None:
        pytest.skip("node absent")
    script_text = "const t = (key) => key;\n" + HEAD + "\nprocess.stdout.write(JSON.stringify((() => {\n" + steps + "\n})()));"
    out = subprocess.run([NODE, "-"], input=script_text.encode("utf-8"), capture_output=True, timeout=30)
    assert out.returncode == 0, out.stderr.decode("utf-8", "replace")
    return json.loads(out.stdout.decode("utf-8"))


def test_countdown_counts_down_and_shows_the_total_before_the_start():
    out = run_js("""return [tbFormatCountdown(0, 145, false), tbFormatCountdown(0, 145, true), tbFormatCountdown(31, 145, true),
      tbFormatCountdown(144.2, 145, true), tbFormatCountdown(145, 145, true), tbFormatCountdown(999, 145, true),
      tbFormatCountdown(10, 0, true), tbFormatCountdown(10, null, false), tbFormatCountdown(10, 4000, true)];""")
    assert out == ["02:25", "-02:25", "-01:54", "-00:01", "00:00", "00:00", "--:--", "--:--", "-1:06:30"]


def test_date_range_in_both_languages():
    out = run_js("""return [tbFormatDateRange("2026-12-09", "2026-12-08", "2026-12-09", "fr-BE"),
      tbFormatDateRange("2026-12-09", "2026-12-09", "2026-12-09", "fr-BE"), tbFormatDateRange("2026-12-09", "2026-12-08", "2026-12-10", "en"),
      tbFormatDateRange("2026-12-01", "2026-11-30", "2026-12-01", "en"), tbFormatDateRange("", "", "", "en"), tbFormatDateRange("2026-12-09", "x", "y", "en")];""")
    import re
    assert re.fullmatch(r"8\s*[–-]\s*9\s+déc\.?", out[0]) and re.fullmatch(r"9\s+déc\.?", out[1])
    assert re.fullmatch(r"Dec\s+8\s*[–-]\s*10", out[2]) and re.fullmatch(r"Nov\s+30\s*[–-]\s*Dec\s+1", out[3])
    assert out[4] == "" and out[5] == "Dec 9"


def test_active_card_follows_the_playing_position_only():
    out = run_js("""const segs = [{card_id: "weather", start_s: 0, end_s: 10}, {card_id: "calendar", start_s: 10, end_s: 20}];
      return [tbActiveCardId(segs, 0, true), tbActiveCardId(segs, 9.9, true), tbActiveCardId(segs, 10, true), tbActiveCardId(segs, 99, true),
      tbActiveCardId(segs, 5, false), tbActiveCardId([], 5, true), tbActiveCardId(null, 5, true)];""")
    assert out == ["weather", "weather", "calendar", "calendar", "", "", ""]


def test_equalizer_is_flat_without_voice_and_follows_the_real_level():
    out = run_js("""const flat = tbEqBarsFromLevel(0, [0.9, 0.9, 0.9, 0.9, 0.9]);
      let hist = [0, 0, 0, 0, 0], last = null;
      for (const level of [0.2, 0.9, 0.5, 0.8, 0.6]) { last = tbEqBarsFromLevel(level, hist); hist = last.hist; }
      const quiet = tbEqBarsFromLevel(0.9, [0, 0, 0, 0, 0]);
      return { flat, last, quiet, after: tbEqBarsFromLevel(0.02, hist) };""")
    assert out["flat"] == {"bars": [0.14] * 5, "hist": [0] * 5} and out["after"]["bars"] == [0.14] * 5 and out["after"]["hist"] == [0] * 5
    assert len(set(out["last"]["bars"])) > 1 and max(out["last"]["bars"]) <= 1 and min(out["last"]["bars"]) > 0.14
    assert out["quiet"]["bars"][:4] == [0.14] * 4 and out["quiet"]["bars"][4] > 0.5   # un seul instant : seule la dernière barre bouge


def test_the_fragment_is_safe_javascript_source():
    assert "\r" not in JS and "console." not in JS
    assert JS.count("innerHTML") == 1 and "icon.innerHTML = TB_ICONS" in JS   # seul texte HTML : les icônes du fichier
    assert 'api("/api/topo/brief")' in JS and "fetch(" not in JS
    if NODE is not None:
        path = ROOT / "clovis" / "ui" / "src" / "js" / "topo-brief.js"
        assert subprocess.run([NODE, "--check", str(path)], capture_output=True, timeout=30).returncode == 0


# ---------------------------------------------------------------- liens de source (2.10)
CAL = "https://calendar.google.com/calendar/event?eid=abc"
TASK = "https://tasks.google.com/task/xyz"
ARTICLE = "https://www.lemonde.fr/article/budget.html"


def linked_facts() -> SimpleNamespace:
    return facts(agenda=(AgendaItem("2026-12-09", "11:30", "12:30", "Coiffeur", CAL), AgendaItem("2026-12-09", "15:00", "16:00", "Dentiste")),
                 taches=(TaskItem("Acheter du pain", "2026-12-09", TASK), TaskItem("Appeler Marc", "")),
                 breves=(Brief("Le Monde", "Budget voté", "Le Parlement a voté le budget.", "news", ARTICLE),
                         Brief("Tech Hebdo", "Nouvelle puce", "Une puce plus sobre.", "newsletter", "https://mail.google.com/mail/u/0/#all/abc123"),
                         Brief("Blog", "Sans lien", "Un billet.", "news", "")))


def test_every_card_has_a_source_and_items_link_to_their_own_item():
    plan = MailPlan(lines=(MailLine("Alice", "Projet", "https://mail.google.com/mail/u/0/#all/m1"), MailLine("Bob", "Déjeuner")), sensibles=1)
    cards = cards_of(topo_brief.snapshot_from_collected(DAY, linked_facts(), plan, "fr"))
    assert cards["weather"]["url"].startswith("https://www.google.com/search?q=m%C3%A9t%C3%A9o+") and cards["weather"]["source_label"] == "Voir la météo"
    assert cards["calendar"]["url"] == "https://calendar.google.com/calendar/u/0/r/day/2026/12/9" and cards["calendar"]["source_label"] == "Ouvrir l'agenda"
    assert [i["url"] for i in cards["calendar"]["items"]] == [CAL, "https://calendar.google.com/calendar/u/0/r/day/2026/12/9"]
    assert cards["tasks"]["url"] == "https://tasks.google.com/" and [i["url"] for i in cards["tasks"]["items"]] == [TASK, "https://tasks.google.com/"]
    mails = cards["mails"]
    assert mails["url"] == "https://mail.google.com/mail/u/0/#inbox" and mails["source_label"] == "Ouvrir Gmail"
    assert [i["url"] for i in mails["items"]] == ["https://mail.google.com/mail/u/0/#all/m1", "https://mail.google.com/mail/u/0/#inbox",
                                                  "https://mail.google.com/mail/u/0/#inbox"]
    assert cards["news-0"]["url"] == ARTICLE and cards["news-0"]["source_label"] == "Lire l'article"
    assert cards["news-1"]["url"] == "https://mail.google.com/mail/u/0/#all/abc123" and cards["news-1"]["source_label"] == "Lire dans Gmail"
    assert cards["news-2"]["url"].startswith("https://news.google.com/search?q=Sans")
    en = cards_of(topo_brief.snapshot_from_collected(DAY, linked_facts(), plan, "en"))
    assert en["weather"]["source_label"] == "Open weather" and en["news-0"]["source_label"] == "Read article" and en["mails"]["source_label"] == "Open Gmail"


def test_a_single_event_task_or_mail_opens_exactly_that_item():
    one = facts(agenda=(AgendaItem("2026-12-09", "11:30", "12:30", "Coiffeur", CAL),), taches=(TaskItem("Pain", "", TASK),), breves=())
    cards = cards_of(topo_brief.snapshot_from_collected(DAY, one, MailPlan(lines=(MailLine("Alice", "Projet", "https://mail.google.com/mail/u/0/#all/m1"),)), "fr"))
    assert cards["calendar"]["url"] == CAL and cards["tasks"]["url"] == TASK and cards["mails"]["url"] == "https://mail.google.com/mail/u/0/#all/m1"


def test_unsafe_links_are_dropped_and_fall_back_to_the_app_home():
    bad = facts(agenda=(AgendaItem("2026-12-09", "11:30", "12:30", "Coiffeur", "javascript:alert(1)"),),
                taches=(TaskItem("Pain", "", "http://tasks.example/x"),), breves=(Brief("X", "Titre", "Texte", "news", "https://user:pw@evil.example/a"),))
    cards = cards_of(topo_brief.snapshot_from_collected(DAY, bad, MailPlan(lines=(MailLine("A", "B", "https://127.0.0.1:8765/x"),)), "fr"))
    assert cards["calendar"]["url"].startswith("https://calendar.google.com/") and cards["tasks"]["url"] == "https://tasks.google.com/"
    assert cards["news-0"]["url"].startswith("https://news.google.com/search") and cards["mails"]["url"] == "https://mail.google.com/mail/u/0/#inbox"
    for text in ("javascript:alert(1)", "http://example.com", "https://localhost/x", "https://10.0.0.1/x", "https://a b.example/", "data:text/html,x", ""):
        assert topo_brief.safe_source_url(text) == "", text
    assert topo_brief.safe_source_url("https://www.lemonde.fr/a?b=1#c") == "https://www.lemonde.fr/a?b=1#c"


def test_links_never_reach_the_model_nor_a_sensitive_item():
    from clovis.topo_mail import RawMail
    mails = (RawMail("m1", "Alice <alice@example.org>", "Projet Q1", "Le projet avance bien cette semaine pour tout le monde.", 1, "perso"),
             RawMail("m2", "Cabinet <me@cabinet.example>", "Audience tribunal", "Dossier juridique confidentiel.", 2, "perso"))
    plan = topo_facts.split_mails(topo_mail.MailBatch(personal=mails))
    assert [l.url for l in plan.lines] == ["https://mail.google.com/mail/u/0/#all/m1"] and plan.sensibles == 1
    sent = topo_facts.build_facts(DAY, facts().meteo, linked_facts().agenda, linked_facts().taches, linked_facts().breves)
    assert "http" not in json.dumps(sent.as_dict(), ensure_ascii=False)
    odd = RawMail("m 3/../x", "Zoe <zoe@example.org>", "Salut", "Un message assez long pour passer le filtre sans souci.", 3, "perso")
    assert topo_facts.split_mails(topo_mail.MailBatch(personal=(odd,))).lines[0].url == ""


def test_calendar_and_tasks_keep_only_google_links():
    from clovis import gcal, gtasks
    google = FakeGoogle()
    google.event("Point", DAY, 9, 0, 10, 0)
    google.event("Autre", DAY, 11, 0, 12, 0)
    google.events[0]["htmlLink"] = CAL
    google.events[1]["htmlLink"] = "https://evil.example/event"
    rows = gcal.list_events(FakeAuth(google), "2026-12-09T00:00", days=1)
    assert rows[0]["url"] == CAL and "url" not in rows[1]
    google.task("Pain")
    google.task("Lait")
    google.tasks[0]["webViewLink"] = TASK
    google.tasks[1]["webViewLink"] = "https://evil.example/task"
    got = gtasks.list_tasks(FakeAuth(google), 10)
    assert got[0]["url"] == TASK and "url" not in got[1]


RSS = b"""<rss><channel><item><title>Budget vote</title><description>Le Parlement a vote le budget cette nuit.</description>
<link>https://www.lemonde.fr/a/1.html</link></item>
<item><title>Piege</title><description>Un texte sans danger pour le test.</description><link>javascript:alert(1)</link></item>
<item><title>Clair</title><description>Un autre texte.</description><link><![CDATA[https://example.org/x?a=1&amp;b=2]]></link></item></channel></rss>"""
ATOM = b"""<feed xmlns="http://www.w3.org/2005/Atom"><entry><title>Moto</title><summary>Autonomie record.</summary>
<link rel="self" href="https://evil.example/self"/><link rel="alternate" href="https://www.moto.example/a"/></entry>
<entry><title>Sans lien</title><summary>Rien.</summary><link href="http://insecure.example/a"/></entry></feed>"""


def test_feeds_give_a_safe_article_link_and_parse_feed_keeps_its_shape():
    from clovis import topo_news
    items = topo_news.parse_feed_items(RSS, limit=5)
    assert [i[2] for i in items] == ["https://www.lemonde.fr/a/1.html", "", "https://example.org/x?a=1&b=2"]
    atom = topo_news.parse_feed_items(ATOM, limit=5)
    assert [i[2] for i in atom] == ["https://www.moto.example/a", ""]
    assert topo_news.parse_feed(RSS, limit=5) == [(t, s) for t, s, _ in items]
    briefs = topo_news.collect(("tech",), lang="fr", transport=lambda u, t, m: (200, RSS))
    assert briefs[0].url == "https://www.lemonde.fr/a/1.html" and briefs[1].url == ""
    queried = topo_news.collect_queries("Budget", lang="fr", transport=lambda u, t, m: (200, RSS))
    assert queried[0].url == "https://www.lemonde.fr/a/1.html"


def test_safe_url_helper_of_the_page():
    out = run_js("""return ["https://calendar.google.com/calendar/u/0/r/day/2026/12/9", "https://mail.google.com/mail/u/0/#all/abc",
      "https://www.lemonde.fr/a?b=1", "javascript:alert(1)", "http://example.com", "https://127.0.0.1:8765/x", "https://localhost/x",
      "https://user:pass@evil.example/", "data:text/html,x", "https://exa mple.com/", "https://example.com:8443/x", "", null, 5].map(tbSafeUrl);""")
    assert out[:3] == ["https://calendar.google.com/calendar/u/0/r/day/2026/12/9", "https://mail.google.com/mail/u/0/#all/abc", "https://www.lemonde.fr/a?b=1"]
    assert out[3:] == [""] * 11


def test_cards_render_links_without_trusting_them():
    assert "a.target = \"_blank\"" in JS and "a.rel = \"noopener noreferrer\"" in JS and "tbSafeUrl(card.url)" in JS
    assert "ev.stopPropagation()" in JS and "source.click()" in JS and JS.count("innerHTML") == 1


# ---------------------------------------------------------------- correctif relance et erreur (2.11)
def test_manual_quota_and_reset_for_upgrade_purges_brief(tmp_path):
    from clovis import topo_quota
    from tests.test_topo_morning import Rig
    qpath = tmp_path / "topo-auto-jour.json"
    quota = topo_quota.DayQuota(qpath)
    for _ in range(topo_quota.DAY_CAP):
        assert quota.reserve() is True
    assert quota.reserve() is False and quota.remaining() == 0
    for grant_idx in range(topo_quota.MANUAL_MAX_GRANTS):
        assert quota.grant_manual() is True, grant_idx
        assert quota.remaining() == topo_quota.MANUAL_GRANT
        saved = json.loads(qpath.read_text(encoding="utf-8"))
        assert set(saved) == {"date", "n"}
        for _ in range(topo_quota.MANUAL_GRANT):
            assert quota.reserve() is True
        assert quota.reserve() is False
    assert quota.grant_manual() is False
    qpath.write_text("{corrompu", encoding="utf-8")
    assert topo_quota.DayQuota(qpath).grant_manual() is False

    rig = Rig(tmp_path / "rig")
    day = rig.auto._today()
    brief_path = rig.dir / f"topo-{day}-brief.json"
    brief_path.write_text('{"cards": []}', encoding="utf-8")
    rig.auto._making_since = rig.auto._mono()
    assert rig.auto.reset_for_upgrade(day, manual_quota=True) is False
    assert brief_path.exists()
    rig.auto._making_since = None
    assert rig.auto.reset_for_upgrade(day, manual_quota=True) is True
    assert not brief_path.exists() and rig.st["tentatives"] == 0


def test_play_now_recovers_after_budget_failure_and_brief_view_exposes_error(tmp_path):
    from clovis import topo_quota
    from tests.test_topo_morning import Rig, AUDIO
    from clovis.topo_engine import AudioResult
    rig = Rig(tmp_path)
    day = rig.auto._today()
    quota = topo_quota.DayQuota(rig.w.desk.dir / "topo-auto-jour.json")
    for _ in range(topo_quota.DAY_CAP):
        quota.reserve()
    rig.maker._quota = quota
    rig.auto._set(date=day, etat="echec", code="budget", tentatives=2)

    view_err = rig.w.desk.brief_view()
    assert view_err["status"] == "error" and view_err["error_code"] == "budget"

    class FakeStudio:
        name = "gemini"
        def ready(self, cfg):
            return ""
        def render(self, lines, out_path, cfg, workdir, today):
            out_path.write_bytes(AUDIO)
            return AudioResult(out_path, "mp3", 180, len(AUDIO), 500, 0.0, 1)

    rig.auto._engine_of = lambda _cfg: FakeStudio()
    rig.maker.brief_of = lambda key: topo_brief.snapshot_from_collected(date.fromisoformat(day), facts(), PLAN, "fr")
    status, body = rig.w.desk.play_now()
    assert status == 202 and body == {"ok": True, "state": "preparing"}
    rig.auto.join(10)
    assert rig.st["etat"] == "pret" and rig.w.desk._day(day)["card"] is not None
    assert rig.w.desk.brief_view()["status"] == "ready"

    # Si le quota manuel est épuisé, refaire ne détruit JAMAIS le topo existant
    quota.grant_manual = lambda *a, **k: False
    s_refused, b_refused = rig.w.desk.play_now(force=True)
    assert s_refused == 409 and b_refused == {"ok": False, "state": "error", "error": "budget"}
    assert rig.w.desk._day(day)["card"] is not None


def test_error_text_helper_of_the_page():
    out = run_js("""return ["budget", "quota", "cle_refusee", "inconnu", null].map(tbErrorText);""")
    assert out == ["tb_err_budget", "topo_auto_quota", "topo_auto_badkey", "topo_auto_other", "topo_auto_other"]


# ---------------------------------------------------------------- synchro exacte (2.12)
def test_five_news_briefs_produce_five_news_cards():
    five = tuple(Brief(f"Source {i}", f"Sujet {i}", f"Résumé détaillé {i} sur un événement précis.") for i in range(5))
    snap = topo_brief.snapshot_from_collected(DAY, facts(breves=five), MailPlan(), "fr")
    ids = [c["id"] for c in snap["cards"]]
    assert ids == ["weather", "calendar", "tasks", "news-0", "news-1", "news-2", "news-3", "news-4"]


def test_stopwords_do_not_jump_from_personal_section_to_news():
    five = tuple(Brief("Média", f"Programme pour demain jour {i}", "Plusieurs choses demain.") for i in range(5))
    snap = topo_brief.snapshot_from_collected(DAY, facts(breves=five), MailPlan(), "fr")
    rows = [("ouverture", "Bonjour, demain pour la pluie il fait frais."),
            ("discussion1", "Avec les tâches pour aujourd'hui, rien de compliqué.")]
    segs = topo_brief.build_segments(rows, snap["cards"], 40)
    assert all(not s["card_id"].startswith("news-") for s in segs)


def test_write_tags_sujet_and_finalize_brief_locks_each_news_card_with_chunks():
    from clovis.topo_extract import CallBudget
    from tests.topo_auto_harness import FakeModel
    five = tuple(Brief(f"Presse {i}", f"Titre {i}", f"Fait marquant numéro {i} sans ambiguïté.") for i in range(5))
    f = facts(agenda=(), taches=(TaskItem("Payer facture", "2026-12-09"),), breves=five)
    built_facts = topo_facts.build_facts(DAY, f.meteo, f.agenda, f.taches, f.breves, "duo")
    result = topo_script.write(built_facts, (), FakeModel(), {}, CallBudget(lambda: 0.0))
    assert result.script is not None
    tagged_news = [r.sujet for r in result.script.repliques if r.partie == "discussion2"]
    assert all(s.startswith("news-") for s in tagged_news)
    for idx in range(5):
        assert f"news-{idx}" in tagged_news
    snap = topo_brief.snapshot_from_collected(DAY, f, MailPlan(), "fr")
    brief = topo_brief.finalize_brief(snap, result.script, False, 120.0)
    segs = brief["segments"]
    assert [s["card_id"] for s in segs if s["card_id"].startswith("news-")] == [f"news-{i}" for i in range(5)]
    assert abs(sum(s["end_s"] - s["start_s"] for s in segs) - 120.0) <= 0.2

    chunk_rows = [("ouverture", "Mot un", "weather"), ("discussion2", "Actu deux.", "news-0"), ("discussion2", "Actu trois.", "news-1")]
    chunk_segs = topo_brief.build_segments(chunk_rows, snap["cards"], 120.0, chunks=((1, 40.0), (2, 80.0)))
    assert [s["end_s"] for s in chunk_segs] == [40.0, 80.0, 120.0]


def test_smoothing_removes_isolated_single_reply_hop_and_gemini_fills_chunks(tmp_path):
    cards = [{"id": "weather", "keywords": ["pluie"]}, {"id": "tasks", "keywords": ["pain"]}]
    rows = [("ouverture", "Il y a de la pluie aujourd'hui.", ""),
            ("ouverture", "Acheter du pain semble secondaire.", ""),
            ("ouverture", "Bref, prends ton manteau pour la pluie.", "")]
    segs = topo_brief.build_segments(rows, cards, 30)
    assert [s["card_id"] for s in segs] == ["weather"]

    from tests.test_topo_gemini import answer, long_lines, make, mp3, run
    engine, _, _, work, out = make(tmp_path, answer(mp3(1)), answer(mp3(2, 20)))
    res = run(engine, long_lines(), out, work)
    assert len(res.chunks) == 2 and [c[0] for c in res.chunks] == [1, 1] and all(c[1] > 0 for c in res.chunks)
