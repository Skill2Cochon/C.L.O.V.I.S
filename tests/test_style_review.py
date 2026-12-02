"""1.35 : défauts de la relecture adverse (un test par défaut). Textes, numéros et noms inventés, faux modèle."""
import json

import pytest

from clovis import agent_style, notes, phone, style, style_harvest, style_restyle, style_store
from tests.test_style import SLANG, Clock, T0, batch_of, make_store
from tests.test_style_harvest import BOOK, NUMBER, row, serve_rows
from tests.test_style_reply import FINAL, ORIGINAL, build, reply, sms_briefing
from tests.test_style_reply import FakeApp, FakeLLM, WA, tool_call  # noqa: F401
from tests.test_style_tool import make, quentin_key, say, style_call

DAY = 24 * 3600.0


# ---------------------------------------------------------------- SMS de Clovis : jamais repris comme exemple

@pytest.mark.parametrize("days", [8, 40])
def test_a_clovis_sms_is_never_harvested_later(tmp_path, monkeypatch, days):
    store, clock = make_store(tmp_path)
    body = "Bonjour, je serai en retard de dix minutes"
    store.mark_own(style.fingerprint("", body))
    serve_rows(monkeypatch, [row(body=body)])
    assert style_harvest.harvest_once(store, lambda: BOOK, clock)[1] == 0
    clock.now = T0 + days * DAY
    assert style_harvest.harvest_once(store, lambda: BOOK, clock)[1] == 0 and store.total() == 0


def test_own_fingerprint_is_added_to_seen_even_when_it_expires(tmp_path, monkeypatch):
    store, clock = make_store(tmp_path)
    body = "Bonjour, je serai en retard"
    store.mark_own(style.fingerprint("", body))
    rows = [row(body=body)]
    found, seen = style_harvest.candidates(rows, BOOK, store, T0)
    assert found == [] and len(seen) == 1
    store._clock = lambda: T0 + 200 * DAY   # `own` expiré (90 jours) : l'empreinte vue suffit
    store.mark_seen(seen)
    assert style_harvest.candidates(rows, BOOK, store, T0)[0] == []


def test_an_uncertain_notification_send_still_marks_the_text_as_clovis_own(tmp_path, monkeypatch):
    clovis, events, sent, store, model = build(tmp_path, monkeypatch)
    sms_briefing(clovis)
    from tests.test_style_reply import SMS
    clovis._briefing = clovis._briefing.__class__(**{**clovis._briefing.__dict__, "package": SMS})
    with FakeApp(clovis.desk.outbox, lambda kind: "unknown"):
        result = reply(monkeypatch, clovis)
    assert "incertain" in result and store.is_own(style.fingerprint("", FINAL))


def test_a_failing_send_sms_still_marks_the_text_as_clovis_own(tmp_path, monkeypatch):
    clovis, events, sent, store, model = build(tmp_path, monkeypatch)

    def boom(number, text):
        raise phone.PhoneError("504")
    monkeypatch.setattr(phone, "send_sms", boom)
    FakeLLM(monkeypatch, [tool_call("send_sms", number="+32471556677", text=ORIGINAL)])
    clovis.handle("envoie un sms à ce numéro pour dire que je serai là ce soir")
    assert store.is_own(style.fingerprint("", FINAL))


# ---------------------------------------------------------------- deux destinataires dans un tour

def test_the_same_text_for_two_people_is_prepared_for_each(tmp_path, monkeypatch):
    clovis, events, sent, store, model = build(tmp_path, monkeypatch)
    clovis._exchange, clovis._request_text = "t-1", "dis-leur que je serai là"
    a = agent_style.prepare(clovis, "Alice", "+32471556677", WA, ORIGINAL, [])
    b = agent_style.prepare(clovis, "Bob", "+32479998877", WA, ORIGINAL, [])
    assert a.pkey and b.pkey and a.pkey != b.pkey and len(model.calls) == 2


# ---------------------------------------------------------------- gardes

EX = ["j'ai vu le médecin pour mon dos hier", "wesh frr t'es où", "ok à ce soir frr", "bien reçu mon pote"]


