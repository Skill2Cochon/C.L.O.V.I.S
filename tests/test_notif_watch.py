"""1.48 L3 : zéro sondage en veille. Accès aux notifications accordé = la poussée est la seule source ; une relecture au
démarrage et une à la reconnexion du pont, jamais de période. Journal d'appels : lu sur l'événement `call` seulement."""
import logging
import threading
import time

import pytest

from clovis import copilot, notif_wait, phone, phone_bridge, server
from clovis.copilot import Copilot


class Counter:
    def __init__(self):
        self.notifications = 0
        self.calls = 0

    def read_notifications(self):
        self.notifications += 1
        return []

    def read_calls(self, limit):
        self.calls += 1
        return []


@pytest.fixture
def phone_calls(monkeypatch):
    counter = Counter()
    monkeypatch.setattr(phone, "notifications", counter.read_notifications)
    monkeypatch.setattr(phone, "call_log", counter.read_calls)
    monkeypatch.setattr(server, "sync_phone_backend", lambda: "app")
    monkeypatch.setattr(server, "NOTIFICATION_PERIOD_S", 0.05)
    monkeypatch.setattr(server, "FIRST_PASS_WAIT_S", 0.01)
    monkeypatch.setattr(server, "MAX_WAKE_S", 0.02)
    monkeypatch.setattr(copilot, "COLLECT_POLL_S", 0.05)
    return counter


def run_watcher(watcher, seconds, during=None):
    stop = threading.Event()
    thread = threading.Thread(target=watcher.run, args=(stop,), daemon=True)
    thread.start()
    time.sleep(seconds / 2)
    if during is not None:
        during()
    time.sleep(seconds / 2)
    stop.set()
    thread.join(2)


def make(tmp_path, granted):
    cfg = {}
    cop = Copilot(lambda: cfg, lambda kind, data: None, tmp_path / "copilot.json", launcher=lambda job: job())
    state = {"granted": granted}
    watcher = server.NotificationWatcher(server.EventBus(), cop, None, lambda: state["granted"])
    return watcher, cop, state


def test_with_the_access_granted_no_periodic_read_is_made(phone_calls, tmp_path, caplog):
    caplog.set_level(logging.INFO, logger="clovis.server")
    watcher, cop, _ = make(tmp_path, True)
    run_watcher(watcher, 0.8)
    assert phone_calls.notifications == 1          # la relecture unique du démarrage, puis plus rien (0,8 s = 16 périodes)
    assert phone_calls.calls == 1                  # journal d'appels : le repère du démarrage, puis seulement l'événement `call`
    lines = [r.getMessage() for r in caplog.records]
    assert "veille : relecture des notifications (démarrage)" in lines
    assert "veille : sondage coupé (accès aux notifications accordé)" in lines
    assert "veille : sondage gardé (accès absent)" not in lines


def test_a_failing_first_read_backs_off_instead_of_polling_every_second(phone_calls, tmp_path, monkeypatch):
    reads = []

    def failing():
        reads.append(time.monotonic())
        raise phone.PhoneError("listener_off")

    monkeypatch.setattr(phone, "notifications", failing)
    monkeypatch.setattr(server, "NOTIFICATION_PERIOD_S", 0.16)
    watcher, cop, _ = make(tmp_path, False)
    run_watcher(watcher, 0.8)
    # attente 0,01 ; 0,02 ; 0,04 ; 0,08 ; 0,16 puis plafonnée à la période : bien moins que 0,8 / 0,01 = 80 lectures
    assert 3 <= len(reads) <= 12
    gaps = [b - a for a, b in zip(reads, reads[1:])]
    assert gaps[-1] >= 0.1


def test_pushes_still_work_without_any_poll(phone_calls, tmp_path):
    watcher, cop, _ = make(tmp_path, True)
    payload = {"event": "posted", "key": "k1", "package": "com.whatsapp", "tag": "t1", "posted_at": int(time.time() * 1000),
               "title": "Paul", "text": "salut", "conversation": "", "group": False,
               "messages": [{"sender": "Paul", "text": "salut", "time": int(time.time() * 1000), "self": False}]}
    cop.cached_names = lambda: frozenset()
    run_watcher(watcher, 0.4, during=lambda: cop.queue_push(payload))
    assert phone_calls.notifications == 1
    assert [b.kind for b in cop._briefings.values()] == ["message"]   # la poussée a suffi


