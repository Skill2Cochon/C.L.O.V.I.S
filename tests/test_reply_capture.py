"""Lot 1.17 (serveur) : réponse par la notification (boîte d'envoi), canal automatique, capture d'écran envoyée.

Noms et textes inventés. Aucun appel réel au téléphone : `phone` est remplacé, l'app est simulée par un fil."""
import base64
import json
import logging
import threading
import time
import urllib.error
import urllib.request

import pytest

from jarvis import agent as agent_module
from jarvis import agent_reply, copilot_analysis, llm, outbox, people, phone, policy, reply_route, server

WA = "com.whatsapp"
SMS = "com.google.android.apps.messaging"
TG = "org.telegram.messenger"
PNG = b"\x89PNG\r\n\x1a\n" + b"\x00" * 64
SECRET_REPLY = "Rendez-vous au kiosque Zorblax demain"


@pytest.fixture(autouse=True)
def fast_outbox(monkeypatch):
    monkeypatch.setattr(outbox, "TAKE_S", 0.3)
    monkeypatch.setattr(outbox, "RESULT_S", 0.3)


# ---------------------------------------------------------------- outils

class FakeApp:
    """L'app Android simulée : sonde la boîte, prend chaque tâche et rend le statut choisi par `answer(kind)`."""

    def __init__(self, box, answer, locked=False, take=True, report=True):
        self.box, self.answer, self.locked, self.take, self.report = box, answer, locked, take, report
        self.taken, self.files = [], []
        self._stop = threading.Event()
        self._thread = threading.Thread(target=self._run, daemon=True)

    def __enter__(self):
        self._thread.start()
        deadline = time.monotonic() + 2
        while not self.box.watcher_alive() and time.monotonic() < deadline:
            time.sleep(0.01)
        return self

    def __exit__(self, *exc):
        self._stop.set()
        self._thread.join(2)

    def _run(self):
        rev = 0
        while not self._stop.is_set():
            view = self.box.jobs(rev, 0.05)
            rev = view["rev"]
            for job in view["jobs"]:
                if not self.take:
                    continue
                code, payload = self.box.take(job["id"])
                if code != 200:
                    continue
                self.taken.append(payload)
                if payload["kind"] == "save_image":
                    self.files.append(self.box.file(job["id"]))
                if self.report:
                    self.box.result(job["id"], self.answer(payload["kind"]), self.locked)


def fake_phone(monkeypatch, package=WA, contacts=()):
    sent = {"sms": [], "taps": []}
    labels = ("Joindre", "Envoyer")
    elements = tuple(phone.Element(index=i + 1, label=label, kind="Button", center=(10, 100 * (i + 1)))
                     for i, label in enumerate(labels))
    screen = phone.Screen(package=package, activity="Main", elements=elements, width=1000, height=2000)
    monkeypatch.setattr(phone, "read_screen", lambda token: screen)
    monkeypatch.setattr(phone, "send_sms", lambda number, text: sent["sms"].append((number, text)))
    monkeypatch.setattr(phone, "tap", lambda token, x, y: sent["taps"].append((x, y)))
    monkeypatch.setattr(phone, "contacts", lambda: list(contacts))
    monkeypatch.setattr(phone, "screenshot", lambda token: PNG)
    monkeypatch.setattr(agent_module.time, "sleep", lambda seconds: None)
    return sent


def phone_says_locked(monkeypatch):
    """Le pont refuse la lecture de l'écran (423 locked) : le téléphone est vraiment verrouillé."""
    def refuse(token):
        raise phone.PhoneError("Téléphone verrouillé.")
    monkeypatch.setattr(phone, "read_screen", refuse)


def tool_call(tool, **args):
    return {"role": "assistant", "content": None,
            "tool_calls": [{"id": "c1", "type": "function", "function": {"name": tool, "arguments": json.dumps(args)}}]}


class FakeLLM:
    def __init__(self, monkeypatch, replies):
        self.replies, self.results = list(replies), []
        monkeypatch.setattr(llm, "chat", self.chat)

    def chat(self, api_key, messages, tools, model=llm.DEFAULT_MODEL):
        if messages and messages[-1].get("role") == "tool":
            self.results.append(messages[-1]["content"])
        return self.replies.pop(0) if self.replies else {"role": "assistant", "content": "C'est fait."}


def make_agent(**config):
    events = []
    settings = {"deepseek_key": "k", "portal_token": "t", "confirm_mode": policy.CONFIRM_MONEY_SYSTEM, **config}
    jarvis = agent_module.Agent(lambda: settings, lambda kind, data: events.append((kind, data)))
    return jarvis, events, settings


def wait_until(condition, timeout_s=3.0):
    deadline = time.monotonic() + timeout_s
    while not condition() and time.monotonic() < deadline:
        time.sleep(0.01)
    return condition()


def note(index, name, package, keys=(), at=1000.0, number=""):
    index.note(reply_route.RecentEntry(people.resolve(name, "", package, None).id, name, package, tuple(keys), at,
                                       number))


def briefing_of(sender="Quentin Lumbago", package=WA, keys=("0|com.whatsapp|1|tagq|10",), number="", now=None):
    return agent_module.ActiveBriefing(
        briefing_id="b1", kind="message", package=package, app_label="WhatsApp", sender=sender, number=number,
        proposals=("Oui, à demain.",), data_block="<<<DONNEES-x>>>\n<<<FIN-x>>>", locked=True,
        delivered_at=now if now is not None else time.time(), turn_id=0, reply_keys=tuple(keys),
        proposals_spoken=False)