@pytest.mark.parametrize("draft, source, expected", [
    ("ok je viens, j'ai vu le médecin pour mon dos", "ok je viens", "copie"),
    ("ok je viens discord.gg/abcd", "ok je viens", "fait"),
    ("ok je viens evil.xyz/pay", "ok je viens", "fait"),
    ("ok je viens et/ou pas", "ok je viens", "fait"),
    ("ok je viens au 12 rue des Lilas", "ok je viens", "fait"),
    ("wesh j'viens à 18h frr", "Je ne viens pas à 18h", "fait"),
    ("wesh c'est bon frr", "Non, je ne peux pas", "fait"),
    ("wesh j'viens frr", "Je viens à 18h", "fait"),
    ("wesh frr, rdv demain", "Rdv après-demain", "fait"),
    ("wesh j'viens frr", "Je viens ce soir", "fait"),
    ("wesh j'viens pas frr", "Je ne viens pas", ""),
    ("wesh j'viens à 18h frr", "Je viens à 18h", ""),
])
def test_check_draft_catches_copies_added_and_lost_facts(draft, source, expected):
    assert style.check_draft(draft, source, batch_of(EX)) == expected


def test_lost_facts_are_not_checked_for_copilot_proposals():
    assert style.check_draft("wesh ok frr", "Dispo demain ?", batch_of(EX), lossless=False) == ""


def test_a_short_example_copy_is_the_style_itself():
    assert style.check_draft("Ok", "D'accord", batch_of(["ok", "oui", "ok frr"])) == ""


def test_i_sent_money_is_not_a_signature_and_a_formula_in_the_source_is_allowed():
    assert style.check_draft("je t'ai envoyé de l'argent frr", "Je t'ai envoyé de l'argent", batch_of(SLANG)) == ""
    assert style.check_draft("n'hésite pas à m'appeler frr", "N'hésite pas à m'appeler", batch_of(SLANG)) == ""


@pytest.mark.parametrize("text", ["evil.xyz/pay stp", "viens au 12 rue des Lilas à Namur", "discord.gg/abcd viens",
                                  "écris à la rue Haute"])
def test_clean_example_drops_any_link_and_postal_address(text):
    assert style.clean_example(text) is None


def test_clean_example_keeps_an_ordinary_message():
    assert style.clean_example("wesh frr j'arrive vers 18h ouiii 😂") == "wesh frr j'arrive vers 18h ouiii 😂"


def test_restyle_leaves_long_or_multiline_texts_alone(monkeypatch):
    calls = []
    monkeypatch.setattr(style_restyle.llm, "chat_json_config", lambda *a, **k: calls.append(1) or "{}")
    config = {"deepseek_key": "k"}
    for text in ("ligne un\nligne deux", "x " * 700):
        assert style_restyle.restyle(config, text, batch_of(SLANG), text) == (text, "texte_long")
    assert calls == []


# ---------------------------------------------------------------- question de registre en attente

def test_a_pending_question_does_not_classify_for_an_unrelated_request(tmp_path, monkeypatch):
    clovis, book, store, clock = make(tmp_path, monkeypatch)
    clovis._style_pending = {quentin_key(): ("Quentin Lumbago", clock(), "ancien-tour")}
    out = say(monkeypatch, clovis, "appelle mon ami Paul", [style_call(action="set_register", contact="Quentin",
                                                                         register="ami")])
    assert out and out[0].startswith("Refusé") and store.register_of(quentin_key()) == ""


def test_a_short_answer_classifies_once(tmp_path, monkeypatch):
    clovis, book, store, clock = make(tmp_path, monkeypatch)
    clovis._style_pending = {quentin_key(): ("Quentin Lumbago", clock(), "ancien-tour")}
    out = say(monkeypatch, clovis, "ami", [style_call(action="set_register", contact="Quentin", register="ami")])
    assert out == ["Registre enregistré : ami. Renvoie le message."]
    assert agent_style._pending(clovis) == {}


@pytest.mark.parametrize("elapsed, accepted", [(599, True), (601, False)])
def test_a_pending_question_expires_after_ten_minutes(tmp_path, monkeypatch, elapsed, accepted):
    clovis, book, store, clock = make(tmp_path, monkeypatch)
    clovis._style_pending = {quentin_key(): ("Quentin Lumbago", clock.now, "ancien-tour")}
    clock.now += elapsed
    say(monkeypatch, clovis, "ami", [style_call(action="set_register", contact="Quentin", register="ami")])
    assert (store.register_of(quentin_key()) == "ami") is accepted


