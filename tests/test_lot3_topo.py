"""Lot 3 (29/11/2026) : corrections serveur de l'audit du topo. Une erreur de Google se dit (API coupée, accès non
accordé, refus, jeton expiré), sans boucle d'essais ; un refus par fiche ; un dossier cherché de nouveau ; le premier
déverrouillage pendant une relève n'est pas perdu. Aucun réseau."""
from __future__ import annotations

import json
import logging
import time

import pytest

from jarvis import topo, topo_rules
from jarvis.google_auth import GoogleError
from tests.test_topo_store import DAY, FACTS, MP3, World, at

BAD = lambda n: {"sha256": str(n) * 64}   # fiche dont l'empreinte ne correspond pas au MP3 : refusée à la réception


@pytest.fixture
def w(tmp_path):
    world = World(tmp_path)
    world.said = []
    world.desk.say_fixed = lambda text, spoken: world.said.append(spoken) or True
    return world


def failing(world, code):
    world.drive.publish()
    world.drive.fail["list"] = GoogleError(code)
    world.fetch()
    return world.result()


# ---------------------------------------------------------------- 403 et jeton : la raison se dit
@pytest.mark.parametrize("code", ["api_coupee", "http_403", "revoked", "bad_client"])
def test_a_drive_failure_is_told_in_a_fixed_sentence_by_the_three_voice_paths(w, code):
    assert failing(w, code) == "erreur " + code
    phrase = topo.FAILURE_PHRASES[code]
    assert w.desk.routine_topo(None)[0] == phrase
    assert w.desk.voice("mon topo") is True and w.said[-1] == phrase
    assert w.desk.voice("bonjour") is True and w.said[-1].endswith(phrase) and topo.NOT_READY not in w.said[-1]


def test_the_phrases_tell_the_three_403_apart_and_never_hold_a_code():
    api, refused, expired = (topo.FAILURE_PHRASES[k] for k in ("api_coupee", "http_403", "revoked"))
    assert len({api, refused, expired}) == 3
    assert "pas activée" in api and "refusé" in refused and "Reconnectez Google" in expired
    assert not any("http_" in text or "403" in text for text in topo.FAILURE_PHRASES.values())


def test_the_scope_missing_stays_the_access_not_granted_sentence(tmp_path):
    from tests.test_topo_store import RevokableHub
    world = World(tmp_path, hub=RevokableHub())
    world.said = []
    world.desk.say_fixed = lambda text, spoken: world.said.append(spoken) or True
    failing(world, "drive_scope")
    assert world.desk.voice("mon topo") is True and world.said[-1] == topo.NO_DRIVE


def test_an_error_outside_the_list_never_replaces_the_not_ready_sentence(w):
    assert failing(w, "network") == "erreur network"
    assert w.desk.routine_topo(None)[0] == topo.NOT_READY


def test_a_working_fetch_forgets_the_failure(w):
    failing(w, "api_coupee")
    w.drive.fail.clear()
    w.mono.t += 4000
    w.fetch()
    assert w.result() == "nouveau" and w.desk._failure is None


def test_the_journal_holds_the_code_and_no_content(w, caplog):
    caplog.set_level(logging.INFO)
    failing(w, "api_coupee")
    text = " ".join(r.getMessage() for r in caplog.records)
    assert "topo : relève (cause minuteur) : erreur api_coupee" in text


# ---------------------------------------------------------------- pas de boucle serrée sur une erreur durable
@pytest.mark.parametrize("code,wait", [("api_coupee", 3600), ("revoked", 3600), ("http_403", 1800), ("quota", 900)])
def test_a_durable_error_is_not_retried_in_a_tight_loop(w, code, wait):
    failing(w, code)
    calls = len(w.drive.calls)
    for cause in ("minuteur", "ecran"):
        assert w.desk.fetch(cause) == (200, {"started": False, "reason": "erreur_durable"})
    w.mono.t += wait - 1
    assert w.desk.fetch("minuteur")[0] == 200 and len(w.drive.calls) == calls
    w.mono.t += 2
    assert w.desk.fetch("minuteur", wait=True)[0] == 202 and len(w.drive.calls) > calls


def test_a_spoken_request_may_retry_after_a_minute_not_before(w):
    failing(w, "api_coupee")
    calls = len(w.drive.calls)
    w.mono.t += 30
    assert w.desk.fetch("demande")[1].get("reason") == "erreur_durable" and len(w.drive.calls) == calls
    w.mono.t += 31
    assert w.desk.fetch("demande", wait=True)[0] == 202 and len(w.drive.calls) > calls


