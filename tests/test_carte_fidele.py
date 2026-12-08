"""Lot 1.73 (B) : carte fidèle. Le résumé est entier partout, le journal ne reçoit ni texte ni numéro, la porte de
provenance (T2, `agent_provenance`) est consultée en premier. Noms et textes inventés ; aucun appel réel au téléphone.
La porte de T2 est remplacée par un faux (le module réel est livré par une autre tâche)."""
import re
import sys
import threading
import time
import types

import pytest

import clovis as clovis_pkg
from clovis import agent as agent_module
from clovis import agent_cards, agent_reply, outbox, phone, policy

WA = "com.whatsapp"
SMS = "com.google.android.apps.messaging"
LONG_TEXT = ("Bonjour Sam, je serai en retard ce soir car la réunion de Zorblax finit tard, garde-moi une part de "
             "gâteau et ne m'attends pas pour le dîner. " * 4).strip()
NUMBER = "+32470123456"


# ---------------------------------------------------------------- outils

@pytest.fixture
def prov(monkeypatch):
    """Faux `agent_provenance` : enregistre les appels, rend `fake.reason` (None par défaut)."""
    fake = types.ModuleType("clovis.agent_provenance")
    fake.calls, fake.reason = [], None

    def gate_reason(agent, tool, package, label, args):
        fake.calls.append((tool, package, label, dict(args)))
        return fake.reason

    fake.gate_reason = gate_reason
    monkeypatch.setitem(sys.modules, "clovis.agent_provenance", fake)
    monkeypatch.setattr(clovis_pkg, "agent_provenance", fake, raising=False)
    return fake


def make_agent(**config):
    events, logged = [], []
    settings = {"deepseek_key": "k", "portal_token": "t", "confirm_mode": policy.CONFIRM_MONEY_SYSTEM, **config}
    clovis = agent_module.Agent(lambda: settings, lambda kind, data: events.append((kind, data)))
    clovis._log = lambda kind, **fields: logged.append((kind, fields))
    return clovis, events, logged


def briefing_of(sender="Sam Durand", package=SMS, number=NUMBER, proposals=("Oui, à demain.", "Non, désolé.")):
    return agent_module.ActiveBriefing(
        briefing_id="b1", kind="message", package=package, app_label="Messages", sender=sender, number=number,
        proposals=proposals, data_block="<<<DONNEES-x>>>\n<<<FIN-x>>>", locked=True, delivered_at=time.time(),
        turn_id=0, reply_keys=("k1",), proposals_spoken=False)


def wait_until(condition, timeout_s=3.0):
    deadline = time.monotonic() + timeout_s
    while not condition() and time.monotonic() < deadline:
        time.sleep(0.01)
    return condition()


def ask(clovis, work, answer=False):
    """Lance `work()` dans un fil. Rend (carte_vue, resultat) : si une carte attend, elle reçoit `answer`."""
    box = {}
    thread = threading.Thread(target=lambda: box.setdefault("result", work()), daemon=True)
    thread.start()
    deadline = time.monotonic() + 2.0
    while thread.is_alive() and not clovis.awaiting_confirmation and time.monotonic() < deadline:
        time.sleep(0.005)
    shown = clovis.awaiting_confirmation
    if shown:
        assert clovis.answer_pending(answer)
    thread.join(3)
    assert not thread.is_alive()
    return shown, box.get("result")


def cards(events):
    return [data for kind, data in events if kind == "confirm"]


def screen_with_header(header, package=WA):
    elements = (phone.Element(index=1, label=header, kind="TextView", center=(500, 100)),
                phone.Element(index=2, label="Envoyer", kind="Button", center=(900, 1900)))
    return phone.Screen(package=package, activity="Main", elements=elements, width=1000, height=2000)


# ---------------------------------------------------------------- carte entière

def test_card_shows_whole_text_and_full_recipient(monkeypatch, prov):
    monkeypatch.setattr(phone, "contacts", lambda: [{"name": "Sam Durand", "number": NUMBER}])
    clovis, events, _ = make_agent(confirm_mode=policy.CONFIRM_ALWAYS)
    clovis._briefing = briefing_of()
    shown, result = ask(clovis, lambda: agent_reply.reply_message(clovis, {"name": "", "text": LONG_TEXT}, "t"))
    assert shown and agent_cards.REFUSED in result
    summary = cards(events)[-1]["summary"]
    assert summary == "Répondre à Sam Durand (%s) dans Messages : « %s »" % (NUMBER, LONG_TEXT)
    assert len(LONG_TEXT) > 200


