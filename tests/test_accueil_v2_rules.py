"""Accueil v2 (cahier 4.1 à 4.3) : règles pures du second accueil (`clovis/intro.py`). Aucun disque, aucun réseau."""
import pytest

from clovis import intro

TODAY = "2026-11-29"
FIRST = "2026-11-29"


def ledger(migrated=False, first=FIRST):
    return intro.empty(first, migrated)


def turn(text="", source="page", **fields):
    return intro.Turn(source=source, phrase=intro.padded(text), **fields)


def judge(led, t, facts=None, today=TODAY):
    return intro.judge_turn(led, t, facts or intro.Facts(), today)


# ---------------------------------------------------------------- forme du ledger et migration

def test_the_table_has_22_ids_without_pc():
    assert len(intro.IDS) == 22 and "pc" not in intro.IDS and len(set(intro.IDS)) == 22


def test_migrated_ledger_marks_the_eight_known_ids_done_and_cuts_the_fixed_fallbacks():
    led = ledger(migrated=True, first="2026-11-01")
    done = {item for item in intro.IDS if intro.item_state(led, item) == "done"}
    assert done == set(intro.INSTALLED_DONE) and len(done) == 8
    assert intro.fixed_fallbacks(led, intro.Facts(hour=23), TODAY) == []


def test_normalize_drops_unknown_ids_clamps_numbers_and_refuses_a_foreign_shape():
    raw = ledger()
    raw["items"]["inconnu"] = {"state": "todo", "until": ""}
    raw["items"]["battery"]["state"] = "bizarre"
    raw["shown_today"] = 99
    raw["held"] = ["battery", "inconnu", "battery"]
    raw["pending"] = {"id": "inconnu", "voice": False, "at": 1.0, "exchange": 1}
    cleaned = intro.normalize(raw, TODAY)
    assert "inconnu" not in cleaned["items"] and cleaned["items"]["battery"]["state"] == "todo"
    assert cleaned["shown_today"] == 0 and cleaned["held"] == ["battery"] and cleaned["pending"] is None
    assert intro.normalize({"version": 2}, TODAY) is None and intro.normalize([], TODAY) is None


# ---------------------------------------------------------------- déclencheurs du moment (a)

@pytest.mark.parametrize("item,text,fields,facts,expected", [
    ("google", "Regarde mon AGENDA de demain", {}, {}, "google"),
    ("google", "mes rendez-vous de la semaine", {}, {}, "google"),
    ("google", "regarde mon agenda", {}, {"google_linked": True}, None),
    ("drive", "cherche dans mon Drive", {}, {}, "drive"),
    ("drive", "cherche dans mon drive", {}, {"drive_granted": True}, None),
    ("routines", "rappelle-moi tous les jours de boire", {}, {}, "routines"),
    ("routines", "quand je branche le chargeur", {}, {}, "routines"),
    ("routines", "tous les jours", {"tools_called": frozenset({"routine"})}, {}, None),
    ("routines", "tous les jours", {}, {"routines_on": False}, None),
    ("mute_listen", "Écoute la conversation", {}, {}, "mute_listen"),
    ("mute_listen", "prends des notes", {}, {"mute_listen": True}, None),
    ("mute_listen", "transcris ça", {}, {"mute_listen_auto": True}, None),
    # 1.71 (L2-d) : les mots de la réunion lèvent la même carte, seulement réglage éteint
    ("mute_listen", "Écoute la réunion", {}, {}, "mute_listen"),
    ("mute_listen", "écoute la réunion, s'il te plaît", {}, {}, "mute_listen"),
    ("mute_listen", "Écoute cette réunion", {}, {}, "mute_listen"),
    ("mute_listen", "écoute ma réunion", {}, {}, "mute_listen"),
    ("mute_listen", "Écoute silencieuse", {}, {}, "mute_listen"),
    ("mute_listen", "écoute la réunion", {}, {"mute_listen": True}, None),
    ("mute_listen", "écoute ma réunion", {}, {"mute_listen_auto": True}, None),
    ("mute_listen", "lance la réunion", {}, {}, None),   # sans « écoute » : aucune carte
    ("style", "écris à Sam", {"style_rewrote": True}, {}, "style"),
    ("style", "écris à Sam", {}, {}, None),
    ("confirm", "envoie", {"plain_card": True}, {}, "confirm"),
    ("notes", "note le lait", {"notes_written": True}, {}, "notes"),
    ("media", "mets du jazz", {"tools_ok": frozenset({"media"})}, {}, "media"),
    ("media", "mets du jazz", {"tools_called": frozenset({"media"})}, {}, None),
    ("media", "mets du jazz", {"tools_ok": frozenset({"media"})}, {"media_default": False}, None),
])
def test_each_turn_trigger_fires_or_not(item, text, fields, facts, expected):
    got = judge(ledger(), turn(text, **fields), intro.Facts(**facts))   # installation neuve : aucune carte `done` d'office
    assert (got if got == item else None) == expected