def test_the_call_event_reads_the_call_log_once_and_nothing_else_does(phone_calls, tmp_path):
    watcher, cop, _ = make(tmp_path, True)
    run_watcher(watcher, 0.6, during=lambda: cop.queue_push({"event": "call"}))
    assert phone_calls.calls == 2 and phone_calls.notifications == 1   # repère du démarrage + l'événement `call`


def test_a_bridge_reconnection_gives_exactly_one_more_read(phone_calls, tmp_path, caplog):
    caplog.set_level(logging.INFO, logger="clovis.server")
    watcher, cop, _ = make(tmp_path, True)
    run_watcher(watcher, 0.8, during=lambda: watcher.request_reread("reconnexion"))
    assert phone_calls.notifications == 2
    assert "veille : relecture des notifications (reconnexion)" in [r.getMessage() for r in caplog.records]


def test_without_the_access_the_15_second_safety_net_stays(phone_calls, tmp_path, caplog):
    caplog.set_level(logging.INFO, logger="clovis.server")
    watcher, cop, _ = make(tmp_path, False)
    run_watcher(watcher, 0.6)
    assert phone_calls.notifications >= 4          # 1.47 : sondage périodique (ici 0,05 s au lieu de 15 s)
    assert "veille : sondage gardé (accès absent)" in [r.getMessage() for r in caplog.records]


def test_losing_the_access_brings_the_poll_back_and_regaining_it_stops_it(phone_calls, tmp_path):
    watcher, cop, state = make(tmp_path, True)
    seen = {}

    def lose():
        seen["before"] = phone_calls.notifications
        state["granted"] = False
        watcher.request_check()

    run_watcher(watcher, 0.8, during=lose)
    assert seen["before"] == 1 and phone_calls.notifications >= 4
    state["granted"] = True
    watcher.request_check()
    time.sleep(0.1)
    stopped_at = phone_calls.notifications
    run_watcher(watcher, 0.4)
    assert phone_calls.notifications <= stopped_at + 1


def test_listener_granted_reads_the_access_desk_and_an_unknown_state_is_not_granted():
    class State:
        def __init__(self, granted):
            self.granted = granted

    class Desk:
        def __init__(self, state):
            self.value = state

        def state(self):
            if isinstance(self.value, Exception):
                raise self.value
            return self.value

    assert notif_wait.listener_granted(Desk(State((("accessibility", True), ("notifications", True)))))
    assert not notif_wait.listener_granted(Desk(State((("notifications", False),))))
    assert not notif_wait.listener_granted(Desk(State((("accessibility", True),))))   # id inconnu : pas accordé
    assert not notif_wait.listener_granted(Desk(None))
    assert not notif_wait.listener_granted(Desk(RuntimeError("pont")))


def test_the_bridge_tells_a_successful_hello_after_a_failure_only(monkeypatch):
    phone_bridge.reset()
    from types import SimpleNamespace
    ok = SimpleNamespace(routes=frozenset())
    answers = iter([None, ok, ok, None, ok])
    monkeypatch.setattr(phone_bridge, "_handshake", lambda: next(answers))
    heard = []
    monkeypatch.setattr(phone_bridge, "_reconnect_hooks", [lambda: heard.append(1)])
    for _ in range(5):
        phone_bridge.hello(fresh=True)
    assert heard == [1, 1]       # le 2e hello (après l'échec) et le 5e ; jamais le 3e
    phone_bridge.reset()


# ------------------------------------------------------------------ 1.69 : applications décochées = silence complet

OUTLOOK, TEAMS, GMAIL = "com.microsoft.office.outlook", "com.microsoft.teams", "com.google.android.gm"


class SpyCopilot:
    """Copilote minimal : note ce qu'il reçoit (la liste observée) ; jamais de contenu dans les attributs publics."""

    def __init__(self):
        self.observed = []

    def handles(self, item, items=None):
        return False

    def messaging(self, item):
        return False

    def observe_notifications(self, items, first_pass, raw_empty=None):
        self.observed.append([i["packageName"] for i in items])

    def enabled(self):
        return False

    def tick(self):
        pass