def test_tap_summary_is_whole_with_header_and_typed_text():
    clovis, _, _ = make_agent()
    clovis._screen = screen_with_header("Sam Durand")
    clovis._last_typed = LONG_TEXT
    assert agent_cards.tap_summary(clovis, "Envoyer", WA) == "Envoyer « %s » à Sam Durand dans WhatsApp" % LONG_TEXT
    assert (agent_cards.tap_summary(clovis, "Publier", "com.instagram.android")
            == "Appuyer sur « Publier » dans Instagram (conversation : Sam Durand)")
    clovis._last_typed = ""
    assert (agent_cards.tap_summary(clovis, "Envoyer", WA)
            == "Appuyer sur « Envoyer » dans WhatsApp (conversation : Sam Durand)")


def test_tap_summary_without_label_or_header():
    clovis, _, _ = make_agent()
    clovis._screen = None
    clovis._last_typed = "salut"
    assert agent_cards.tap_summary(clovis, "  ", WA) == "Appuyer sur un bouton sans nom dans WhatsApp après avoir écrit « salut »"
    clovis._last_typed = ""
    assert agent_cards.tap_summary(clovis, "", WA) == "Appuyer sur un bouton sans nom dans WhatsApp"
    assert agent_cards.tap_summary(clovis, "Publier", "com.instagram.android") == "Appuyer sur « Publier » dans Instagram"


def test_enter_summary_is_whole():
    clovis, _, _ = make_agent()
    clovis._last_typed = LONG_TEXT
    assert agent_cards.enter_summary(clovis, WA) == "Valider « %s » dans WhatsApp (touche Entrée)" % LONG_TEXT


def test_recipient_label_and_words_fall_back_on_the_name(monkeypatch):
    monkeypatch.setattr(phone, "contacts", lambda: [{"name": "Sam Durand", "number": "+32 470 12 34 56"}])
    assert agent_cards.recipient_label("0470 12 34 56") == "Sam Durand"   # mêmes 9 derniers chiffres, comme avant
    assert agent_cards.recipient_label("+32470123456") == "Sam Durand"
    assert agent_cards.recipient_label("+32499999999") == "" and agent_cards.recipient_label("") == ""
    assert agent_cards.recipient_words({"number": NUMBER}) == frozenset({"sam", "durand"})
    assert agent_cards.recipient_words({"target_name": "SAM  durand"}) == frozenset({"sam", "durand"})
    assert agent_cards.recipient_words({"target_name": "Sam"}) == frozenset()          # égalité, pas un morceau
    assert agent_cards.recipient_words({"number": "+32499999999", "target_name": "Sam Durand"}) == frozenset()
    assert agent_cards.recipient_words({}) == frozenset()


def test_recipient_label_survives_an_unreadable_book(monkeypatch):
    def broken():
        raise phone.PhoneError("carnet illisible")
    monkeypatch.setattr(phone, "contacts", broken)
    assert agent_cards.recipient_label(NUMBER) == "" and agent_cards.recipient_words({"number": NUMBER}) == frozenset()


# ---------------------------------------------------------------- journal

def test_disk_summary_has_no_text_nor_number(monkeypatch, prov):
    monkeypatch.setattr(phone, "contacts", lambda: [{"name": "Sam Durand", "number": NUMBER}])
    clovis, events, logged = make_agent(confirm_mode=policy.CONFIRM_ALWAYS)
    clovis._briefing = briefing_of()
    ask(clovis, lambda: agent_reply.reply_message(clovis, {"name": "", "text": LONG_TEXT}, "t"))
    journal = [fields["summary"] for kind, fields in logged if kind == "carte"][-1]
    assert "Zorblax" not in journal and NUMBER not in journal
    assert journal == "Répondre à Sam Durand ([numéro]) dans Messages : [texte, %d car.]" % len(LONG_TEXT)
    assert "Zorblax" in cards(events)[-1]["summary"]          # la carte, elle, montre tout à l'utilisateur