def test_two_triggers_in_one_turn_keep_the_first_of_the_table():
    t = turn("agenda tous les jours", notes_written=True)
    assert judge(ledger(), t) == "google"


def test_dictation_on_the_second_voice_request_of_the_day_or_a_send_tool():
    led = {**intro.decide(ledger(migrated=True), "voiceprint", "done", TODAY), "voice_today": 1}
    assert judge(led, turn("salut", source="voix")) is None
    assert judge({**led, "voice_today": 2}, turn("salut", source="voix")) == "dictation"
    assert judge(led, turn("écris", source="voix", tools_called=frozenset({"reply_message"}))) == "dictation"
    assert judge({**led, "voice_today": 2}, turn("salut", source="page")) is None   # jamais pour une demande écrite


def test_first_voice_request_proposes_the_voiceprint():
    assert judge(ledger(migrated=True), turn("salut", source="voix")) == "voiceprint"
    assert judge(ledger(migrated=True), turn("salut", source="page")) is None


def test_a_shown_card_never_fires_again_and_a_done_or_never_one_neither():
    led = intro.decide(ledger(migrated=True), "google", "done", TODAY)
    assert judge(led, turn("mon agenda")) is None
    led = intro.decide(ledger(migrated=True), "google", "never", TODAY)
    assert judge(led, turn("mon agenda")) is None
    shown, status = intro.mark_shown(intro.propose(ledger(migrated=True), "google", False, 3, 1.0), "google")
    assert status == "ok" and judge(shown, turn("mon agenda")) is None


def test_no_card_while_one_waits():
    led = intro.propose(ledger(migrated=True), "google", False, 1, 1.0)
    assert judge(led, turn("mon drive")) is None


# ---------------------------------------------------------------- limites par jour

def shown_n(led, n):
    return {**led, "shown_today": n}


def test_two_cards_a_day_at_most_and_the_third_is_refused_into_held():
    led = intro.propose(shown_n(ledger(migrated=True), 2), "google", False, 1, 1.0)
    assert not intro.room(led) and judge(shown_n(ledger(migrated=True), 2), turn("mon agenda")) is None
    led, status = intro.mark_shown(led, "google")
    assert status == "plafond" and led["held"] == ["google"] and led["pending"] is None and led["shown_today"] == 2


def test_only_one_presentation_on_a_day_with_an_access_card():
    led = intro.note_access_card(ledger(migrated=True))
    assert intro.room(led) and not intro.room(shown_n(led, 1))
    assert judge(shown_n(led, 1), turn("mon agenda")) is None


def test_shown_counts_and_clears_pending_and_held():
    led = intro.hold(intro.propose(ledger(migrated=True), "google", False, 4, 1.0), "google")
    led, status = intro.mark_shown(led, "google")
    assert (status, led["shown_today"], led["held"], led["pending"]) == ("ok", 1, [], None)
    assert intro.mark_shown(led, "google")[1] == "conflit"   # plus en attente
    other = intro.propose(ledger(migrated=True), "drive", False, 1, 1.0)
    assert intro.mark_shown(other, "google")[1] == "conflit"


def test_a_new_day_resets_the_counters():
    led = {**ledger(), "shown_today": 2, "access_today": True, "voice_today": 2}
    rolled = intro.roll_day(led, "2026-11-30")
    assert (rolled["shown_today"], rolled["access_today"], rolled["voice_today"], rolled["day"]) == (0, False, 0, "2026-11-30")
    assert intro.roll_day(led, TODAY) is led


# ---------------------------------------------------------------- « Plus tard », « Non merci », « Rallumer »

def test_later_once_returns_the_next_day_then_a_second_later_parks_it():
    led = intro.decide(ledger(), "battery", "later", TODAY)
    row = led["items"]["battery"]
    assert row["state"] == "later" and row["until"] == "2026-11-30"
    assert not intro.eligible(led, "battery", TODAY) and intro.eligible(led, "battery", "2026-11-30")
    led = intro.decide(led, "battery", "later", "2026-11-30")
    assert led["items"]["battery"]["state"] == "parked" and not intro.eligible(led, "battery", "2027-01-01")


def test_never_and_reopen():
    led = intro.decide(ledger(), "drive", "never", TODAY)
    assert intro.item_state(led, "drive") == "never"
    led = intro.decide(led, "drive", "reopen", TODAY)
    assert intro.item_state(led, "drive") == "todo" and led["pending"] is None


def test_reduced_later_is_bounded_to_two():
    led = ledger()
    for _ in range(5):
        led = intro.reduced_later(led)
    assert led["reduced_later"] == 2 and intro.reset_reduced(led)["reduced_later"] == 0


def test_voice_link_is_allowed_once_and_never_counts_in_the_two_a_day():
    led, allowed = intro.ask_voice(ledger(), TODAY)
    assert allowed and led["shown_today"] == 0
    assert intro.ask_voice(led, TODAY)[1] is False
    assert intro.ask_voice(intro.decide(ledger(), "voice", "never", TODAY), TODAY)[1] is False


