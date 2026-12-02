"""1.48 L2 : tri des notifications AVANT tout appel au modèle, avis sans modèle, registre, rappels d'accusé, économiseur.

Objectif mesurable : une notification écartée par une règle connue d'avance ne déclenche AUCUN appel au modèle.
"""
import logging
import threading
import time

import pytest

from clovis import copilot, copilot_analysis, llm, notif_ledger, notif_levels, notif_triage, phone, power, server
from clovis.copilot import Copilot, State

WA, TG, GM = "com.whatsapp", "org.telegram.messenger", "com.google.android.gm"
OUTLOOK = "com.microsoft.office.outlook"
T0 = time.mktime(time.strptime("2026-11-28 12:00:00", "%Y-%m-%d %H:%M:%S"))


class Clock:
    def __init__(self, now=T0):
        self.now = now

    def __call__(self):
        return self.now


def ms(clock_now):
    return int(clock_now * 1000)


def push(clock, text="salut", title="Paul", package=WA, tag="t1", key=None, group=False, lines=None):
    when = ms(clock.now)
    messages = lines if lines is not None else [{"sender": title, "text": text, "time": when, "self": False}]
    return {"event": "posted", "key": key or "0|%s|1|%s|10" % (package, tag), "package": package, "tag": tag,
            "posted_at": when, "title": title, "text": text, "conversation": "", "group": group, "messages": messages}


@pytest.fixture
def clock():
    return Clock()


@pytest.fixture
def config():
    return {"notif_levels": {**notif_levels.default_levels(), OUTLOOK: "inform"}}   # 1.69 : Outlook n'est plus un défaut, ici l'utilisateur l'a coché


@pytest.fixture
def models(monkeypatch):
    """Tout appel au modèle est compté : l'analyse du copilote ET le client HTTP du fournisseur."""
    calls = []
    monkeypatch.setattr(llm, "chat_json_config", lambda *a, **k: calls.append("chat") or "{}")
    monkeypatch.setattr(llm, "chat_json", lambda *a, **k: calls.append("chat") or "{}")
    real = copilot_analysis.analyze

    def counting(*args, **kwargs):
        calls.append("analyze")
        return real(*args, **kwargs)

    monkeypatch.setattr(copilot_analysis, "analyze", counting)
    monkeypatch.setattr(copilot_analysis, "investigate", lambda *a, **k: copilot_analysis.empty_investigation())
    return calls


@pytest.fixture
def cop(tmp_path, clock, config, monkeypatch, models):
    monkeypatch.setattr(phone, "contacts", lambda: [])
    monkeypatch.setattr(server, "load_config", lambda: config)
    cop = Copilot(lambda: config, lambda kind, data: cop.events.append((kind, data)), tmp_path / "copilot.json", clock,
                  launcher=lambda job: job())
    cop.events = []
    cop.ledger = notif_ledger.Ledger(tmp_path / "notif_ledger.json", clock)
    cop.power = power.PowerState()
    cop.cached_names = lambda: frozenset()   # carnet lu, vide
    return cop


def feed(cop, payload):
    cop.queue_push(payload)
    return cop.process_pushes()


def run_analysis(cop, clock, seconds=7):
    """Laisse passer le calme du dossier puis fait tourner le VRAI fil d'analyse un instant."""
    clock.now += seconds
    cop.tick()
    stop = threading.Event()
    worker = threading.Thread(target=server.analyze_loop, args=(cop, stop), daemon=True)
    worker.start()
    deadline = time.monotonic() + 3
    while time.monotonic() < deadline and any(b.state is State.ANALYZING for b in cop._briefings.values()):
        time.sleep(0.02)
    stop.set()
    worker.join(2)


def reasons(cop):
    return sorted(e["reason"] for e in cop.ledger.entries())


# ------------------------------------------------------------------ l'objectif : aucun appel au modèle