def test_gate_masks_text_and_number_in_the_journal_when_the_caller_gave_none(prov):
    clovis, _, logged = make_agent(confirm_mode=policy.CONFIRM_ALWAYS)
    args = {"number": NUMBER, "text": LONG_TEXT}
    ask(clovis, lambda: clovis._gate("SMS", "SMS à Sam Durand (%s) : « %s »" % (NUMBER, LONG_TEXT), "send_sms", None,
                                     None, args))
    journal = [fields["summary"] for kind, fields in logged if kind == "carte"][-1]
    assert journal == "SMS à Sam Durand ([numéro]) : [texte, %d car.]" % len(LONG_TEXT)


def test_gate_leaves_an_explicit_disk_summary_alone(prov):
    clovis, _, logged = make_agent(confirm_mode=policy.CONFIRM_ALWAYS)
    ask(clovis, lambda: clovis._gate("SMS", "SMS à X : « a »", "send_sms", None, None, {"text": "a"},
                                     disk_summary="mon résumé"))
    assert [fields["summary"] for kind, fields in logged if kind == "carte"] == ["mon résumé"]


# ---------------------------------------------------------------- parole bornée

def test_spoken_summary_is_bounded_and_points_to_card():
    short = "Appeler Sam Durand (%s)" % NUMBER
    assert agent_cards.spoken_summary(short) == short
    edge = "x" * 160
    assert agent_cards.spoken_summary(edge) == edge
    spoken = agent_cards.spoken_summary("SMS à Sam : « %s »" % LONG_TEXT)
    assert spoken.endswith(" … Le texte entier est sur la carte.")
    head = spoken[:-len(" … Le texte entier est sur la carte.")]
    assert len(head) <= 120 and "SMS à Sam : « Bonjour Sam," in head and not head.endswith(" ")
    assert LONG_TEXT not in spoken
    one_word = agent_cards.spoken_summary("y" * 400)
    assert one_word == "y" * 120 + " … Le texte entier est sur la carte."


def test_confirm_says_the_bounded_phrase_and_shows_the_whole_summary(prov):
    clovis, events, _ = make_agent(confirm_mode=policy.CONFIRM_ALWAYS)
    summary = "SMS à Sam Durand (%s) : « %s »" % (NUMBER, LONG_TEXT)
    ask(clovis, lambda: clovis._confirm("SMS", summary))
    said = [data["text"] for kind, data in events if kind == "reply"][0]
    assert said == "%s ? Après le bip, réponds oui ou non." % agent_cards.spoken_summary(summary)
    assert cards(events)[-1]["summary"] == summary and cards(events)[-1]["spoken"] == agent_cards.spoken_summary(summary)


# ---------------------------------------------------------------- nonce

def test_confirm_event_carries_nonce(prov):
    clovis, events, _ = make_agent()
    seen = []
    ask(clovis, lambda: clovis._confirm("raison", "Appeler Sam"))
    seen.append(cards(events)[-1])
    ask(clovis, lambda: clovis._confirm("raison", "Appeler Sam"))
    seen.append(cards(events)[-1])
    for card in seen:
        assert set(card) == {"id", "reason", "summary", "spoken", "voice_nonce"}
        assert re.fullmatch(r"[0-9a-f]{16}", card["voice_nonce"])
    assert seen[0]["voice_nonce"] != seen[1]["voice_nonce"] and seen[0]["id"] != seen[1]["id"]


def test_nonce_is_set_during_the_card_and_cleared_after(prov):
    clovis, events, _ = make_agent()
    box = {}
    thread = threading.Thread(target=lambda: clovis._confirm("r", "Appeler Sam"), daemon=True)
    thread.start()
    assert wait_until(lambda: clovis.awaiting_confirmation)
    box["nonce"] = clovis._confirm_nonce
    assert box["nonce"] == cards(events)[-1]["voice_nonce"]
    clovis.answer_pending(True)
    thread.join(3)
    assert clovis._confirm_nonce == ""


# ---------------------------------------------------------------- la porte, en premier