def notice(package, title="Secret-titre", text="Secret-texte", nid=1):
    return {"key": "0|%s|%d|x" % (package, nid), "id": nid, "packageName": package, "title": title, "content": text, "tag": ""}


@pytest.fixture
def levels_config(monkeypatch):
    config = {"notif_levels": {GMAIL: "inform", "com.whatsapp": "silent"}}   # Outlook et Teams décochés
    monkeypatch.setattr(server, "load_config", lambda: config)
    monkeypatch.setattr(server, "sync_phone_backend", lambda: "app")
    return config


def poll_once(monkeypatch, items):
    bus, spy = server.EventBus(), SpyCopilot()
    watcher = server.NotificationWatcher(bus, spy, None, lambda: True)
    watcher._first_pass = False
    monkeypatch.setattr(phone, "notifications", lambda: items)
    watcher._poll()
    return bus, spy, watcher


def test_poll_drops_unchecked_apps_before_the_feed_and_the_copilot(levels_config, monkeypatch, caplog):
    caplog.set_level(logging.INFO, logger="clovis.server")
    items = [notice(OUTLOOK, nid=1), notice(GMAIL, nid=2), notice(TEAMS, nid=3), notice("com.whatsapp", nid=4)]
    bus, spy, watcher = poll_once(monkeypatch, items)
    events = bus.since(0, 0)
    assert [e["data"]["app"] for e in events if e["type"] == "notification"] == [GMAIL, "com.whatsapp"]
    assert spy.observed == [[GMAIL, "com.whatsapp"]]                      # _observe reçoit la liste filtrée
    assert "veille : 2 notifications écartées (application décochée)" in [r.getMessage() for r in caplog.records]
    everything = " ".join(r.getMessage() for r in caplog.records)
    assert "Secret" not in everything and OUTLOOK not in everything        # ni titre, ni texte, ni paquet écarté


def test_poll_with_only_unchecked_apps_emits_nothing_and_logs_nothing_private(levels_config, monkeypatch, caplog):
    caplog.set_level(logging.INFO, logger="clovis.server")
    bus, spy, _ = poll_once(monkeypatch, [notice(OUTLOOK), notice(TEAMS, nid=2)])
    assert bus.since(0, 0) == []
    assert "Secret" not in " ".join(r.getMessage() for r in caplog.records)


def test_a_checked_outlook_passes_and_nothing_is_logged_when_nothing_is_dropped(levels_config, monkeypatch, caplog):
    caplog.set_level(logging.INFO, logger="clovis.server")
    levels_config["notif_levels"][OUTLOOK] = "inform"
    bus, spy, _ = poll_once(monkeypatch, [notice(OUTLOOK), notice(GMAIL, nid=2)])
    assert [e["data"]["app"] for e in bus.since(0, 0)] == [OUTLOOK, GMAIL]
    assert not [r for r in caplog.records if "écartées" in r.getMessage()]


def test_an_unchecked_notification_is_still_marked_seen_so_checking_it_later_does_not_replay_old_ones(levels_config, monkeypatch):
    _, _, watcher = poll_once(monkeypatch, [notice(OUTLOOK, nid=7)])
    assert "0|%s|7|x" % OUTLOOK in watcher._seen


# ------------------------------------------------------------------ 1.69 (correction) : sondage filtré et copilote

CLOVIS = "app.clovis.pocket"


def real_copilot(tmp_path, config):
    return Copilot(lambda: config, lambda kind, data: None, tmp_path / "copilot.json", time.time,
                   launcher=lambda job: job())


def wa_notice(title, text, nid, tag):
    return {"key": "0|com.whatsapp|%d|%s" % (nid, tag), "id": nid, "packageName": "com.whatsapp", "title": title,
            "content": text, "tag": tag}