def test_a_notification_dropped_by_a_known_rule_never_reaches_the_model(cop, clock, config, models, caplog):
    config["notif_levels"].update({WA: "ignore", TG: "silent"})
    config["notif_levels"].update({"com.facebook.orca": "inform", "com.whatsapp.w4b": "inform",
                                   GM: "inform", "com.ing.banking": "inform"})
    caplog.set_level(logging.INFO)
    drops = [
        push(clock, package=WA, key="k-ignore"),                                                       # niveau ignore
        push(clock, package=TG, key="k-silent", title="Marie"),                                         # niveau silent
        push(clock, package="com.facebook.orca", title="Équipe", key="k-group", group=True),            # groupe
        push(clock, package="com.facebook.orca", text="Votre code de vérification est 483920", key="k-code"),   # code
        push(clock, package="com.ing.banking", text="Nouveau message", key="k-bank"),                   # bloqué
        push(clock, package="com.whatsapp.w4b", title="WhatsApp Business", key="k-generic", tag="t9"),  # titre générique
        push(clock, package=GM, title="newsletter@exemple.be", text="Offre du jour", key="k-mail", tag=""),   # hors carnet
    ]
    for payload in drops:
        feed(cop, payload)
    run_analysis(cop, clock)
    assert models == []                                          # AUCUN appel au modèle, ni analyse ni client HTTP
    assert not [b for b in cop._briefings.values()]              # et aucun dossier n'est né
    assert reasons(cop) == sorted(["niveau_ignore", "niveau_silent", "groupe", "code_2fa", "bloquee",
                                   "titre_generique", "hors_carnet"])
    assert all(e["state"] == "rangee" for e in cop.ledger.entries())
    received, skipped, model = cop.tally.snapshot()
    assert (received, skipped, model) == (7, 7, 0)
    assert any(r.getMessage() == "tri : écartée (niveau_ignore)" for r in caplog.records)
    assert "Votre code" not in caplog.text and "Offre du jour" not in caplog.text and "483920" not in caplog.text


def test_a_normal_message_still_costs_exactly_one_model_call(cop, clock, models):
    feed(cop, push(clock, text="On mange où ce soir ?"))
    run_analysis(cop, clock)
    assert models.count("analyze") == 1
    (briefing,) = cop._briefings.values()
    assert briefing.kind == "message" and cop.tally.snapshot()[2] == 1
    entry = cop.ledger.by_briefing(briefing.id)
    assert entry["state"] == "nouvelle" and entry["level"] == "inform"


def test_a_repeated_text_is_a_duplicate_and_the_second_post_asks_nothing(cop, clock, models):
    feed(cop, push(clock, text="Tu viens ?"))
    run_analysis(cop, clock)
    before = models.count("analyze")
    feed(cop, push(clock, text="Tu viens ?", key="une-autre-cle"))   # même conversation, même texte, autre notification
    run_analysis(cop, clock)
    assert models.count("analyze") == before
    assert "doublon" in reasons(cop)


def test_the_tri_line_is_written_at_most_once_per_ten_minutes_and_on_an_event(caplog):
    mono = Clock(1000.0)
    tally = notif_triage.Tally(mono)
    caplog.set_level(logging.INFO, logger="clovis.tri")
    tally.count(notif_triage.Verdict(notif_triage.DROP, "groupe"))
    tally.note_model()
    assert [r.getMessage() for r in caplog.records if r.getMessage().startswith("tri : ") and "reçues" in r.getMessage()] == []
    mono.now += 601
    tally.count(notif_triage.Verdict(notif_triage.DROP, "doublon"))
    tally.count(notif_triage.Verdict(notif_triage.DROP, "doublon"))
    lines = [r.getMessage() for r in caplog.records if "reçues" in r.getMessage()]
    assert lines == ["tri : 2 reçues, 2 écartées sans modèle, 1 au modèle (depuis le démarrage)"]


@pytest.mark.parametrize("level,flags,messaging,expected", [
    ("ignore", notif_triage.Flags(blocked=True), True, ("drop", "niveau_ignore")),
    ("inform", notif_triage.Flags(blocked=True, group=True), True, ("drop", "bloquee")),
    ("inform", notif_triage.Flags(group=True, sensitive="code_2fa"), True, ("drop", "groupe")),
    ("inform", notif_triage.Flags(sensitive="sensible", duplicate=True), True, ("drop", "sensible")),
    ("inform", notif_triage.Flags(duplicate=True, generic_title=True), True, ("drop", "doublon")),
    ("inform", notif_triage.Flags(generic_title=True, mail_unknown=True), True, ("drop", "titre_generique")),
    ("silent", notif_triage.Flags(mail_unknown=True), True, ("drop", "hors_carnet")),
    ("silent", notif_triage.Flags(saver=True), True, ("drop", "niveau_silent")),
    ("inform", notif_triage.Flags(saver=True), True, ("hold", "economie")),
    ("important", notif_triage.Flags(saver=True), True, ("model", "")),
    ("inform", notif_triage.Flags(), True, ("model", "")),
    ("inform", notif_triage.Flags(), False, ("notice", "")),
])
def test_the_order_of_the_rules_is_the_contract_order(level, flags, messaging, expected):
    verdict = notif_triage.decide(level, flags, messaging)
    assert (verdict.action, verdict.reason) == expected