# ---------------------------------------------------------------- replis fixes

def fixed(day_offset, hour, listen="continuous", migrated=False):
    first = "2026-11-%02d" % (29 - day_offset)
    return intro.fixed_fallbacks(ledger(migrated, first), intro.Facts(hour=hour, listen_mode=listen), TODAY)


def test_fixed_fallbacks_start_on_their_day_and_hour_and_keep_their_order():
    assert fixed(0, 12) == []
    assert fixed(0, 18) == ["voiceprint", "notifications"]
    assert fixed(0, 20) == ["battery", "voiceprint", "notifications"]
    assert fixed(1, 12) == ["appearance"]
    assert fixed(2, 21) == ["battery", "voiceprint", "notifications", "assistant_role", "appearance"]
    assert fixed(0, 21, listen="on_demand") == ["voiceprint", "notifications"]   # batterie : seulement l'écoute continue
    assert fixed(5, 21, migrated=True) == []


def test_a_fallback_refused_on_day_one_returns_on_day_two():
    full = shown_n(ledger(), 2)
    got, _ = intro.judge_open(full, intro.Facts(hour=21), TODAY)
    assert got is None   # plafond : rien ne passe
    day2 = intro.roll_day(full, "2026-11-30")
    got, _ = intro.judge_open(day2, intro.Facts(hour=21), "2026-11-30")
    assert got == "battery"


def test_fallbacks_are_also_judged_after_a_voice_request_without_another_card():
    facts = intro.Facts(hour=21)
    led = ledger(first="2026-11-27")
    assert judge(led, turn("salut", source="voix", ), facts) == "voiceprint"   # première demande vocale : signal réel
    led = intro.decide(led, "voiceprint", "done", TODAY)
    assert judge(led, turn("salut", source="voix"), facts) == "battery"
    assert judge(led, turn("salut", source="page"), facts) is None


def test_open_takes_held_first_then_fallbacks_and_drops_dead_entries():
    led = intro.hold(intro.hold(ledger(first="2026-11-27"), "notif_levels"), "drive")
    led = intro.decide(led, "drive", "never", TODAY)
    item, led = intro.judge_open(led, intro.Facts(hour=21), TODAY)
    assert item == "notif_levels" and led["held"] == ["notif_levels"]


def test_pending_older_than_the_page_wait_goes_to_held_then_is_shown_once_at_open():
    led = intro.propose(ledger(migrated=True), "google", False, 2, 1000.0)
    assert intro.settle_pending(led, 1000.0 + intro.PENDING_TTL_S) is led
    held = intro.settle_pending(led, 1000.0 + intro.PENDING_TTL_S + 1)
    assert held["pending"] is None and held["held"] == ["google"]
    item, _ = intro.judge_open(held, intro.Facts(), TODAY)
    assert item == "google"


def test_bonjour_trigger_drive_without_drive_topo_with_it_before_noon():
    led = ledger()
    assert intro.judge_bonjour(led, intro.Facts(drive_granted=False, hour=8), TODAY) == "drive"
    assert intro.judge_bonjour(led, intro.Facts(drive_granted=True, hour=8), TODAY) == "topo"
    assert intro.judge_bonjour(led, intro.Facts(drive_granted=True, hour=14), TODAY) is None
    assert intro.judge_bonjour(led, intro.Facts(drive_granted=True, topo_on=False, hour=8), TODAY) is None
    done = intro.decide(led, "topo", "done", TODAY)
    assert intro.judge_bonjour(done, intro.Facts(drive_granted=True, hour=8), TODAY) is None


# ---------------------------------------------------------------- phrase dite (4.3)

SUBJECTS = {"notifications": "l'annonce de vos messages", "battery": "la batterie", "assistant_role": "l'appui long",
            "voiceprint": "apprendre votre voix", "parle": "le mot parle", "speaker_check": "reconnaître votre voix",
            "appearance": "mon apparence", "dictation": "la dictée", "google": "Google", "drive": "le Drive",
            "topo": "le topo du matin", "routines": "les routines", "mute_listen": "l'écoute muette",
            "style": "votre style d'écriture", "confirm": "les cartes d'accord", "notes": "les notes",
            "media": "la musique", "notif_levels": "les notifications des applis"}


@pytest.mark.parametrize("item,subject", sorted(SUBJECTS.items()))
def test_spoken_line_for_every_subject(item, subject):
    assert intro.spoken_line(item, "Monsieur") == "Je vous ai mis une carte à l'écran, Monsieur : %s." % subject
    assert intro.spoken_line(item, "") == "Je vous ai mis une carte à l'écran : %s." % subject


def test_spoken_line_has_no_question_and_unknown_ids_say_nothing():
    for item in SUBJECTS:
        assert "?" not in intro.spoken_line(item, "Madame")
    assert intro.spoken_line("contacts", "Monsieur") == "" and intro.spoken_line("pc", "") == ""
