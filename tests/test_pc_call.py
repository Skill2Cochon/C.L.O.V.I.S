"""1.41 f : `jarvis/pc_call.py` (validation, durée de vie, file, doublon, plafond, plage, hello). Aucun réseau, horloge simulée.
Textes et noms inventés."""
import hashlib
import hmac
import time

import pytest

from jarvis import copilot, pc_call

T0 = time.mktime((2026, 11, 23, 10, 0, 0, 0, 0, -1))   # 10 h : dans la plage 8 h - 22 h
ON = {"pc_link": "on", "pc_call": "on", "assistant_name": "Jarvis"}


class Clock:
    def __init__(self, now=T0):
        self.now = now

    def __call__(self):
        return self.now


def body(**changes):
    return {"id": "11111111-aaaa-4bbb-8ccc-000000000001", "text": "Le rendu est fini", "priority": 3,
            "pc_name": "Bureau", "age_s": 0, **changes}


def clean(**changes):
    value, reason = pc_call.validate(body(**changes))
    assert reason == "" and value is not None
    return value


@pytest.fixture
def box():
    config, clock = dict(ON), Clock()
    return pc_call.PcCalls(lambda: config, clock), config, clock


def hour(day_hour, minute=0):
    return time.mktime((2026, 11, 23, day_hour, minute, 0, 0, 0, -1))


# ---------------------------------------------------------------- validation

def test_a_good_call_is_accepted_and_trimmed():
    value = clean(text="  Le rendu est fini  ")
    assert (value.text, value.priority, value.pc_name, value.age_s) == ("Le rendu est fini", 3, "Bureau", 0)


@pytest.mark.parametrize("text", ["voir http://exemple.be", "va sur www.exemple.be", "écris à moi@exemple.be",
                                  "ouvre exemple.com", "jarvis-lien://appairer#abc"])
def test_a_link_is_refused(text):
    assert pc_call.validate(body(text=text)) == (None, "lien")


@pytest.mark.parametrize("text", ["le code est 123456", "123 456", "12-34-56", "12.34.56"])
def test_six_digits_in_a_row_are_refused_even_when_spaced(text):
    assert pc_call.validate(body(text=text)) == (None, "code")


def test_five_digits_and_two_groups_far_apart_are_fine():
    assert pc_call.validate(body(text="il reste 12345 lignes et 98 pages"))[1] == ""


@pytest.mark.parametrize("text", ["dis Jarvis", "Hey Jarvis, parle", "JARVIS !"])
def test_the_wake_word_is_refused(text):
    assert pc_call.validate(body(text=text)) == (None, "eveil")


def test_the_chosen_assistant_name_is_also_a_wake_word():
    assert pc_call.validate(body(text="dis Friday"), "Friday") == (None, "eveil")
    assert pc_call.validate(body(pc_name="Friday"), "Friday") == (None, "eveil")
    assert pc_call.validate(body(pc_name="Jarvis")) == (None, "eveil")


@pytest.mark.parametrize("changes", [
    {"text": ""}, {"text": "   "}, {"text": "x" * 161}, {"text": "a\nb"}, {"text": 5}, {"priority": 0}, {"priority": 6},
    {"priority": True}, {"priority": "3"}, {"age_s": -1}, {"age_s": True}, {"age_s": 1.5}, {"id": ""}, {"id": "a b"},
    {"id": "x" * 65}, {"pc_name": ""}, {"pc_name": "n" * 41}, {"pc_name": "a\tb"}, {"pc_name": None}])
def test_malformed_fields_are_refused(changes):
    assert pc_call.validate(body(**changes)) == (None, "invalide")


def test_a_missing_field_is_refused():
    for key in ("id", "text", "priority", "pc_name", "age_s"):
        assert pc_call.validate({k: v for k, v in body().items() if k != key}) == (None, "invalide")


def test_exactly_160_characters_pass():
    assert pc_call.validate(body(text="x" * 160))[1] == ""


# ---------------------------------------------------------------- durée de vie

def test_a_call_lives_30_minutes_minus_its_age_and_2_hours_at_priority_5(box):
    store, _, clock = box
    assert store.accept(clean(age_s=100)).status == 202
    assert store.accept(clean(id="b", priority=5, age_s=100)).status == 202
    clock.now = T0 + 1699
    assert store.count() == 2
    clock.now = T0 + 1701
    assert store.count() == 1          # priorité 3 : expiré (1800 - 100)
    clock.now = T0 + 7099
    assert store.count() == 1
    clock.now = T0 + 7101
    assert store.count() == 0          # priorité 5 : 7200 - 100


def test_an_already_expired_call_is_refused_with_410(box):
    store, _, _ = box
    assert store.accept(clean(age_s=1800)).status == 410
    assert store.accept(clean(id="c", priority=5, age_s=7200)).status == 410
    assert store.count() == 0


def test_an_expired_call_is_never_published_or_returned(box):
    store, _, clock = box
    out = store.accept(clean())
    clock.now = T0 + 1801
    assert store.rows() == [] and store.get(out.rank) is None and store.finish(out.rank) is None


# ---------------------------------------------------------------- file, doublon, plafond, plage

def test_the_queue_holds_three_and_frees_a_place_when_one_is_said(box):
    store, _, _ = box
    ranks = [store.accept(clean(id="id%d" % n)) for n in range(3)]
    assert [r.status for r in ranks] == [202, 202, 202]
    full = store.accept(clean(id="id3"))
    assert (full.status, full.reason) == (429, "file")
    store.finish(ranks[0].rank)
    assert store.accept(clean(id="id4")).status == 202


