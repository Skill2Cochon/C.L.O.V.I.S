"""Accueil v2 (cahier section 6) : reprise de la demande d'origine après un accord, et ses huit garde-fous.
Faux modèle, faux téléphone, faux pont des accès. Aucun texte de demande dans les journaux."""
import dataclasses
import logging
import time

import pytest

from jarvis import access, agent_access
from tests.test_access import (Bridge, Mono, Phone, answer_cards, contacts_refused, make_agent, scripted, screen,
                               tool_call)

REQUEST = "trouve Zorbanette dans mes contacts"
KNOWN = [{"name": "Zorbanette", "number": "+32475123456"}]


class Setup:
    """Une demande qui échoue faute de contacts, « oui », la page s'ouvre. `grant()` simule l'accord."""

    def __init__(self, monkeypatch, tools=None, nag="daily", clock=None, answers=(True,), request=REQUEST, source="page", run=True):
        self.mono = clock or Mono()
        self.phone = Phone(monkeypatch, screen("org.exemple.notes"), contacts=contacts_refused())
        self.jarvis, self.events, self.bridge, _ = make_agent(monkeypatch, nag=nag, clock=self.mono)
        self.monkeypatch = monkeypatch
        self.seen = scripted(monkeypatch, tools or [tool_call("find_contact", name="Zorbanette")])
        answer_cards(self.jarvis, self.events, list(answers))
        if run:
            self.jarvis.handle(request, source=source)
        self.emitted = []

    def grant(self, after_s=30):
        self.mono.now += after_s
        self.bridge.missing = set()
        self.phone.contacts_answer = KNOWN
        self.seen = scripted(self.monkeypatch, [tool_call("find_contact", name="Zorbanette")])
        agent_access.announce_change(self.jarvis, lambda kind, data: self.emitted.append((kind, data)))
        wait_free(self.jarvis)
        return self

    def replies(self):
        return [data["text"] for kind, data in self.emitted if kind == "reply"]

    def replayed(self):
        users = [m["content"] for call in self.seen for m in call["messages"] if m.get("role") == "user"]
        return any(isinstance(c, str) and REQUEST in c or isinstance(c, list) and REQUEST in str(c) for c in users)


def wait_free(jarvis):
    deadline = time.time() + 5
    while jarvis.busy and time.time() < deadline:
        time.sleep(0.005)
    time.sleep(0.02)


PHRASE_158 = "C'est bon, j'ai l'accès aux contacts. Je reprends : chercher ce contact ?"


def test_replay_runs_once_within_the_delay_with_the_full_text_and_the_address_word(monkeypatch, caplog):
    setup = Setup(monkeypatch)
    with caplog.at_level(logging.INFO, logger="jarvis.access"):
        setup.grant(after_s=30)
    assert setup.replies()[0] == "C'est accordé, Monsieur. Je reprends."
    assert setup.replayed() and "accès : reprise après accord (contacts)" in caplog.text
    assert "Zorbanette" not in caplog.text and REQUEST not in caplog.text   # aucun texte au journal
    assert PHRASE_158 not in setup.replies()
    assert "refais sa demande" not in setup.jarvis.access.resume_line()   # la proposition 1.58 est retirée
    users_before = len([1 for k, d in setup.events if k == "user"])
    setup.grant(after_s=1)   # un second retour : jamais de seconde reprise
    assert not any("Je reprends." in text for text in setup.replies()[1:])
    assert len([1 for k, d in setup.events if k == "user"]) == users_before


@pytest.mark.parametrize("form,expected", [("madame", "C'est accordé, Madame. Je reprends."),
                                           ("aucune", "C'est accordé. Je reprends.")])
def test_the_address_word_follows_address_form(monkeypatch, form, expected):
    setup = Setup(monkeypatch)
    setup.jarvis._get_config()["address_form"] = form
    setup.grant()
    assert setup.replies()[0] == expected


def test_replay_is_the_origin_source_and_a_normal_turn(monkeypatch):
    setup = Setup(monkeypatch, source="voix")
    page_source = []
    original = setup.jarvis.submit
    setup.jarvis.submit = lambda text, ids=(), source="page": (page_source.append((text, source)), original(text, ids, source))[1]
    setup.grant()
    assert page_source == [(REQUEST, "voix")]


def test_no_replay_after_120_seconds(monkeypatch):
    setup = Setup(monkeypatch).grant(after_s=agent_access.REPLAY_S + 1)
    assert setup.replies() == [PHRASE_158] and not setup.replayed()