# ------------------------------------------------------------------ avis sans modèle

def test_another_package_gives_a_notice_without_the_model(cop, clock, models, caplog):
    caplog.set_level(logging.INFO)
    feed(cop, push(clock, package=OUTLOOK, title="Facture de novembre", text="Votre facture est disponible", tag="",
                   key="0|%s|2||11" % OUTLOOK))
    (briefing,) = cop._briefings.values()
    assert briefing.kind == "notice" and briefing.state is State.READY and briefing.package == OUTLOOK
    assert briefing.analysis.summary == "Notification de Outlook : Facture de novembre."
    assert models == [] and ("copilot", {"id": briefing.id, "kind": "notice"}) in cop.events
    ready = cop.pending(-1, 0)["ready"]
    assert [(row["id"], row["kind"]) for row in ready] == [(briefing.id, "notice")]
    assert "copilote : avis sans modèle (%s)" % briefing.id in caplog.text
    assert "Facture" not in caplog.text
    assert cop.ledger.by_briefing(briefing.id)["state"] == "nouvelle"


def test_a_notice_title_loses_its_links_and_long_numbers(cop, clock):
    feed(cop, push(clock, package=OUTLOOK, title="Payez sur https://evil.example/x ou 0470123456", text="Votre facture",
                   tag="", key="k-defang"))
    (briefing,) = cop._briefings.values()
    summary = briefing.analysis.summary
    assert "evil.example" not in summary and "0470123456" not in summary
    assert "[lien]" in summary and "[numéro]" in summary


def test_a_notice_is_spoken_without_a_question_and_leaves_no_journal_or_note(cop, clock):
    feed(cop, push(clock, package=OUTLOOK, title="Facture", text="Votre facture", tag="", key="k-outlook"))
    (briefing,) = cop._briefings.values()
    speech = copilot_analysis.compose_speech(briefing, briefing.analysis, False, 0, "question", None)
    assert speech == "Monsieur, notification de Outlook : Facture."
    assert "?" not in speech
    taken = cop.take_for_delivery(briefing.id)
    cop.record_delivered(taken)
    assert cop.ledger.by_briefing(briefing.id)["state"] == "dite"
    assert not cop._notes                     # aucune note par personne : le titre est un nom


def test_a_notice_of_a_silent_app_is_filed_without_speaking(cop, clock, config):
    config["notif_levels"][OUTLOOK] = "silent"
    feed(cop, push(clock, package=OUTLOOK, title="Facture", text="Votre facture", tag="", key="k-silent-mail"))
    assert not cop._briefings and reasons(cop) == ["niveau_silent"]


def test_a_sensitive_notice_is_never_spoken(cop, clock):
    feed(cop, push(clock, package=OUTLOOK, title="Sécurité", text="Votre code de vérification est 128734", tag="",
                   key="k-code-mail"))
    assert not cop._briefings and reasons(cop) == ["code_2fa"]


# ------------------------------------------------------------------ rappels d'accusé

def make_important(cop, clock, config):
    config["notif_levels"][WA] = "important"
    feed(cop, push(clock, text="Appelle-moi vite"))
    run_analysis(cop, clock)
    (briefing,) = cop._briefings.values()
    assert briefing.state is State.READY
    taken = cop.take_for_delivery(briefing.id)
    cop.record_delivered(taken)
    return briefing.id


def test_an_important_message_is_said_then_reminded_at_5_20_and_60_minutes_then_expires(cop, clock, config, caplog):
    caplog.set_level(logging.INFO)
    bid = make_important(cop, clock, config)
    entry = cop.ledger.by_briefing(bid)
    assert entry["state"] == "dite" and entry["level"] == "important" and entry["next_at"] > 0
    said = entry["said_at"]
    for minutes, expected in ((5, 1), (20, 2), (60, 3)):
        clock.now = said + minutes * 60 + 1
        cop.tick()
        assert cop.ledger.by_briefing(bid)["reminders"] == expected
        assert cop._briefings[bid].state is State.READY                 # repassé `ready` avec un nouveau rev
        assert cop._briefings[bid].rev == cop.rev
        cop.take_for_delivery(bid)                                      # l'app le relit
        cop.record_delivered(cop._briefings[bid])
        assert cop.ledger.by_briefing(bid)["reminders"] == expected    # la relecture ne remet pas le compteur à zéro
    clock.now += notif_ledger.LAST_GRACE_S + 1
    cop.tick()
    assert cop.ledger.by_briefing(bid)["state"] == "expiree"
    lines = [r.getMessage() for r in caplog.records if r.getMessage().startswith("registre : ")]
    assert "registre : rappel 1/3 (%s)" % entry["id"] in lines and "registre : rappel 3/3 (%s)" % entry["id"] in lines
    assert "registre : expirée (%s)" % entry["id"] in lines