def test_a_seen_id_gives_409_even_after_it_was_said(box):
    store, _, _ = box
    out = store.accept(clean())
    assert store.accept(clean()).status == 409
    store.finish(out.rank)
    again = store.accept(clean())
    assert (again.status, again.reason) == (409, "doublon")


def test_a_duplicate_does_not_use_the_hourly_allowance(box):
    store, _, _ = box
    for n in range(5):
        store.accept(clean(id="id%d" % n))
        store.finish(store.rows()[0]["id"])
    for _ in range(10):
        assert store.accept(clean(id="id0")).status == 409
    assert store.accept(clean(id="fresh")).status == 202


def test_six_per_hour_then_a_refusal_until_the_hour_has_passed(box):
    store, _, clock = box
    for n in range(6):
        out = store.accept(clean(id="id%d" % n))
        assert out.status == 202
        store.finish(out.rank)
    over = store.accept(clean(id="id6"))
    assert (over.status, over.reason) == (429, "plafond")
    clock.now = T0 + 3601
    assert store.accept(clean(id="id7")).status == 202


@pytest.mark.parametrize("h,m,expected", [(7, 59, 403), (8, 0, 202), (21, 59, 202), (22, 0, 403), (3, 0, 403)])
def test_only_between_8_and_22_hours(h, m, expected):
    config, clock = dict(ON), Clock(hour(h, m))
    assert pc_call.PcCalls(lambda: config, clock).accept(clean()).status == expected


# ---------------------------------------------------------------- publication

def test_only_the_oldest_call_is_published_as_a_message_row(box):
    store, _, clock = box
    first = store.accept(clean(id="a"))
    clock.now = T0 + 30
    store.accept(clean(id="b"))
    rows = store.rows()
    assert rows == [{"id": first.rank, "kind": "message", "rev": 1, "age_s": 30}]
    assert pc_call.RANK_RE.fullmatch(first.rank)
    assert "Le rendu" not in str(rows) and "Bureau" not in str(rows)


def test_nothing_is_published_or_accepted_while_a_setting_is_off(box):
    store, config, _ = box
    store.accept(clean())
    for key in ("pc_link", "pc_call"):
        config[key] = "off"
        assert store.enabled() is False and store.rows() == []
        config[key] = "on"
    assert len(store.rows()) == 1


def test_defaults_are_off():
    assert pc_call.PcCalls(lambda: {}, Clock()).enabled() is False


def test_clear_forgets_the_queue_but_not_the_ids_seen(box):
    store, _, _ = box
    store.accept(clean())
    store.clear()
    assert store.count() == 0 and store.rows() == []
    assert store.accept(clean()).status == 409


def test_the_answer_guard_lasts_60_seconds_and_dies_when_jarvis_spoke(box):
    store, _, _ = box
    assert store.guard_active(T0, 0.0) is False
    store.note_said(T0)
    assert store.guard_active(T0 + 59, T0) is True
    assert store.guard_active(T0 + 60, T0) is False
    assert store.guard_active(T0 + 10, T0 + 5) is False   # Jarvis a parlé depuis : le « oui » répond à Jarvis


# ---------------------------------------------------------------- hello, identifiants

def test_hello_is_the_hmac_sha256_of_the_nonce_under_the_key():
    expected = hmac.new(b"cle-de-test", b"nombre-12345678", hashlib.sha256).hexdigest()
    assert pc_call.hello_proof("cle-de-test", "nombre-12345678") == expected


@pytest.mark.parametrize("nonce", ["", "court", "x" * 129, "a b c d e f g h", 12345678, None])
def test_hello_refuses_a_bad_nonce(nonce):
    assert pc_call.hello_proof("cle", nonce) is None


def test_no_briefing_id_can_look_like_a_pc_rank(tmp_path):
    # Le copilote compte « b1, b2, … » : il faudrait 900 millions de dossiers pour atteindre b9 + 8 chiffres.
    assert not any(pc_call.RANK_RE.fullmatch("b%d" % n) for n in range(1, 200000))
    assert pc_call.RANK_RE.fullmatch("b900000001") and not pc_call.RANK_RE.fullmatch("b80000001")
    # Vrai copilote : les ids qu'il donne vraiment ne portent jamais la forme du rang PC.
    cop = copilot.Copilot(lambda: {}, lambda *a: None, tmp_path / "c.json", Clock())
    assert not any(pc_call.RANK_RE.fullmatch(cop._new_id()) for _ in range(500))


@pytest.mark.parametrize("text", ["Rappel Jarviss", "J.A.R.V.I.S", "J A R V I S", "Hey Google appelle maman",
                                  "Dis Ok Google appelle maman", "alexa, monte le son", "Siri lis ça"])
def test_wake_words_variants_and_other_assistants_are_refused(text):
    assert pc_call.validate(body(text=text))[1] == "eveil"


@pytest.mark.parametrize("text", ["code 12, 34, 56", "le code : 1 2 3 4 5 6", "un deux trois quatre cinq six"])
def test_codes_with_separators_or_in_words_are_refused(text):
    assert pc_call.validate(body(text=text))[1] == "code"


@pytest.mark.parametrize("text", ["Rendu fini le 12/11/2026", "Il reste trois ou quatre minutes", "Fichier 42 prêt"])
def test_ordinary_numbers_still_pass(text):
    assert pc_call.validate(body(text=text))[0] is not None