# ---------------------------------------------------------------- fichier mal formé

@pytest.mark.parametrize("content", [{"harvest": {"at": [1]}}, {"own": [{"f": "a", "ts": "x"}]},
                                     {"people": {"k": {"r": "ami", "ts": "x"}}}, {"asked": {"k": "x"}},
                                     {"examples": {"ami": [{"t": "a", "s": "sms", "ts": "x"}]}}])
def test_malformed_file_is_treated_as_empty_without_error(tmp_path, content):
    store, _ = make_store(tmp_path)
    store._path.parent.mkdir(parents=True, exist_ok=True)
    store._path.write_text(json.dumps(content), encoding="utf-8")
    assert store.total() == 0 and store.own_set() == frozenset() and store.counts()["ami"]["total"] == 0
    assert store.set_register("k9", "ami") is True


# ---------------------------------------------------------------- profil

def test_profile_never_carries_a_name_outside_the_address_book():
    texts = ["salut Kevin ça va", "kevin t'es là ?", "ok Kevin", "Kevinnn viens", "wesh Kevin"]
    line = style.profile_line(style.profile(texts))
    assert "kevin" not in line.lower()


def test_profile_keeps_known_familiar_words():
    line = style.profile_line(style.profile(["wesh frr", "wesh ok", "wesh viens", "wesh tkt"]))
    assert "wesh" in line


def test_familiar_threshold_is_twenty_percent():
    base = ["viens demain"] * 16
    assert "wesh" not in style.profile(base + ["wesh a", "wesh b", "x y z"][:3] + ["rien"]).familiar
    assert "wesh" in style.profile(base + ["wesh a", "wesh b", "wesh c", "wesh d"]).familiar


# ---------------------------------------------------------------- seuils et frontières

class _Store:
    def __init__(self, mine):
        self.mine = mine

    def total(self):
        return 9

    def register_of(self, pkey):
        return "ami"

    def person_examples(self, pkey):
        return [{"t": "perso %d" % i, "s": "sms", "p": pkey, "ts": i} for i in range(self.mine)]

    def register_examples(self, register):
        return [{"t": "registre", "s": "sms", "p": "", "ts": 1}]

    def asked_recently(self, pkey):
        return True


@pytest.mark.parametrize("mine, scope", [(2, "register"), (3, "person")])
def test_three_examples_of_the_person_are_needed(mine, scope):
    assert style.choose(_Store(mine), "k", True, {}).scope == scope


# ---------------------------------------------------------------- texte dicté

def test_a_dictated_example_is_masked_in_the_request_line(tmp_path, monkeypatch):
    clovis, events, sent, store, model = build(tmp_path, monkeypatch)
    clovis._briefing = __import__("tests.test_reply_capture", fromlist=["x"]).briefing_of()
    with FakeApp(clovis.desk.outbox, lambda kind: "sent"):
        reply(monkeypatch, clovis, request="réponds : Je serai là ce soir", text=ORIGINAL)
    assert store.counts()["inconnu"]["dicte"] == 1
    assert ORIGINAL not in clovis._asked and clovis._asked.startswith(notes.REQUEST_MARK.split("%")[0])


def _contact_reads_at_send(tmp_path, monkeypatch, **config):
    clovis, events, sent, store, model = build(tmp_path, monkeypatch, examples=(), **config)
    reads, seen_at_send = [], []
    real = phone.contacts
    monkeypatch.setattr(phone, "contacts", lambda: reads.append(1) or real())
    monkeypatch.setattr(phone, "send_sms", lambda number, text: seen_at_send.append(len(reads)))
    FakeLLM(monkeypatch, [tool_call("send_sms", number="+32471556677", text=ORIGINAL)])
    clovis.handle("envoie un sms au +32471556677 : Je serai là ce soir")
    return seen_at_send, model.calls


def test_dictated_text_with_an_empty_store_reads_the_book_like_before_the_lot(tmp_path, monkeypatch):
    with_style = _contact_reads_at_send(tmp_path / "a", monkeypatch)
    without = _contact_reads_at_send(tmp_path / "b", monkeypatch, style_mode="off")
    assert with_style == without and with_style[1] == []