def test_a_message_read_on_the_phone_still_cancels_its_file_when_only_clovis_is_left(levels_config, monkeypatch, tmp_path, caplog):
    caplog.set_level(logging.INFO)
    levels_config["notif_levels"]["com.whatsapp"] = "inform"
    monkeypatch.setattr(phone, "contacts", lambda: [])
    cop = real_copilot(tmp_path, levels_config)
    watcher = server.NotificationWatcher(server.EventBus(), cop, None, lambda: True)
    own = notice(CLOVIS, title="Clovis", text="En marche", nid=99)
    init = wa_notice("Init", "init", 1, "ti")
    lists = iter([[own, init], [own, init, wa_notice("Paul", "salut", 2, "tp")], [own], [own], [own]])
    monkeypatch.setattr(phone, "notifications", lambda: next(lists))
    for _ in range(5):
        watcher._poll()
    files = list(cop._briefings.values())
    assert len(files) == 1 and files[0].state is copilot.State.CANCELLED
    assert not [r for r in caplog.records if "suspecte" in r.getMessage()]


def test_a_really_empty_list_after_a_list_with_only_clovis_is_suspect_and_cancels_nothing(levels_config, monkeypatch, tmp_path, caplog):
    """Constat 1 (contre-relecture) : la garde juge la liste BRUTE précédente (Clovis y compris), pas les seules applis gérées."""
    caplog.set_level(logging.INFO)
    levels_config["notif_levels"]["com.whatsapp"] = "inform"
    monkeypatch.setattr(phone, "contacts", lambda: [])
    cop = real_copilot(tmp_path, levels_config)
    watcher = server.NotificationWatcher(server.EventBus(), cop, None, lambda: True)
    own = notice(CLOVIS, title="Clovis", text="En marche", nid=99)
    lists = iter([[own], [own], [], [], []])
    monkeypatch.setattr(phone, "notifications", lambda: next(lists))
    watcher._poll()
    watcher._poll()
    when = int(time.time() * 1000)
    cop.queue_push({"event": "posted", "key": "0|com.whatsapp|2|tp", "package": "com.whatsapp", "tag": "tp", "posted_at": when,
                    "title": "Paul", "text": "salut", "conversation": "", "group": False,
                    "messages": [{"sender": "Paul", "text": "salut", "time": when, "self": False}]})
    cop.process_pushes()
    assert [b.state for b in cop._briefings.values()] == [copilot.State.COLLECTING]
    for _ in range(3):
        watcher._poll()
    assert [b.state for b in cop._briefings.values()] == [copilot.State.COLLECTING]
    assert len([r for r in caplog.records if "suspecte" in r.getMessage()]) == 3
    assert "Paul" not in " ".join(r.getMessage() for r in caplog.records)


def test_a_really_empty_phone_list_is_still_judged_suspect(levels_config, monkeypatch, tmp_path, caplog):
    caplog.set_level(logging.INFO)
    levels_config["notif_levels"]["com.whatsapp"] = "inform"
    monkeypatch.setattr(phone, "contacts", lambda: [])
    cop = real_copilot(tmp_path, levels_config)
    watcher = server.NotificationWatcher(server.EventBus(), cop, None, lambda: True)
    lists = iter([[wa_notice("Init", "init", 1, "ti")], [wa_notice("Init", "init", 1, "ti"), wa_notice("Paul", "salut", 2, "tp")],
                  [], [], []])
    monkeypatch.setattr(phone, "notifications", lambda: next(lists))
    for _ in range(5):
        watcher._poll()
    assert list(cop._briefings.values())[0].state is copilot.State.COLLECTING
    assert len([r for r in caplog.records if "suspecte" in r.getMessage()]) == 3


def test_the_dropped_line_is_written_only_when_the_count_changes(levels_config, monkeypatch, caplog):
    caplog.set_level(logging.INFO, logger="clovis.server")
    bus, spy = server.EventBus(), SpyCopilot()
    watcher = server.NotificationWatcher(bus, spy, None, lambda: True)
    watcher._first_pass = False
    lists = iter([[notice(OUTLOOK)], [notice(OUTLOOK)], [notice(OUTLOOK), notice(TEAMS, nid=2)], [notice(OUTLOOK), notice(TEAMS, nid=2)],
                  [notice(GMAIL)], [notice(OUTLOOK)]])
    monkeypatch.setattr(phone, "notifications", lambda: next(lists))
    for _ in range(6):
        watcher._poll()
    lines = [r.getMessage() for r in caplog.records if "écartées" in r.getMessage()]
    assert lines == ["veille : 1 notifications écartées (application décochée)",
                     "veille : 2 notifications écartées (application décochée)",
                     "veille : 1 notifications écartées (application décochée)"]