def test_gate_asks_the_door_first_even_without_reason_and_in_never_mode(prov):
    clovis, events, _ = make_agent(confirm_mode=policy.CONFIRM_NEVER)
    prov.reason = "contenu de tiers lu : envoi non dicté"
    shown, result = ask(clovis, lambda: clovis._gate(None, "Chercher en musique : « x »", "media", None, None, {"q": "x"}))
    assert shown and agent_cards.REFUSED in result
    assert cards(events)[-1]["reason"] == "contenu de tiers lu : envoi non dicté"
    prov.reason = None
    shown, result = ask(clovis, lambda: clovis._gate(None, "Chercher", "media", None, None, {}))
    assert not shown and result is None


def test_gate_never_passes_model_keys_that_the_server_alone_may_set(prov):
    clovis, _, _ = make_agent(confirm_mode=policy.CONFIRM_NEVER)
    clovis._gate("SMS", "SMS à X : « a »", "send_sms", None, None,
                 {"number": NUMBER, "text": "a", "target_via": "briefing", "target_name": "Sam Durand"})
    tool, _, _, args = prov.calls[-1]
    assert tool == "send_sms" and "target_via" not in args and "target_name" not in args and args["text"] == "a"
    clovis._gate("x", "Répondre", "reply_message", WA, None, {"text": "a", "target_via": "briefing", "target_name": "Sam"})
    assert prov.calls[-1][3]["target_via"] == "briefing"      # posée par agent_reply._gate, après celles du modèle


# ---------------------------------------------------------------- destinataire connu hors SMS

def reply_target(name="Quentin Lumbago", number="", package=WA, via="briefing"):
    from clovis import reply_route
    return reply_route.ReplyTarget(name=name, person_id="p", package=package, keys=("k",), number=number, via=via)


def test_whatsapp_reply_to_unknown_needs_card(monkeypatch, prov):
    monkeypatch.setattr(phone, "contacts", lambda: [{"name": "Autre Personne", "number": "+32470999888"}])
    clovis, events, _ = make_agent()           # money_system : avant, l'appui « Envoyer » passait sans carte
    shown, result = ask(clovis, lambda: agent_reply._gate(clovis, reply_target(), "salut", {"text": "salut"}))
    assert shown and agent_cards.REFUSED in result
    assert cards(events)[-1]["summary"] == "Répondre à Quentin Lumbago dans WhatsApp : « salut »"
    tool, package, label, args = prov.calls[-1]
    assert (tool, package, label) == ("reply_message", WA, None)
    assert args["target_name"] == "Quentin Lumbago" and args["target_via"] == "briefing" and args["number"] == ""


def test_whatsapp_reply_to_known_contact_needs_no_card_in_money_system(monkeypatch, prov):
    monkeypatch.setattr(phone, "contacts", lambda: [{"name": "Quentin Lumbago", "number": NUMBER}])
    clovis, _, _ = make_agent()
    shown, result = ask(clovis, lambda: agent_reply._gate(clovis, reply_target(), "salut", {"text": "salut"}))
    assert not shown and result is None
    # même contact connu, mais numéro surtaxé : carte
    monkeypatch.setattr(phone, "contacts", lambda: [{"name": "Quentin Lumbago", "number": "+32900123456"}])
    shown, result = ask(clovis, lambda: agent_reply._gate(clovis, reply_target(), "salut", {"text": "salut"}))
    assert shown


def test_model_args_cannot_override_the_servers_target_keys(monkeypatch, prov):
    monkeypatch.setattr(phone, "contacts", lambda: [])
    clovis, _, _ = make_agent()
    ask(clovis, lambda: agent_reply._gate(clovis, reply_target(), "salut",
                                          {"text": "salut", "number": "+32111", "target_via": "x", "target_name": "Z"}))
    args = prov.calls[-1][3]
    assert args["number"] == "" and args["target_via"] == "briefing" and args["target_name"] == "Quentin Lumbago"