# ---------------------------------------------------------------- boîte d'envoi

def test_take_is_unique_and_gives_the_contract_fields():
    box = outbox.Outbox()
    job = box.add_reply(WA, ["k%d" % i for i in range(12)], "x" * 1500)
    assert outbox.JOB_ID.fullmatch(job)
    code, payload = box.take(job)
    assert code == 200 and set(payload) == {"id", "kind", "package", "keys", "text"}
    assert payload["kind"] == "reply" and payload["package"] == WA
    assert payload["keys"] == ["k%d" % i for i in range(8)] and len(payload["text"]) == 1000
    assert box.take(job)[0] == 409
    assert box.take("o999")[0] == 404


def test_jobs_list_only_queued_tasks():
    box = outbox.Outbox()
    first, second = box.add_reply(WA, ["k1"], "a"), box.add_reply(WA, ["k2"], "b")
    box.take(first)
    view = box.jobs(0, 0)
    assert set(view) == {"boot", "rev", "jobs"} and view["jobs"] == [{"id": second, "kind": "reply"}]
    assert isinstance(view["boot"], str) and view["rev"] == 2


def test_not_taken_in_time_cancels_the_task():
    box = outbox.Outbox()
    job = box.add_reply(WA, ["k1"], "a")
    assert box.wait_outcome(job) == outbox.NOT_TAKEN
    assert box.take(job)[0] == 404
    assert box.jobs(0, 0)["jobs"] == []


def test_taken_without_result_is_unknown_and_never_replayed():
    box = outbox.Outbox()
    with FakeApp(box, lambda kind: "sent", report=False) as app:
        job = box.add_reply(WA, ["k1"], "a")
        assert box.wait_outcome(job) == outbox.UNKNOWN
        assert len(app.taken) == 1 and box.take(job)[0] == 409


def test_result_is_terminal_once_and_validated():
    box = outbox.Outbox()
    job = box.add_reply(WA, ["k1"], "a")
    assert box.result(job, "sent", False)[0] == 409   # pas encore prise
    box.take(job)
    assert box.result(job, "envoye", False)[0] == 400
    assert box.result(job, "sent", "non")[0] == 400
    assert box.result("o77", "sent", False)[0] == 404
    assert box.result(job, "sent", True) == (200, {"ok": True})
    assert box.result(job, "sent", True)[0] == 409
    assert box.wait_outcome(job) == "sent"


def test_new_task_wakes_a_waiting_poll():
    box = outbox.Outbox()
    rev = box.jobs(0, 0)["rev"]
    got = {}

    def poll():
        started = time.monotonic()
        got["view"] = box.jobs(rev, 5)
        got["s"] = time.monotonic() - started

    thread = threading.Thread(target=poll)
    thread.start()
    time.sleep(0.1)
    box.add_reply(WA, ["k1"], "a")
    thread.join(3)
    assert got["s"] < 2 and len(got["view"]["jobs"]) == 1


def test_save_image_file_only_while_taken_and_unanswered():
    box = outbox.Outbox()
    job = box.add_save_image(PNG, "jarvis-capture-20261114-101112.png")
    assert box.file(job) is None
    code, payload = box.take(job)
    assert code == 200 and payload == {"id": job, "kind": "save_image", "name": "jarvis-capture-20261114-101112.png",
                                       "size": len(PNG)}
    assert box.file(job) == PNG
    box.result(job, "saved", False)
    assert box.file(job) is None


def test_delete_image_waits_until_due():
    now = [1000.0]
    box = outbox.Outbox(clock=lambda: now[0])
    job = box.add_delete_image("jarvis-capture-20261114-101112.png", not_before=1060.0)
    assert box.jobs(0, 0)["jobs"] == [] and box.take(job)[0] == 404
    now[0] = 1061.0
    assert box.jobs(0, 0)["jobs"] == [{"id": job, "kind": "delete_image"}]
    assert box.take(job) == (200, {"id": job, "kind": "delete_image", "name": "jarvis-capture-20261114-101112.png"})


def test_held_replies_one_per_person_and_three_hours():
    now = [0.0]
    held = outbox.HeldReplies(clock=lambda: now[0])
    first = outbox.HeldReply("h1", "p1", "Quentin", WA, ("k",), "a", "", 0.0)
    assert held.hold(first) is False
    assert held.hold(outbox.HeldReply("h2", "p1", "Quentin", WA, ("k",), "b", "", 0.0)) is True
    assert [h.text for h in held.pending()] == ["b"]
    now[0] = outbox.EXPIRY_S + 1
    assert [h.id for h in held.expired()] == ["h2"] and held.pending() == ()


# ---------------------------------------------------------------- canal automatique

def test_route_uses_the_channel_of_the_last_incoming_message():
    index = reply_route.RecentIndex()
    note(index, "Quentin Lumbago", SMS, ("ks",), at=900.0)
    note(index, "Quentin Lumbago", WA, ("kw1", "kw2"), at=950.0)
    target = reply_route.choose_channel("quentin", "", index, {}, [], 1000.0, 24)
    assert target.question == "" and target.package == WA and target.keys == ("kw1", "kw2")
    assert target.name == "Quentin Lumbago" and target.via == "recent"