def test_a_durable_error_of_yesterday_does_not_block_today(w):
    failing(w, "api_coupee")
    w.clock.set(8, 0, day=29)
    w.drive.publish(date="2026-11-29", made="2026-11-29T06:30:00+01:00")
    w.drive.fail.clear()
    assert w.desk.fetch("minuteur", wait=True)[0] == 202 and w.result() == "nouveau"


# ---------------------------------------------------------------- M6 : un refus par fiche, la journée n'est plus perdue
def test_the_same_refused_card_counts_once_and_a_fixed_card_is_still_received(w):
    w.drive.publish(card=BAD(0))
    for _ in range(5):
        w.mono.t += 1
        w.fetch("minuteur")
    assert w.result() == "refuse" and w.desk._day(DAY)["refusals"] == 1
    w.drive.publish()   # le PC redépose une fiche juste
    assert w.desk.fetch("minuteur", wait=True)[0] == 202 and w.result() == "nouveau"


def test_three_different_refused_cards_stop_the_timer_but_a_request_goes_through(w):
    for n in (1, 2, 3):
        w.drive.publish(card=BAD(n))
        w.fetch("minuteur")
    assert w.desk._day(DAY)["refusals"] == 3
    assert w.desk.fetch("minuteur") == (200, {"started": False, "reason": "abime"})
    w.drive.publish()
    assert w.desk.fetch("demande", wait=True)[0] == 202 and w.result() == "nouveau"


def test_a_spoiled_topo_is_said(w):
    for n in (1, 2, 3):
        w.drive.publish(card=BAD(n))
        w.fetch("minuteur")
    assert w.desk.routine_topo(None)[0] == topo.SPOILED
    w.desk.voice("mon topo")   # 29/11 : une seule demande : relève de nouveau (la fiche peut avoir été redéposée), puis l'issue
    assert w.said[-1] == topo.SEARCHING
    deadline = time.time() + 5
    while w.desk._running and time.time() < deadline:
        time.sleep(0.01)
    assert [d["text"] for k, d in w.bus.events if k == "reply"][-1] == topo.DAMAGED


def test_a_fiche_with_a_utf8_bom_is_read():
    card = {"date": DAY, "fabriqué_à": "2026-11-28T06:30:00+01:00", "sha256": "a" * 64, "octets": 150000, "durée_s": 600}
    raw = json.dumps(card, ensure_ascii=False).encode("utf-8")
    assert isinstance(topo_rules.parse_card(b"\xef\xbb\xbf" + raw, DAY), topo_rules.Card)
    assert topo_rules.parse_card(b"\xef\xbb\xbf\xef\xbb\xbf" + raw, DAY) == "champs"   # un seul BOM est toléré


# ---------------------------------------------------------------- M3 : le dossier est cherché de nouveau
def test_a_folder_created_later_is_found_after_ten_minutes(w):
    w.drive.publish()
    w.drive.folder = None
    w.fetch()
    assert w.result() == "absent"
    w.drive.folder = "FOLDER"
    w.mono.t += 599
    w.fetch()
    assert w.result() == "absent"
    w.mono.t += 2
    w.fetch()
    assert w.result() == "nouveau"


def test_a_spoken_request_searches_the_folder_again_after_a_minute(w):
    w.drive.publish()
    w.drive.folder = None
    w.fetch("demande")
    w.drive.folder = "FOLDER"
    w.mono.t += 61
    w.fetch("demande")
    assert w.result() == "nouveau"


# ---------------------------------------------------------------- M1 : le premier déverrouillage n'est pas perdu
def test_an_unlock_during_a_running_fetch_opens_the_90_seconds_when_the_topo_arrives(w):
    w.drive.publish()
    w.mono.t = 500.0
    w.desk._running, w.desk._cause = True, "minuteur"
    assert w.desk.fetch("ecran")[0] == 409
    assert w.desk._unlock_at is None   # rien n'est ouvert tant que rien n'est reçu
    w.mono.t = 520.0
    w.desk._execute("minuteur")        # la relève en cours aboutit 20 s après le déverrouillage
    assert w.result() == "nouveau"
    assert w.desk.decide("releve", FACTS, at(8))["decision"] == "play"


def test_an_unlock_seen_long_before_the_reception_opens_nothing(w):
    w.drive.publish()
    w.mono.t = 500.0
    w.desk._running, w.desk._cause = True, "minuteur"
    w.desk.fetch("ecran")
    w.mono.t = 700.0
    w.desk._execute("minuteur")
    assert w.desk.decide("releve", FACTS, at(8))["reason"] == "hors_delai"