def test_replay_at_exactly_the_limit(monkeypatch):
    assert Setup(monkeypatch).grant(after_s=agent_access.REPLAY_S).replayed()


def test_no_replay_after_another_request(monkeypatch):
    setup = Setup(monkeypatch)
    setup.jarvis.note_request()   # /api/chat (dont « suivant » pris par `_media_by_voice`), `parle`, STOP, livraison
    setup.grant()
    assert setup.replies() == [PHRASE_158] and not setup.replayed()


def test_no_replay_when_the_agent_is_busy_or_waits_for_a_card(monkeypatch):
    setup = Setup(monkeypatch)
    assert setup.jarvis._busy.acquire(blocking=False)
    setup.grant()
    setup.jarvis._busy.release()
    assert setup.replies() == [] and not setup.replayed()


def test_no_replay_for_a_page_opened_by_the_phone_access_tool(monkeypatch):
    setup = Setup(monkeypatch, tools=[tool_call("phone_access", action="open", id="contacts")],
                  request="ouvre la page d'accès aux contacts")
    page = setup.jarvis.access._opened[0]
    assert page.origin == agent_access.ORIGIN_TOOL and page.replay == ""
    setup.grant()
    assert setup.replies() and setup.replies()[0].startswith("C'est bon, j'ai l'accès aux contacts")
    assert not any("Je reprends." == r[-len("Je reprends."):] and r.startswith("C'est accordé") for r in setup.replies())


def test_replay_for_a_tool_absent_from_the_action_table(monkeypatch):
    assert "set_wallpaper" not in access.TOOL_ACTION   # l'action n'est pas connue : la reprise n'en dépend pas
    setup = Setup(monkeypatch, run=False)
    jarvis = setup.jarvis
    jarvis._request_text = "change mon fond d'écran"   # le tour d'origine : son outil échoue faute de contacts
    agent_access.on_failure(jarvis, "set_wallpaper", contacts_refused())
    page = jarvis.access._opened[-1]
    assert page.origin == agent_access.ORIGIN_FAILURE and page.replay == "change mon fond d'écran" and page.action == ""
    setup.grant()
    assert setup.replies()[0] == "C'est accordé, Monsieur. Je reprends."


def test_no_replay_when_the_turn_had_read_the_screen(monkeypatch):
    setup = Setup(monkeypatch, tools=[tool_call("read_screen"), tool_call("find_contact", name="Zorbanette")])
    page = setup.jarvis.access._opened[0]
    assert page.read_turn is True
    setup.grant()
    assert setup.replies() == [PHRASE_158] and not setup.replayed()


def test_no_replay_with_a_quoted_text_or_a_live_briefing(monkeypatch):
    for field in ("quoted", "briefing"):
        setup = Setup(monkeypatch)
        desk = setup.jarvis.access
        desk._opened = tuple(dataclasses.replace(p, **{field: True}) for p in desk._opened)
        setup.grant()
        assert setup.replies() == [PHRASE_158] and not setup.replayed(), field


def test_no_replay_for_an_attachment_a_server_request_or_a_replay_itself(monkeypatch):
    setup = Setup(monkeypatch)
    desk = setup.jarvis.access
    desk._opened = tuple(dataclasses.replace(p, ordinary=False) for p in desk._opened)
    setup.grant()
    assert setup.replies() == [PHRASE_158] and not setup.replayed()


def test_ordinary_flag_is_false_for_attachments_server_requests_and_replays(monkeypatch):
    setup = Setup(monkeypatch)
    jarvis = setup.jarvis
    for attr, value in (("_attached", True), ("_from_user", False), ("_is_replay", True)):
        saved = getattr(jarvis, attr)
        setattr(jarvis, attr, value)
        assert agent_access._origin_facts(jarvis, agent_access.ORIGIN_FAILURE)["ordinary"] is False, attr
        setattr(jarvis, attr, saved)
    assert agent_access._origin_facts(jarvis, agent_access.ORIGIN_FAILURE)["ordinary"] is True


def test_the_replayed_turn_is_recognised_and_never_replayed_again(monkeypatch):
    setup = Setup(monkeypatch)
    setup.grant()
    assert setup.jarvis._replay_marker == "" and setup.jarvis._is_replay is True   # reconnu au début du tour rejoué


def test_new_conversation_and_stop_cancel_the_replay(monkeypatch):
    for action in ("reset", "stop"):
        setup = Setup(monkeypatch)
        getattr(setup.jarvis, action)()
        setup.grant()
        assert setup.replies() == [PHRASE_158] and not setup.replayed(), action