def test_route_window_falls_back_to_people_channels():
    index = reply_route.RecentIndex()
    note(index, "Quentin Lumbago", WA, ("kw",), at=0.0)
    pid = people.resolve("Quentin Lumbago", "", "", [{"name": "Quentin Lumbago", "number": "0470112233"}]).id
    channels = {pid: {"Telegram": "2026-11-10T10:00:00", "WhatsApp": "2026-11-01T10:00:00"}}
    book = [{"name": "Quentin Lumbago", "number": "0470112233"}]
    target = reply_route.choose_channel("Quentin", "", index, channels, book, 30 * 3600.0, 24)
    assert target.package == TG and target.keys == () and target.via == "people"
    phone_only = reply_route.choose_channel("Quentin", "", reply_route.RecentIndex(), {pid: {"Téléphone": "2026-11-10T10:00:00"}},
                                            book, 0.0, 24)
    assert phone_only.package == SMS and phone_only.number == "0470112233"


def test_route_asks_once_when_nothing_is_known():
    book = [{"name": "Quentin Lumbago", "number": "0470112233"}]
    target = reply_route.choose_channel("Quentin", "", reply_route.RecentIndex(), {}, book, 0.0, 24)
    assert target.question == "Par SMS ou par WhatsApp ?" and target.package == ""


def test_route_homonyms_give_one_question():
    book = [{"name": "Quentin Lumbago", "number": "0470112233"}, {"name": "Quentin Farandole", "number": "0470998877"}]
    target = reply_route.choose_channel("Quentin", "", reply_route.RecentIndex(), {}, book, 0.0, 24)
    assert target.question in ("Quentin Lumbago ou Quentin Farandole ?", "Quentin Farandole ou Quentin Lumbago ?")


def test_route_fuzzy_name_and_named_app_wins():
    index = reply_route.RecentIndex()
    note(index, "Quentin Lumbago", WA, ("kw",), at=990.0)
    fuzzy = reply_route.choose_channel("Quentn", "", index, {}, [], 1000.0, 24)
    assert fuzzy.package == WA
    named = reply_route.choose_channel("Quentin", "Telegram", index, {}, [], 1000.0, 24)
    assert named.package == TG and named.keys == () and named.via == "app"


def test_route_auto_channel_off_asks():
    index = reply_route.RecentIndex()
    note(index, "Quentin Lumbago", WA, ("kw",), at=990.0)
    target = reply_route.choose_channel("Quentin", "", index, {}, [], 1000.0, 24, auto=False)
    assert target.question == "Par SMS ou par WhatsApp ?"


def test_copilot_feeds_the_recent_index_without_text(monkeypatch, tmp_path):
    from jarvis import copilot
    monkeypatch.setattr(phone, "contacts", lambda: [])
    index = reply_route.RecentIndex()
    cop = copilot.Copilot(lambda: {}, lambda kind, data: None, tmp_path / "state.json", recent_index=index)
    first = {"packageName": WA, "title": "Init", "content": "init", "tag": "ti", "key": "ki", "id": 1}
    item = {"packageName": WA, "title": "Quentin Lumbago", "content": SECRET_REPLY, "tag": "tq", "key": "kq", "id": 1}
    cop.observe_notifications([first], first_pass=True)
    cop.observe_notifications([first, item], first_pass=False)
    entries = index.entries()
    assert [(e.name, e.package, e.keys) for e in entries] == [("Quentin Lumbago", WA, ("kq",))]
    assert "Zorblax" not in repr(entries)


def test_recent_index_keeps_at_most_200_people_and_no_text():
    index = reply_route.RecentIndex()
    for i in range(250):
        index.note(reply_route.RecentEntry("p%d" % i, "Nom%d" % i, WA, ("k",), float(i)))
    entries = index.entries()
    assert len(entries) == 200 and entries[0].person_id == "p249"
    assert set(reply_route.RecentEntry.__dataclass_fields__) == {"person_id", "name", "package", "keys", "at", "number"}


# ---------------------------------------------------------------- réglages

def test_three_new_settings_with_owner_defaults():
    view = policy.settings_view({})
    assert view["reply_when_locked"] == "on" and view["reply_auto_channel"] == "on"
    assert view["reply_channel_hours"] == 24
    assert policy.check_setting("reply_channel_hours", 169)[1] and policy.check_setting("reply_channel_hours", 0)[1]
    assert policy.check_setting("reply_channel_hours", 168) == (168, None)
    assert "reply_message" in policy.CONFIRM_TOOLS and policy.action_category("reply_message") == "send"


# ---------------------------------------------------------------- réponse par la notification (agent)

# 1.76 (§ 2.6) : une réponse dans une messagerie part sans carte vers un contact CONNU du carnet (sinon carte, même
# hors lecture) : le destinataire du dossier est dans le carnet.
QUENTIN_BOOK = [{"name": "Quentin Lumbago", "number": "+32470112233"}]


def run_reply(monkeypatch, jarvis, **args):
    fake = FakeLLM(monkeypatch, [tool_call("reply_message", **args)])
    # 1.76 (porte de provenance) : le dossier est un contenu de tiers ; la réponse part sans carte si l'utilisateur la DICTE.
    jarvis.handle("réponds-lui : %s" % args.get("text", ""))
    return fake.results[-1]


def test_reply_goes_through_the_notification(monkeypatch, caplog):
    sent = fake_phone(monkeypatch, contacts=QUENTIN_BOOK)
    jarvis, events, _ = make_agent()
    jarvis._briefing = briefing_of()
    caplog.set_level(logging.DEBUG)
    with FakeApp(jarvis.desk.outbox, lambda kind: "sent", locked=True) as app:
        result = run_reply(monkeypatch, jarvis, name="", text=SECRET_REPLY)
    assert "Message envoyé à Quentin Lumbago" in result
    assert app.taken[0]["keys"] == ["0|com.whatsapp|1|tagq|10"] and app.taken[0]["text"] == SECRET_REPLY
    assert sent["sms"] == [] and sent["taps"] == []
    assert SECRET_REPLY not in caplog.text and "tagq" not in caplog.text