def test_the_delivered_important_dossier_is_kept_past_ten_minutes_until_acknowledged(cop, clock, config):
    bid = make_important(cop, clock, config)
    cop.power.set(True)                      # l'économiseur retient les rappels : le dossier reste « livré »
    clock.now += copilot.FINAL_KEEP_S + 5
    cop.tick()
    assert bid in cop._briefings and cop._briefings[bid].state is State.DELIVERED
    assert cop.ledger.ack_latest() == ""     # plus de 120 s : trop tard pour accuser
    cop.ledger.set_state(cop.ledger.by_briefing(bid)["id"], notif_ledger.ACKED)
    clock.now += 1
    cop.tick()
    assert bid not in cop._briefings


def test_an_ack_after_a_reminder_was_heard_stops_the_following_ones(cop, clock, config):
    bid = make_important(cop, clock, config)
    said = cop.ledger.by_briefing(bid)["said_at"]
    clock.now = said + 301
    cop.tick()
    assert cop._briefings[bid].state is State.READY and cop.ledger.by_briefing(bid)["reminders"] == 1
    cop.take_for_delivery(bid)
    cop.record_delivered(cop._briefings[bid])                    # le rappel est dit : la fenêtre de 120 s repart
    clock.now += 60
    ident = cop.ledger.ack_latest()
    assert ident
    from clovis import copilot_triage
    copilot_triage.settle_ack(cop, ident)
    clock.now += 5000
    cop.tick()
    entry = cop.ledger.by_briefing(bid)
    assert entry["state"] == "accusee" and entry["reminders"] == 1
    assert bid not in cop._briefings or cop._briefings[bid].state is not State.READY


def test_no_reminder_while_the_battery_saver_is_on(cop, clock, config):
    bid = make_important(cop, clock, config)
    said = cop.ledger.by_briefing(bid)["said_at"]
    cop.power.set(True)
    clock.now = said + 400
    cop.tick()
    assert cop.ledger.by_briefing(bid)["reminders"] == 0 and cop._briefings[bid].state is State.DELIVERED
    cop.power.set(False)
    clock.now += 61
    cop.tick()
    assert cop.ledger.by_briefing(bid)["reminders"] == 1


# ------------------------------------------------------------------ économiseur

def test_the_saver_holds_everything_but_important_and_gives_it_back_on_exit(cop, clock, config, models):
    config["notif_levels"][TG] = "important"
    cop.power.subscribe(lambda saver: None if saver else cop.release_held())
    cop.power.set(True)
    feed(cop, push(clock, text="je suis en route", title="Léa", package=TG, key="k-tg", tag=""))
    feed(cop, push(clock, text="demain ?", title="Paul", key="k-wa"))
    (held,) = [e for e in cop.ledger.entries() if e["reason"] == "economie"]
    assert held["state"] == "nouvelle" and held["package"] == WA and len(cop._briefings) == 1
    run_analysis(cop, clock)
    assert models.count("analyze") == 1                      # seul le message `important` est analysé
    cop.power.set(False)
    cop.process_pushes()
    assert len(cop._briefings) == 2
    run_analysis(cop, clock)
    assert models.count("analyze") == 2                      # le retenu repart à la sortie de l'économiseur


def test_analyses_of_a_non_important_dossier_wait_for_the_saver_to_leave(cop, clock, models):
    feed(cop, push(clock, text="on mange ?"))
    cop.power.set(True)
    run_analysis(cop, clock)
    assert models == []
    cop.power.set(False)
    run_analysis(cop, clock, 1)
    assert models.count("analyze") == 1


def test_the_power_state_logs_its_changes_once(caplog):
    caplog.set_level(logging.INFO, logger="clovis.power")
    state = power.PowerState()
    seen = []
    state.subscribe(seen.append)
    assert state.set(True) and not state.set(True) and state.set(False)
    assert [r.getMessage() for r in caplog.records] == ["énergie : économiseur actif", "énergie : économiseur inactif"]
    assert seen == [True, False]