def test_reset_and_stop_empty_every_replay_and_resume_offer(monkeypatch):
    setup = Setup(monkeypatch)
    desk = setup.jarvis.access
    desk.changed()   # accès toujours manquant : la page reste attendue
    assert all(page.replay == REQUEST for page in desk._opened)
    setup.bridge.missing = set()
    desk.changed()
    assert desk.resume_line() != ""
    setup.jarvis.reset()
    assert desk.resume_line() == "" or "Zorbanette" not in desk.resume_line()


def test_settings_page_guard_blocks_the_replay_for_special_accesses_but_not_for_dialogs():
    mono, bridge = Mono(), Bridge(missing=("accessibility",))
    desk = agent_access.AccessDesk(clock=mono, reader=bridge.reader, opener=bridge.opener, version_probe=lambda: None,
                                   monotonic=mono)
    desk.note_opened("accessibility", "lire l'écran", "lis l'écran", replay="lis l'écran",
                     origin=agent_access.ORIGIN_FAILURE)
    desk.state(force=True)
    bridge.missing = set()
    desk.changed()
    assert desk.settings_guarded()   # accordé dans les Réglages d'Android : pas de reprise (180 s de garde)
    assert agent_access.DIALOG_IDS == {"mic", "post_notifications", "contacts", "call_log", "sms_read", "sms_send", "call"}
    bridge.missing = {"contacts"}
    desk2 = agent_access.AccessDesk(clock=mono, reader=bridge.reader, opener=bridge.opener, version_probe=lambda: None,
                                    monotonic=mono)
    desk2.note_opened("contacts", "x", "y", replay="y", origin=agent_access.ORIGIN_FAILURE)
    desk2.state(force=True)
    bridge.missing = set()
    desk2.changed()
    assert not desk2.settings_guarded()   # accordé par une boîte d'Android : la garde des Réglages ne compte plus


def test_resume_text_needs_the_settings_guard_down(monkeypatch):
    setup = Setup(monkeypatch)
    page = setup.jarvis.access._opened[0]
    assert setup.jarvis.access.settings_guarded()
    assert agent_access.resume_text(setup.jarvis, page) == ""   # garde vive : aucune reprise
    setup.bridge.missing = set()
    setup.jarvis.access.changed()   # accordé par une boîte d'Android : la garde des Réglages tombe
    assert not setup.jarvis.access.settings_guarded()
    assert agent_access.resume_text(setup.jarvis, page) == REQUEST


def test_replay_text_is_memory_only(monkeypatch, tmp_path):
    path = tmp_path / agent_access.STATE_FILE_NAME
    Phone(monkeypatch, screen("org.exemple.notes"), contacts=contacts_refused())
    jarvis, events, bridge, _ = make_agent(monkeypatch, path=path)
    scripted(monkeypatch, [tool_call("find_contact", name="Zorbanette")])
    answer_cards(jarvis, events, [True])
    jarvis.handle(REQUEST)
    assert jarvis.access._opened[0].replay == REQUEST
    assert not path.exists() or REQUEST not in path.read_text(encoding="utf-8")


def test_neutral_card_phrase_in_a_turn_that_read_a_third_party_content(monkeypatch):
    Phone(monkeypatch, screen("org.exemple.notes"), contacts=contacts_refused())
    jarvis, events, bridge, _ = make_agent(monkeypatch)
    scripted(monkeypatch, [tool_call("read_screen"), tool_call("find_contact", name="Zorbanette")])
    answer_cards(jarvis, events, [False])
    jarvis.handle("lis l'écran puis cherche Zorbanette")
    cards = [data for kind, data in events if kind == "confirm"]
    assert cards and cards[0]["summary"] == "Il me manque l'accès aux contacts. Je vous ouvre la page"
    assert "chercher ce contact" not in cards[0]["summary"]
    # sans lecture, la phrase d'avant, avec l'action de l'outil
    Phone(monkeypatch, screen("org.exemple.notes"), contacts=contacts_refused())
    jarvis, events, bridge, _ = make_agent(monkeypatch)
    scripted(monkeypatch, [tool_call("find_contact", name="Zorbanette")])
    answer_cards(jarvis, events, [False])
    jarvis.handle("cherche Zorbanette")
    assert "chercher ce contact" in [d for k, d in events if k == "confirm"][0]["summary"]