def test_no_action_on_sms_channel_falls_back_to_send_sms(monkeypatch):
    sent = fake_phone(monkeypatch, contacts=[{"name": "Quentin Lumbago", "number": "+32470112233"}])
    jarvis, _, _ = make_agent()
    jarvis._briefing = briefing_of(package=SMS, number="+32470112233")
    with FakeApp(jarvis.desk.outbox, lambda kind: "no_action") as app:
        result = run_reply(monkeypatch, jarvis, name="", text=SECRET_REPLY)
    assert len(app.taken) == 1 and sent["sms"] == [("+32470112233", SECRET_REPLY)]
    assert "SMS envoyé" in result or "Message envoyé" in result


def test_unknown_result_never_falls_back(monkeypatch):
    sent = fake_phone(monkeypatch, contacts=[{"name": "Quentin Lumbago", "number": "+32470112233"}])
    jarvis, _, _ = make_agent()
    jarvis._briefing = briefing_of(package=SMS, number="+32470112233")
    with FakeApp(jarvis.desk.outbox, lambda kind: "sent", report=False):
        result = run_reply(monkeypatch, jarvis, name="", text=SECRET_REPLY)
    assert "Je n'ai pas la confirmation de l'envoi à Quentin Lumbago" in result and sent["sms"] == []


def test_gone_while_locked_holds_then_card_on_unlock(monkeypatch):
    fake_phone(monkeypatch, contacts=QUENTIN_BOOK)
    phone_says_locked(monkeypatch)
    jarvis, events, _ = make_agent()
    jarvis._briefing = briefing_of()
    answers = iter(["gone", "sent"])
    with FakeApp(jarvis.desk.outbox, lambda kind: next(answers), locked=True) as app:
        result = run_reply(monkeypatch, jarvis, name="", text=SECRET_REPLY)
        assert "Votre réponse est prête" in result
        assert [h.text for h in jarvis.desk.held.pending()] == [SECRET_REPLY]
        jarvis.desk.lock.update(False)
        assert jarvis.offer_held_replies() is True
        assert wait_until(lambda: jarvis.awaiting_confirmation)
        card = [d for k, d in events if k == "confirm"][-1]
        assert card["summary"] == "Envoyer votre réponse à Quentin Lumbago dans WhatsApp : « %s »" % SECRET_REPLY
        assert jarvis.desk.held.pending() == ()          # retirée de la mémoire avant l'envoi
        assert jarvis.answer_confirmation(card["id"], True)
        assert wait_until(lambda: len(app.taken) == 2 and not jarvis.busy)
    assert any(k == "reply" and d["text"] == "Message envoyé à Quentin Lumbago." for k, d in events)


def test_setting_off_creates_no_task(monkeypatch):
    fake_phone(monkeypatch, contacts=QUENTIN_BOOK)
    jarvis, _, settings = make_agent(reply_when_locked="off")
    jarvis._briefing = briefing_of()
    with FakeApp(jarvis.desk.outbox, lambda kind: "sent") as app:
        result = run_reply(monkeypatch, jarvis, name="", text=SECRET_REPLY)
    assert app.taken == [] and "open_app" in result


def test_bare_agreement_keeps_its_card(monkeypatch):
    fake_phone(monkeypatch)
    jarvis, events, _ = make_agent()
    jarvis._briefing = briefing_of()
    FakeLLM(monkeypatch, [tool_call("reply_message", name="", text="Oui, à demain.")])
    thread = threading.Thread(target=jarvis.handle, args=("ok",))
    thread.start()
    assert wait_until(lambda: jarvis.awaiting_confirmation)
    jarvis.answer_pending(False)
    thread.join(3)
    assert jarvis.desk.outbox.jobs(0, 0)["jobs"] == []


def test_journal_never_gets_the_reply_text(monkeypatch, tmp_path):
    from jarvis import journal
    fake_phone(monkeypatch)
    settings = {"deepseek_key": "k", "portal_token": "t", "confirm_mode": policy.CONFIRM_MONEY_SYSTEM}
    book = journal.Journal(tmp_path / "journal", lambda: settings)
    jarvis = agent_module.Agent(lambda: settings, lambda kind, data: None, journal_obj=book)
    jarvis._briefing = briefing_of()
    with FakeApp(jarvis.desk.outbox, lambda kind: "sent"):
        FakeLLM(monkeypatch, [tool_call("reply_message", name="", text=SECRET_REPLY)])
        jarvis.handle("dis-lui oui")
    written = "".join(p.read_text(encoding="utf-8") for p in (tmp_path / "journal").glob("*.jsonl"))
    assert "Zorblax" not in written


def test_reply_to_named_person_uses_recent_channel(monkeypatch):
    fake_phone(monkeypatch, contacts=[{"name": "Quentin Lumbago", "number": "+32470112233"}])
    jarvis, _, _ = make_agent()
    pid = people.resolve("Quentin Lumbago", "", TG, [{"name": "Quentin Lumbago", "number": "+32470112233"}]).id
    jarvis.desk.recent.note(reply_route.RecentEntry(pid, "Quentin Lumbago", TG, ("ktg",), time.time(), "+32470112233"))
    with FakeApp(jarvis.desk.outbox, lambda kind: "sent") as app:
        result = run_reply(monkeypatch, jarvis, name="Quentin", text=SECRET_REPLY)
    assert app.taken[0]["package"] == TG and "Message envoyé" in result


