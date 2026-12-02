"""1.63 : magasin du style, portraits, compteur `fresh`, génération, « Tout oublier »."""
import json

from jarvis import style_harvest, style_store

NOW = 1_764_500_000.0
ENTRY = {"l": ["Tu écris court."], "n": 9, "at": 5, "how": "chiffres"}


def make(tmp_path, clock=lambda: NOW):
    return style_store.StyleStore(tmp_path / "style.json", lambda: {}, clock)


def test_portraits_and_learn_survive_a_rewrite(tmp_path):
    path = tmp_path / "style.json"
    path.write_text(json.dumps({"version": 1, "portraits": {"pro": ENTRY},
                                "learn": {"at": 3, "try": 4, "fresh": 5, "gen": 6}}), encoding="utf-8")
    store = make(tmp_path)
    assert store.add("ami", "salut ça va", "sms")
    raw = json.loads(path.read_text(encoding="utf-8"))
    assert raw["portraits"] == {"pro": ENTRY}
    assert raw["learn"] == {"at": 3, "try": 4, "fresh": 6, "gen": 6, "weak": 0}
    assert store.portrait_text("pro") == "Tu écris court." and store.portrait_text("ami") == ""
    assert store.portraits()["pro"]["n"] == 9 and store.learn_info()["gen"] == 6


def test_fresh_counts_sorted_examples_only_and_moves(tmp_path):
    store = make(tmp_path)
    kept = store.add_many([("ami", "un message", "sms", "k1", NOW), ("ami", "deux messages", "sms", "k1", NOW),
                           ("pro", "trois messages", "sms", "k2", NOW), ("", "quatre messages", "sms", "k3", NOW),
                           ("", "cinq messages", "sms", "k3", NOW)])
    assert kept == 5 and store.learn_info()["fresh"] == 5   # complément 1.63 : les textes non rangés comptent aussi
    assert store.set_register("k3", "amour")
    assert store.learn_info()["fresh"] == 7


def test_set_portraits_refused_after_forget(tmp_path):
    store = make(tmp_path)
    gen = store.begin_learn(NOW)
    assert gen == 0 and store.learn_info()["try"] == int(NOW)
    assert store.forget_all()
    before = (tmp_path / "style.json").read_bytes()
    assert store.set_portraits({"pro": ENTRY}, gen) is False
    assert (tmp_path / "style.json").read_bytes() == before and store.portraits() == {}


def test_set_portraits_replaces_and_resets_fresh(tmp_path):
    store = make(tmp_path)
    store.add("ami", "un message", "sms")
    gen = store.begin_learn(NOW)
    assert store.set_portraits({"pro": ENTRY}, gen)
    assert list(store.portraits()) == ["pro"] and store.learn_info()["fresh"] == 0 and store.learn_info()["at"] == int(NOW)
    assert store.set_portraits({"ami": ENTRY}, gen) and list(store.portraits()) == ["ami"]


def test_forget_all_keeps_the_trace_of_what_was_seen(tmp_path):
    store = make(tmp_path)
    store.add_many([("ami", "un message", "sms", "k1", NOW), ("", "deux messages", "sms", "k2", NOW)])
    store.set_register("k1", "ami")
    store.mark_own("fpown")
    store.mark_seen(["fp1", "fp2"])
    store.note_harvest(10, 2)
    gen = store.begin_learn(NOW)
    store.set_portraits({"pro": ENTRY}, gen)
    assert store.forget_all()
    assert store.total() == 0 and store.portraits() == {}
    assert store.register_of("k1") == "ami" and store.is_own("fpown") and store.seen("fp1")
    assert store.harvest_info()["read"] == 10
    info = store.learn_info()
    assert info["gen"] == gen + 1 and info["fresh"] == 0


def test_a_later_harvest_of_the_same_sms_keeps_nothing(tmp_path, monkeypatch):
    store = make(tmp_path)
    rows = [{"type": "sent", "address": "+32470123456", "body": "salut ça va bien", "received": "2026-11-01 10:00:00"}]
    monkeypatch.setattr(style_harvest.phone, "sms_list", lambda n: rows)
    assert style_harvest.harvest_once(store, lambda: [], lambda: NOW)[1] == 1
    assert store.forget_all() and store.total() == 0
    assert style_harvest.harvest_once(store, lambda: [], lambda: NOW)[1] == 0
    assert store.total() == 0