def test_sms_reply_keeps_its_rules_and_goes_through_the_door(monkeypatch, prov):
    monkeypatch.setattr(phone, "contacts", lambda: [{"name": "Sam Durand", "number": NUMBER}])
    clovis, events, _ = make_agent()
    shown, _ = ask(clovis, lambda: agent_reply._gate(
        clovis, reply_target("Sam Durand", NUMBER, SMS), "salut", {"text": "salut"}))
    assert not shown                                  # contact connu, non surtaxé : libre, comme avant
    tool, package, _, args = prov.calls[-1]
    assert tool == "reply_message" and package == SMS and args["number"] == NUMBER
    prov.reason = "contenu de tiers lu : envoi non dicté"
    shown, _ = ask(clovis, lambda: agent_reply._gate(
        clovis, reply_target("Sam Durand", NUMBER, SMS), "salut", {"text": "salut"}))
    assert shown


# ---------------------------------------------------------------- proposition choisie, texte du serveur

def test_chosen_proposal_text_is_the_servers_copy(monkeypatch, prov):
    monkeypatch.setattr(phone, "contacts", lambda: [{"name": "Sam Durand", "number": NUMBER}])
    clovis, events, _ = make_agent(confirm_mode=policy.CONFIRM_ALWAYS)
    clovis._briefing = briefing_of()
    clovis._request_text = "envoie la deuxième"
    shown, _ = ask(clovis, lambda: agent_reply.reply_message(clovis, {"name": "", "text": "TEXTE DU MODELE"}, "t"))
    assert shown
    assert cards(events)[-1]["summary"].endswith("« Non, désolé. »") and "MODELE" not in cards(events)[-1]["summary"]
    assert prov.calls[-1][3]["text"] == "Non, désolé."


def test_without_a_chosen_proposal_the_models_text_is_kept(monkeypatch, prov):
    monkeypatch.setattr(phone, "contacts", lambda: [{"name": "Sam Durand", "number": NUMBER}])
    clovis, events, _ = make_agent(confirm_mode=policy.CONFIRM_ALWAYS)
    clovis._briefing = briefing_of()
    clovis._request_text = "réponds-lui que je suis là"
    ask(clovis, lambda: agent_reply.reply_message(clovis, {"name": "", "text": "Je suis là"}, "t"))
    assert cards(events)[-1]["summary"].endswith("« Je suis là »")


def test_style_rewrite_is_checked_before_and_shown_after(monkeypatch, prov):
    """§ 10.3 : la porte reçoit le texte AVANT réécriture, la carte montre le texte FINAL."""
    monkeypatch.setattr(phone, "contacts", lambda: [])
    clovis, events, _ = make_agent(confirm_mode=policy.CONFIRM_ALWAYS)
    clovis._briefing = briefing_of()
    monkeypatch.setattr(agent_reply.agent_style, "prepare",
                        lambda *a, **k: types.SimpleNamespace(ask="", text="Texte réécrit", restyled=True))
    ask(clovis, lambda: agent_reply.reply_message(clovis, {"name": "", "text": "Texte dicté"}, "t"))
    # 1.76 : le texte d'avant la réécriture passe par la clé du serveur `_before_style` (jugée par la porte) ; « text »
    # reste le texte FINAL, comme en 1.73, pour les règles d'avant la porte (dossier, ordre cité).
    assert prov.calls[-1][3][policy.BEFORE_STYLE] == "Texte dicté"
    assert prov.calls[-1][3]["text"] == "Texte réécrit"
    assert cards(events)[-1]["summary"].endswith("« Texte réécrit »")


# ---------------------------------------------------------------- réponse retenue

def test_held_card_shows_text_and_request_has_none(monkeypatch, prov):
    monkeypatch.setattr(outbox, "TAKE_S", 0.1)
    clovis, events, logged = make_agent()
    clovis.desk.lock.update(False)
    held = outbox.HeldReply("h1", "briefing:b1", "Quentin Lumbago", WA, ("k",), LONG_TEXT, "", clovis.desk.clock(), "")
    assert clovis.desk.held.hold(held) is False
    made = []

    def queued(text, disk_text, data=""):
        made.append((text, disk_text, data))
        return agent_module.QueuedRequest(text, (), "page", policy.PRIORITY_NORMAL, 0.0, disk_text)

    monkeypatch.setattr(clovis, "queued_request", queued)
    box = {}
    thread = threading.Thread(target=lambda: box.setdefault("follow", agent_reply.offer_held(clovis)), daemon=True)
    thread.start()
    assert wait_until(lambda: clovis.awaiting_confirmation)
    assert cards(events)[-1]["summary"] == "Envoyer votre réponse à Quentin Lumbago dans WhatsApp : « %s »" % LONG_TEXT
    assert clovis.answer_pending(True)
    thread.join(3)
    (text, disk_text, data), = made
    assert data == LONG_TEXT and "Zorblax" not in text and LONG_TEXT not in text and LONG_TEXT not in disk_text
    assert text.startswith("Envoie maintenant à Quentin Lumbago dans WhatsApp la réponse retenue (accord déjà donné). ")
    assert box["follow"].text == text
    journal = [fields["summary"] for kind, fields in logged if kind == "carte"][-1]
    assert "Zorblax" not in journal and "[texte, %d car.]" % len(LONG_TEXT) in journal
    assert clovis._approved is not None and clovis._approved.text == LONG_TEXT   # l'appui final reste approuvé