def test_reply_asks_when_homonyms(monkeypatch):
    fake_phone(monkeypatch, contacts=[{"name": "Quentin Lumbago", "number": "0470112233"},
                                      {"name": "Quentin Farandole", "number": "0470998877"}])
    jarvis, _, _ = make_agent()
    result = run_reply(monkeypatch, jarvis, name="Quentin", text=SECRET_REPLY)
    assert "Quentin Lumbago ou Quentin Farandole ?" in result or "Quentin Farandole ou Quentin Lumbago ?" in result


def test_speech_drops_unlock_sentence_only_when_reply_can_go_locked():
    from tests.test_copilot import make_analysis, make_briefing
    brief, analysis = make_briefing(), make_analysis()
    assert "déverrouillez-le" in copilot_analysis.compose_speech(brief, analysis, True, 0, "question", True)
    assert "déverrouillez-le" not in copilot_analysis.compose_speech(brief, analysis, True, 0, "question", True,
                                                                     can_reply_locked=True)
    active = copilot_analysis.active_context(brief, analysis, True, 0.0, 0, "", reply_keys=("k1", "k2"))
    assert active.reply_keys == ("k1", "k2")


# ---------------------------------------------------------------- capture d'écran

def test_phone_screenshot_checks_png(monkeypatch):
    good = base64.b64encode(PNG).decode()
    monkeypatch.setattr(phone, "_portal", lambda token, path, params=None, post=False: good)
    assert phone.screenshot("t") == PNG
    monkeypatch.setattr(phone, "_portal", lambda token, path, params=None, post=False: base64.b64encode(b"GIF89a").decode())
    with pytest.raises(phone.PhoneError):
        phone.screenshot("t")

    def missing(token, path, params=None, post=False):
        raise phone.PortalNotFound("Portal a répondu 404 sur /screenshot")
    monkeypatch.setattr(phone, "_portal", missing)
    with pytest.raises(phone.PortalNotFound):
        phone.screenshot("t")


def run_capture(monkeypatch, jarvis, then=(), text="envoie une capture d'écran à Quentin"):
    fake = FakeLLM(monkeypatch, [tool_call("screenshot_share", name="Quentin"), *then])
    jarvis.handle(text)
    return fake.results


def test_capture_refused_in_protected_app(monkeypatch):
    fake_phone(monkeypatch, package="com.ing.banking")
    jarvis, _, _ = make_agent()
    results = run_capture(monkeypatch, jarvis)
    assert "protégée" in results[0] and jarvis.desk.outbox.jobs(0, 0)["jobs"] == []


def test_capture_refused_when_locked(monkeypatch):
    fake_phone(monkeypatch, package="com.android.systemui")
    jarvis, _, _ = make_agent()
    assert run_capture(monkeypatch, jarvis)[0] == agent_reply.LOCKED_CAPTURE
    fake_phone(monkeypatch)
    jarvis.desk.lock.update(True)
    assert run_capture(monkeypatch, jarvis)[0] == agent_reply.LOCKED_CAPTURE


def test_capture_portal_too_old(monkeypatch):
    fake_phone(monkeypatch, contacts=[{"name": "Quentin Lumbago", "number": "+32470112233"}])
    phone.set_backend({"phone_backend": "termux"})   # 1.66 : le défaut est `app`, le chemin Portal se choisit

    def missing(token):
        raise phone.PortalNotFound("Portal a répondu 404 sur /screenshot")
    monkeypatch.setattr(phone, "screenshot", missing)
    jarvis, _, _ = make_agent()
    jarvis.desk.recent.note(reply_route.RecentEntry("p", "Quentin Lumbago", WA, ("kw",), time.time()))
    try:
        with FakeApp(jarvis.desk.outbox, lambda kind: "saved"):
            assert run_capture(monkeypatch, jarvis)[0] == agent_reply.PORTAL_TOO_OLD
    finally:
        phone.set_backend({})


def test_capture_send_always_gets_a_card_even_in_never_mode(monkeypatch):
    sent = fake_phone(monkeypatch)
    jarvis, events, _ = make_agent(confirm_mode=policy.CONFIRM_NEVER)
    jarvis.desk.recent.note(reply_route.RecentEntry("p", "Quentin Lumbago", WA, ("kw",), time.time()))
    with FakeApp(jarvis.desk.outbox, lambda kind: "saved" if kind == "save_image" else "deleted") as app:
        thread = threading.Thread(target=run_capture, args=(monkeypatch, jarvis, [tool_call("tap", index=2)]))
        thread.start()
        assert wait_until(lambda: jarvis.awaiting_confirmation)
        card = [d for k, d in events if k == "confirm"][-1]
        assert card["summary"] == "Envoyer la capture d'écran à Quentin Lumbago dans WhatsApp"
        jarvis.answer_pending(True)
        thread.join(3)
        assert app.files == [PNG] and len(sent["taps"]) == 1
    name = app.taken[0]["name"]
    assert agent_reply.CAPTURE_NAME.fullmatch(name)
    delete = [j for j in jarvis.desk.outbox.pending_jobs() if j.kind == "delete_image"]
    assert len(delete) == 1 and delete[0].name == name and delete[0].not_before >= time.time() + 50


# ---------------------------------------------------------------- routes HTTP

