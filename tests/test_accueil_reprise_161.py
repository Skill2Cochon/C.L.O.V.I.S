"""1.61, reprise après les relectures de l'accueil : un test par correction."""
import re
from pathlib import Path

from clovis import access, agent_access, intro, onboarding_trial
from clovis.memory import Gesture
from tests.test_access import make_agent
from tests.test_accueil_v2_routes import call, srv  # noqa: F401  (fixture du serveur de test)

HTML = (Path(__file__).parent.parent / "clovis" / "ui" / "index.html").read_text(encoding="utf-8")
TODAY, TOMORROW, LATER = "2026-11-29", "2026-11-30", "2026-12-02"
REQUEST = "trouve Zorbanette dans mes contacts"


# ---------------------------------------------------------------- expérience D1 : « Plus tard » ne revient qu'une fois

def _later_ledger():
    ledger = intro.empty("2026-11-20", False)
    ledger = intro.decide(ledger, "battery", "later", TODAY)
    return intro.propose(ledger, "battery", False, 1, 0.0)


def test_a_later_card_shown_without_an_answer_does_not_come_back_every_day():
    ledger = _later_ledger()
    assert intro.eligible(ledger, "battery", TOMORROW)
    ledger, status = intro.mark_shown(ledger, "battery")
    assert status == "ok"
    for day in (TOMORROW, "2026-12-01", LATER, "2026-12-10"):
        assert not intro.eligible(ledger, "battery", day)


def test_a_later_card_that_came_back_is_parked_by_a_second_later():
    ledger, _ = intro.mark_shown(_later_ledger(), "battery")
    ledger = intro.decide(ledger, "battery", "later", TOMORROW)
    assert intro.item_state(ledger, "battery") == "parked"


# ---------------------------------------------------------------- sécurité D1, D2, D3 : la reprise

def _open_with(monkeypatch, during, gestures=()):
    clovis, _, bridge, _ = make_agent(monkeypatch)
    clovis._request_text = REQUEST
    clovis._gestures = tuple(gestures)
    real = clovis.access._opener

    def opener(access_id):
        during(clovis)
        return real(access_id)

    clovis.access._opener = opener
    agent_access.open_page(clovis, "contacts", "find_contact", agent_access.ORIGIN_FAILURE)
    return clovis.access._opened[0]


def test_a_stop_during_the_opening_cancels_the_replay(monkeypatch):
    def during(clovis):
        clovis.note_request()
        clovis.stop()
    page = _open_with(monkeypatch, during)
    assert page.replay == "" and page.request == ""


def test_a_new_conversation_during_the_opening_cancels_the_replay(monkeypatch):
    page = _open_with(monkeypatch, lambda clovis: clovis.reset())
    assert page.replay == "" and page.request == ""


def test_the_replay_is_kept_when_nothing_happens_during_the_opening(monkeypatch):
    page = _open_with(monkeypatch, lambda clovis: None)
    assert page.replay == REQUEST


def test_no_replay_when_the_origin_turn_already_did_a_gesture(monkeypatch):
    page = _open_with(monkeypatch, lambda clovis: None, [Gesture("media", "pause", "fait")])
    assert page.replay == ""


def test_reads_and_failed_gestures_do_not_block_the_replay(monkeypatch):
    gestures = [Gesture("read_screen", "", "écran x"), Gesture("find_contact", "", "0 contacts"),
                Gesture("media", "pause", "erreur : refus"), Gesture("tap", "", "refusé")]
    page = _open_with(monkeypatch, lambda clovis: None, gestures)
    assert page.replay == REQUEST


# ---------------------------------------------------------------- sécurité D4 : l'essai ne bloque pas la voix sans fin

class Clock:
    now = 100.0

    def __call__(self):
        return self.now


def test_the_trial_lock_has_a_total_duration_even_if_the_page_keeps_renewing_it():
    clock = Clock()
    lock = onboarding_trial.TrialLock(clock)
    for _ in range(100):
        lock.set(True)
        clock.now += 50
    assert not lock.active()
    lock.set(True)   # une page qui insiste ne le relance pas
    assert not lock.active()
    lock.set(False)
    lock.set(True)   # un nouvel essai, lui, repart
    assert lock.active()


def test_a_page_only_renews_the_lock_while_visible():
    assert re.search(r'S\.screen === "trial" && document\.visibilityState === "visible"\) ctx\.api\("/api/onboarding/trial"', HTML)


# ---------------------------------------------------------------- expérience D2, D3, D4, M2, M3, M4 (page)

def test_the_dictation_card_does_not_offer_a_download_the_app_cannot_do():
    assert 'function dlAvailable() { return !!native && typeof native.startSttDownload === "function"; }' in HTML
    assert 'dlAvailable() ? ["Télécharger", () => nativeCall("startSttDownload")] : ["Compris", null]' in HTML
    assert "arrivera dans une mise à jour de l'app" in HTML


def test_the_status_screen_is_reachable_without_a_pairing_key():
    assert "const onboarding = window.clovisOnboarding &&" in HTML and "pairKey && window.clovisOnboarding" not in HTML


def test_the_key_probe_waits_longer_than_the_server_probe():
    from clovis import providers
    wait = int(re.search(r"TEST_WAIT_MS = (\d+);", HTML).group(1))
    assert wait > providers.PROBE_TIMEOUT_S * 1000


def test_voice_cards_are_reopened_when_the_app_lost_the_prints():
    assert 'VOICE_CHECKS = { voiceprint: "getVoiceprint", parle: "getPresencePrint", speaker_check: "getSpeakerPrint" }' in HTML
    assert '{ id: it.id, choice: "reopen", reset: true }' in HTML and "voiceResync(view.items);" in HTML


def test_the_confirm_card_follows_confirm_mode():
    assert 'never: "Je ne demande jamais' not in HTML and "Je ne vous demande jamais votre accord." in HTML
    assert "Je vous demande votre accord pour tout geste définitif." in HTML and "cardTitle(pending.id, spec)" in HTML


def test_reopen_turns_the_setting_back_on_for_routines_style_and_notes():
    assert 'routines: ["routines_mode", "on"], style: ["style_mode", "exemples"], notes: ["notes_mode", "on"]' in HTML


def test_reopen_of_an_access_line_forgets_the_never_ask(srv):
    key = srv[0]
    forgotten = []
    desk = __import__("clovis.server", fromlist=["x"]).ClovisHandler.agent.access
    desk.forget_never = lambda access_id: forgotten.append(access_id)
    call("/api/intro/decide", key, {"id": "calls_sms", "choice": "reopen"})
    assert forgotten == list(intro.ACCESS_BEHIND["calls_sms"])


def test_the_access_ledger_forgets_a_never():
    ledger = access.noted_never(access.NagLedger(), "contacts")
    assert access.forgot_never(ledger, "contacts").never == frozenset()