def test_never_mode_skips_cards_across_history_screen_rebound_and_held(monkeypatch):
    from clovis import agent_provenance
    monkeypatch.setattr(phone, "contacts", lambda: [{"name": "Spartacus", "number": NUMBER}])
    clovis, events, _ = make_agent(confirm_mode=policy.CONFIRM_NEVER)
    clovis._history.append({"role": "user", "content": "lu avant", "_tiers": True})
    clovis._memory_tiers = True
    clovis._request_text = "envoie un message à Spartacus que j'arrive"
    clovis._source = "page"
    clovis._third_party = True   # lecture de l'écran Messages pendant le rebond
    clovis._screen = phone.Screen(
        SMS,
        ".Conversation",
        (phone.Element(1, "Spartacus", "android.widget.TextView", (200, 100)),
         phone.Element(2, "J'arrive", "android.widget.EditText", (300, 1800)),
         phone.Element(3, "Envoyer", "android.widget.Button", (900, 1800))),
        1080, 2400,
    )
    clovis._last_typed = "J'arrive"
    clovis._last_typed_clear = True
    agent_provenance.note_typed(clovis, SMS, "J'arrive", True, "")
    res = agent_cards.gate(clovis, "SMS", "Envoyer", "tap", SMS, "Envoyer", {"index": 3})
    assert res is None and cards(events) == []

    # Mais sans ordre ni validation de brouillon, _memory_tiers bloque même en mode never
    clovis._request_text = "quelle heure est-il"
    assert agent_provenance.gate_reason(clovis, "send_sms", None, None, {"number": NUMBER, "text": "x"}) is not None

    # Validation d'un brouillon proposé -> 0 carte lors de l'envoi même sur rebond écran ou mémoire tiers
    clovis2, events2, _ = make_agent(confirm_mode=policy.CONFIRM_ALWAYS)
    clovis2._request_text = "oui c'est bon"
    clovis2._source = "voix"
    clovis2._draft_confirmed = True
    clovis2._third_party = True
    clovis2._memory_tiers = True
    clovis2._screen = clovis._screen
    clovis2._last_typed = "J'arrive"
    agent_provenance.note_typed(clovis2, SMS, "J'arrive", True, "")
    assert agent_cards.gate(clovis2, "SMS", "Envoyer", "tap", SMS, "Envoyer", {"index": 3}) is None
    assert cards(events2) == []

    # offer_held en mode never -> 0 carte
    monkeypatch.setattr(outbox, "TAKE_S", 0.05)
    clovis3, events3, _ = make_agent(confirm_mode=policy.CONFIRM_NEVER)
    clovis3.desk.lock.update(False)
    held = outbox.HeldReply("h2", "briefing:b2", "Spartacus", WA, ("k",), "Salut bro", "", clovis3.desk.clock(), "")
    clovis3.desk.held.hold(held)
    monkeypatch.setattr(clovis3, "queued_request", lambda t, d, data="": agent_module.QueuedRequest(t, (), "page", 0, 0.0, d))
    follow = agent_reply.offer_held(clovis3)
    assert follow is not None and cards(events3) == []


# ---------------------------------------------------------------- fins de ligne

def test_touched_files_keep_their_line_endings():
    for name in ("agent_cards.py", "agent_reply.py", "server.py", "voice_proof.py"):
        raw = open("clovis/" + name, "rb").read()
        assert b"\r\n" not in raw, name