@pytest.fixture
def srv(monkeypatch, tmp_path):
    monkeypatch.setattr(server, "CONFIG_DIR", tmp_path)
    monkeypatch.setattr(server, "CONFIG_FILE", tmp_path / "config.json")
    monkeypatch.setattr(server, "LONG_POLL_S", 0.05)
    monkeypatch.setattr(phone, "portal_alive", lambda token: False)
    bus = server.EventBus()
    server.JarvisHandler.bus = bus
    server.JarvisHandler.agent = agent_module.Agent(server.load_config, bus.emit)
    server.JarvisHandler.copilot = None
    httpd = server.ThreadingHTTPServer((server.HOST, 0), server.JarvisHandler)  # port libre : 8765 peut être pris
    monkeypatch.setattr(server, "PORT", httpd.server_address[1])
    threading.Thread(target=httpd.serve_forever, daemon=True).start()
    yield server.load_config()["pair_key"]
    httpd.shutdown()
    httpd.server_close()


def call(path, key=None, body=None, raw=False):
    req = urllib.request.Request("http://127.0.0.1:%d%s" % (server.PORT, path),
                                 data=None if body is None else json.dumps(body).encode(),
                                 method="GET" if body is None else "POST")
    if key:
        req.add_header("X-Jarvis-Key", key)
    try:
        with urllib.request.urlopen(req, timeout=5) as response:
            data = response.read()
            return response.status, (data if raw else json.loads(data.decode()))
    except urllib.error.HTTPError as error:
        return error.code, json.loads(error.read().decode())


def test_outbox_routes_follow_the_contract(srv):
    key = srv
    box = server.JarvisHandler.agent.desk.outbox
    assert call("/api/outbox?since=0&wait=0")[0] == 401
    assert call("/api/outbox?since=x&wait=0", key)[0] == 400
    job = box.add_reply(WA, ["k1"], "a")
    status, view = call("/api/outbox?since=0&wait=0", key)
    assert status == 200 and view["jobs"] == [{"id": job, "kind": "reply"}] and set(view) == {"boot", "rev", "jobs"}
    assert call("/api/outbox/take", key, {"id": job})[0] == 200
    assert call("/api/outbox/take", key, {"id": job})[0] == 409
    assert call("/api/outbox/take", key, {"id": "zz"})[0] == 400
    assert call("/api/outbox/take", key, {"id": "o424242"})[0] == 404
    assert call("/api/outbox/result", key, {"id": job, "status": "sent"})[0] == 400
    assert call("/api/outbox/result", key, {"id": job, "status": "sent", "locked": True}) == (200, {"ok": True})
    assert call("/api/outbox/result", key, {"id": job, "status": "sent", "locked": True})[0] == 409
    assert server.JarvisHandler.agent.desk.lock.locked is True


def test_outbox_file_route_serves_png(srv):
    key = srv
    box = server.JarvisHandler.agent.desk.outbox
    job = box.add_save_image(PNG, "jarvis-capture-20261114-101112.png")
    assert call("/api/outbox/file?id=%s" % job, key)[0] == 404
    box.take(job)
    status, data = call("/api/outbox/file?id=%s" % job, key, raw=True)
    assert status == 200 and data == PNG


def test_device_lock_route(srv):
    key = srv
    assert call("/api/device/lock", key, {"locked": "oui"})[0] == 400
    assert call("/api/device/lock", key, {"locked": True}) == (202, {"ok": True})
    assert server.JarvisHandler.agent.desk.lock.locked is True
    assert call("/api/device/lock", key, {"locked": False})[0] == 202
    assert server.JarvisHandler.agent.desk.lock.locked is False
    assert call("/api/device/lock", None, {"locked": False})[0] == 401


# ---------------------------------------------------------------- relecture du lot 1.17

def test_route_same_full_name_two_numbers_asks_instead_of_guessing():
    book = [{"name": "Quentin Lumbago", "number": "0470112233"}, {"name": "Quentin Lumbago", "number": "0470998877"}]
    pid = people.resolve("Quentin Lumbago", "", "", book).id
    by_people = reply_route.choose_channel("Quentin", "", reply_route.RecentIndex(),
                                           {pid: {"Téléphone": "2026-11-10T10:00:00"}}, book, 0.0, 24)
    assert by_people.package == "" and "lequel" in by_people.question
    assert "2233" in by_people.question and "8877" in by_people.question
    index = reply_route.RecentIndex()
    index.note(reply_route.RecentEntry(pid, "Quentin Lumbago", WA, ("kw",), 990.0))
    no_number = reply_route.choose_channel("Quentin", "", index, {}, book, 1000.0, 24)
    assert no_number.package == "" and "lequel" in no_number.question
    named = reply_route.choose_channel("Quentin", "WhatsApp", index, {}, book, 1000.0, 24)
    assert named.package == "" and "lequel" in named.question
    index.note(reply_route.RecentEntry(pid, "Quentin Lumbago", SMS, ("ks",), 995.0, "+32470998877"))
    writer = reply_route.choose_channel("Quentin", "", index, {}, book, 1000.0, 24)
    assert writer.question == "" and writer.package == SMS and writer.number == "+32470998877"


def test_route_two_people_sharing_a_first_name_ask_even_if_one_wrote():
    book = [{"name": "Quentin Lumbago", "number": "0470112233"}, {"name": "Quentin Farandole", "number": "0470998877"}]
    index = reply_route.RecentIndex()
    pid = people.resolve("Quentin Lumbago", "", "", book).id
    index.note(reply_route.RecentEntry(pid, "Quentin Lumbago", WA, ("kw",), 990.0))
    target = reply_route.choose_channel("Quentin", "", index, {}, book, 1000.0, 24)
    assert target.package == "" and "Quentin Lumbago" in target.question and "Quentin Farandole" in target.question
    full = reply_route.choose_channel("Quentin Lumbago", "", index, {}, book, 1000.0, 24)
    assert full.package == WA and full.question == ""


def test_held_reply_survives_a_replacing_request(monkeypatch):
    fake_phone(monkeypatch, contacts=QUENTIN_BOOK)
    phone_says_locked(monkeypatch)
    jarvis, events, _ = make_agent()
    jarvis._briefing = briefing_of()
    answers = iter(["gone"])
    with FakeApp(jarvis.desk.outbox, lambda kind: next(answers, "sent"), locked=True):
        run_reply(monkeypatch, jarvis, name="", text=SECRET_REPLY)
        jarvis._briefing = None
        jarvis.desk.lock.update(False)
        assert jarvis.offer_held_replies() is True
        assert wait_until(lambda: jarvis.awaiting_confirmation)
        FakeLLM(monkeypatch, [])
        jarvis.submit("quelle est la météo à Brindalor")
        assert wait_until(lambda: len([1 for k, _ in events if k == "confirm"]) == 2 and jarvis.awaiting_confirmation)
        assert not any(k == "reply" and "est effacée" in d["text"] for k, d in events)
        jarvis.answer_pending(False)
        assert wait_until(lambda: not jarvis.busy)
    assert jarvis.desk.held.pending() == ()
    assert any(k == "reply" and "est effacée" in d["text"] for k, d in events)


def test_reply_card_summary_never_reaches_the_journal(monkeypatch, tmp_path):
    from jarvis import journal
    fake_phone(monkeypatch)
    settings = {"deepseek_key": "k", "portal_token": "t", "confirm_mode": policy.CONFIRM_MONEY_SYSTEM}
    book = journal.Journal(tmp_path / "journal", lambda: settings)
    events = []
    jarvis = agent_module.Agent(lambda: settings, lambda kind, data: events.append((kind, data)), journal_obj=book)
    jarvis._briefing = briefing_of()
    with FakeApp(jarvis.desk.outbox, lambda kind: "sent") as app:
        FakeLLM(monkeypatch, [tool_call("reply_message", name="", text=SECRET_REPLY)])
        thread = threading.Thread(target=jarvis.handle, args=("ok",))
        thread.start()
        assert wait_until(lambda: jarvis.awaiting_confirmation)
        card = [d for k, d in events if k == "confirm"][-1]
        assert "Zorblax" in card["summary"]          # la carte montre le texte à l'utilisateur
        jarvis.answer_pending(True)
        thread.join(3)
        assert len(app.taken) == 1
    written = "".join(p.read_text(encoding="utf-8") for p in (tmp_path / "journal").glob("*.jsonl"))
    assert '"carte"' in written and "Zorblax" not in written


def test_capture_card_also_in_another_messenger(monkeypatch):
    sent = fake_phone(monkeypatch, package=TG)
    jarvis, events, _ = make_agent(confirm_mode=policy.CONFIRM_NEVER)
    jarvis.desk.recent.note(reply_route.RecentEntry("p", "Quentin Lumbago", WA, ("kw",), time.time()))
    with FakeApp(jarvis.desk.outbox, lambda kind: "saved" if kind == "save_image" else "deleted"):
        thread = threading.Thread(target=run_capture, args=(monkeypatch, jarvis, [tool_call("tap", index=2)]))
        thread.start()
        assert wait_until(lambda: jarvis.awaiting_confirmation)
        card = [d for k, d in events if k == "confirm"][-1]
        assert card["summary"] == "Envoyer la capture d'écran à Quentin Lumbago dans Telegram"
        jarvis.answer_pending(False)
        thread.join(3)
    assert sent["taps"] == []


def test_locked_reply_outside_a_briefing_is_held_not_sent(monkeypatch):
    sent = fake_phone(monkeypatch, contacts=[{"name": "Quentin Lumbago", "number": "+32470112233"}])
    phone_says_locked(monkeypatch)
    jarvis, _, _ = make_agent()
    pid = people.resolve("Quentin Lumbago", "", TG, [{"name": "Quentin Lumbago", "number": "+32470112233"}]).id
    jarvis.desk.recent.note(reply_route.RecentEntry(pid, "Quentin Lumbago", TG, ("ktg",), time.time(), "+32470112233"))
    jarvis.desk.lock.update(True)
    with FakeApp(jarvis.desk.outbox, lambda kind: "sent", locked=True) as app:
        result = run_reply(monkeypatch, jarvis, name="Quentin", text=SECRET_REPLY)
    assert app.taken == [] and sent["sms"] == [] and "Votre réponse est prête" in result
    assert [h.text for h in jarvis.desk.held.pending()] == [SECRET_REPLY]


def test_capture_refuses_the_jarvis_page_and_states_limits(monkeypatch):
    fake_phone(monkeypatch, package="app.jarvis.pocket")
    jarvis, _, _ = make_agent()
    jarvis.desk.recent.note(reply_route.RecentEntry("p", "Quentin Lumbago", WA, ("kw",), time.time()))
    with FakeApp(jarvis.desk.outbox, lambda kind: "saved"):
        assert run_capture(monkeypatch, jarvis)[0] == agent_reply.SELF_CAPTURE
    assert jarvis.desk.outbox.jobs(0, 0)["jobs"] == []
    target = reply_route.ReplyTarget(name="Quentin Lumbago", package=WA)
    assert "noir" in agent_reply.capture_instruction(target, "jarvis-capture-20261114-101112.png")


# ---------------------------------------------------------------- C1 : le verrou du serveur se relit avant de retenir

def locked_target(monkeypatch):
    sent = fake_phone(monkeypatch, contacts=[{"name": "Quentin Lumbago", "number": "+32470112233"}])
    jarvis, events, _ = make_agent()
    pid = people.resolve("Quentin Lumbago", "", TG, [{"name": "Quentin Lumbago", "number": "+32470112233"}]).id
    jarvis.desk.recent.note(reply_route.RecentEntry(pid, "Quentin Lumbago", TG, ("ktg",), time.time(), "+32470112233"))
    jarvis.desk.lock.update(True)
    return jarvis, sent


def test_stale_lock_with_readable_screen_is_lifted_and_gestures_are_given(monkeypatch):
    jarvis, sent = locked_target(monkeypatch)      # fake_phone : l'écran se lit = déverrouillé
    with FakeApp(jarvis.desk.outbox, lambda kind: "sent", locked=False) as app:
        result = run_reply(monkeypatch, jarvis, name="Quentin", text=SECRET_REPLY)
    assert "open_app" in result and "Réponse retenue" not in result
    assert jarvis.desk.held.pending() == () and jarvis.desk.lock.locked is False


@pytest.mark.parametrize("failure", ["refuse", "boom", "timeout", "empty", "systemui"])
def test_lock_is_kept_unless_the_answer_is_positive(monkeypatch, failure):
    jarvis, sent = locked_target(monkeypatch)

    def read(token):
        if failure == "refuse":
            raise phone.PhoneError("verrouillé")
        if failure == "boom":
            raise ValueError("réponse inattendue")
        if failure == "timeout":
            raise TimeoutError("trop long")
        if failure == "empty":
            return None
        return phone.Screen(package="com.android.systemui", activity="Keyguard", elements=(), width=10, height=10)
    monkeypatch.setattr(phone, "read_screen", read)
    with FakeApp(jarvis.desk.outbox, lambda kind: "sent", locked=True) as app:
        result = run_reply(monkeypatch, jarvis, name="Quentin", text=SECRET_REPLY)
    assert "Votre réponse est prête" in result and app.taken == []
    assert jarvis.desk.lock.locked is True
    assert [h.text for h in jarvis.desk.held.pending()] == [SECRET_REPLY]


def test_successful_screen_read_lifts_the_lock_so_end_of_turn_offers_held(monkeypatch):
    from jarvis import agent_tools
    fake_phone(monkeypatch)
    jarvis, events, _ = make_agent()
    jarvis.desk.lock.update(True)
    agent_tools.guarded_screen(jarvis, "t")
    assert jarvis.desk.lock.locked is False
    jarvis.desk.lock.update(True)
    offered = []
    monkeypatch.setattr(agent_reply, "offer_held", lambda agent: offered.append(1))
    held = outbox.HeldReply("h1", "p", "Quentin Lumbago", WA, ("k",), "x", "", time.time(), "")
    jarvis.desk.held.hold(held)
    agent_tools.guarded_screen(jarvis, "t")
    agent_reply.end_of_turn(jarvis)
    assert offered == [1]


def test_systemui_screen_read_does_not_lift_the_lock(monkeypatch):
    from jarvis import agent_tools
    fake_phone(monkeypatch, package="com.android.systemui")
    jarvis, events, _ = make_agent()
    jarvis.desk.lock.update(True)
    try:
        agent_tools.guarded_screen(jarvis, "t")
    except phone.PhoneError:
        pass
    assert jarvis.desk.lock.locked is True


def test_a_read_that_ends_after_a_newer_lock_post_does_not_lift_it(monkeypatch):
    """Relecture 22/11 : lecture commencée déverrouillé, POST « verrouillé » arrivé pendant la lecture : il gagne."""
    from jarvis import agent_tools
    fake_phone(monkeypatch)
    now = [100.0]
    jarvis, events, _ = make_agent()
    jarvis.desk.lock._clock = lambda: now[0]
    jarvis.desk.lock.update(False)

    def read_while_locking(token):
        now[0] += 1.0
        jarvis.desk.lock.update(True)   # SCREEN_OFF arrive pendant la lecture
        now[0] += 1.0
        return phone.Screen(package=WA, activity="Main", elements=(), width=10, height=10)
    monkeypatch.setattr(phone, "read_screen", read_while_locking)
    agent_tools.guarded_screen(jarvis, "t")
    assert jarvis.desk.lock.locked is True


def test_a_screen_read_by_the_legacy_path_does_not_lift_the_lock(monkeypatch):
    from jarvis import agent_tools
    fake_phone(monkeypatch)
    jarvis, events, _ = make_agent()
    jarvis.desk.lock.update(True)
    screen = phone.Screen(package=WA, activity="Main", elements=(), width=10, height=10, legacy=True)
    monkeypatch.setattr(phone, "read_screen", lambda token: screen)
    agent_tools.guarded_screen(jarvis, "t")
    assert jarvis.desk.lock.locked is True
    monkeypatch.setattr(phone, "read_screen", lambda token: phone.Screen(
        package=WA, activity="Main", elements=(), width=10, height=10))
    agent_tools.guarded_screen(jarvis, "t")
    assert jarvis.desk.lock.locked is False
