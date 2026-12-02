"""1.35 : façon d'écrire de l'utilisateur, règles pures (profil, garde, choix) et magasin sur disque.

Textes et noms inventés. Aucun réseau, aucun téléphone."""
import json
import os
import time

import pytest

from clovis import people, style, style_store

T0 = time.mktime((2026, 11, 19, 10, 0, 0, 0, 0, -1))


class Clock:
    def __init__(self, now=T0):
        self.now = now

    def __call__(self):
        return self.now


def make_store(tmp_path, clock=None, **config):
    clock = clock or Clock()
    return style_store.StyleStore(tmp_path / "data" / style.FILE_NAME, lambda: config, clock), clock


SLANG = ["wesh frr t'es où", "wesh j'arrive ouiii", "ok frr à ce soir 😂", "wesh tkt 😂", "j'arrive frr 🔥"]


def batch_of(texts, skip=frozenset()):
    return style.Batch(tuple(texts), "ami", "register", style.profile(texts, skip))


# ---------------------------------------------------------------- profil

def test_profile_numbers_and_words():
    p = style.profile(SLANG)
    assert p.n == 5 and p.median == len(sorted(SLANG, key=len)[2]) and p.p90 == max(len(t) for t in SLANG)
    assert p.lower_start == 100 and p.final_point == 0
    assert p.emojis[0] == "😂" and set(p.emojis) == {"😂", "🔥"}
    assert p.openings == ("wesh",) and p.closings == ()
    assert p.voice == "tu"
    assert "wesh" in p.familiar and "frr" in p.familiar
    assert p.stretched == ("ouiii",) and "tkt" in p.abbrevs


def test_profile_final_point_capital_start_and_vous():
    p = style.profile(["Bonjour, je vous rappelle demain.", "Merci pour votre retour.", "Je vous écris ce soir."])
    assert p.final_point == 100 and p.lower_start == 0 and p.voice == "vous"


def test_profile_keeps_five_emojis_and_three_openings():
    texts = ["salut ça va 😀", "salut ok 😂", "yo ok 🔥", "yo bien 🎉", "coucou ok 💪", "coucou voilà 🙏", "salut 😀 ok", "yo 😂"]
    p = style.profile(texts)
    assert len(p.emojis) == 5 and len(p.openings) == 3 and set(p.openings) == {"salut", "yo", "coucou"}


def test_profile_never_cites_a_first_name_or_a_digit():
    texts = ["Léa on y va", "Léa ok", "Léa merci", "2 minutes", "2 minutes"]
    skip = style.name_words([{"name": "Léa Martin", "number": "+32470000001"}])
    p = style.profile(texts, skip)
    assert "lea" not in p.openings and "lea" not in p.familiar
    assert "2" not in p.openings and "2" not in p.closings
    assert "lea" not in style.profile_line(p).lower()


def test_profile_line_is_one_short_line():
    p = style.profile(SLANG * 20)
    line = style.profile_line(p)
    assert "\n" not in line and 0 < len(line) <= style.PROFILE_LINE_MAX
    assert style.profile_line(style.Profile()) == ""
    long = style.Profile(n=9, median=9, p90=9, familiar=("mot%d" % i for i in range(1)), openings=("a" * 500,))
    assert len(style.profile_line(long)) <= style.PROFILE_LINE_MAX


# ---------------------------------------------------------------- garde du texte réécrit

@pytest.mark.parametrize("draft, source, token", [
    ("   ", "ok", "vide"),
    ("ok" * 40, "ok", "long"),
    ("wesh j'arrive à 18h", "j'arrive ce soir", "fait"),
    ("wesh regarde https://exemple.test", "regarde ça quand tu veux", "fait"),
    ("wesh écris moi sur lea@exemple.test", "écris moi quand tu peux", "fait"),
    ("wesh tkt frr", "ça va aller", ""),
    ("wesh j'arrive à 18h", "j'arrive à 18h", ""),
])
def test_check_draft_basic(draft, source, token):
    assert style.check_draft(draft, source, batch_of(SLANG)) == token


def test_check_draft_long_uses_twice_the_source_and_the_p90():
    batch = batch_of(SLANG)
    limit = max(2 * 10, 1.5 * batch.profile.p90)
    assert style.check_draft("a" * int(limit), "abcdefghij", batch) == ""
    assert style.check_draft("a" * (int(limit) + 1), "abcdefghij", batch) == "long"


def test_check_draft_copy_of_an_example():
    assert style.check_draft("Wesh, j'arrive ouiii !", "j'arrive", batch_of(["wesh j'arrive ouiii"])) == "copie"


@pytest.mark.parametrize("draft", ["Je serais ravi de venir", "N'hésitez pas à me joindre", "Cordialement, Léa",
                                   "Je reste à votre disposition", "En tant qu'assistant je confirme"])
def test_check_draft_assistant_formulas(draft):
    assert style.check_draft(draft, "je viens " * 10, batch_of(SLANG)) == "formule"


def test_formula_allowed_when_the_user_writes_it():
    batch = batch_of(["Bien cordialement, à lundi", "Cordialement, merci"])
    assert style.check_draft("Cordialement, à lundi alors", "à lundi " * 5, batch) == ""


def test_check_draft_list_signature_and_voice():
    batch = batch_of(SLANG)
    assert style.check_draft("- un\n- deux", "un deux " * 5, batch) == "liste"
    assert style.check_draft("ok frr\n-- Clovis", "ok frr " * 5, batch) == "signature"
    assert style.check_draft("wesh Clovis arrive", "wesh arrive " * 5, batch) == "signature"
    assert style.check_draft("vous êtes où vos amis", "où " * 15, batch) == "voix"
    formal = batch_of(["Bonjour, je vous rappelle.", "Merci pour votre retour."])
    assert style.check_draft("tu es où ton ami", "où " * 15, formal) == "voix"


# ---------------------------------------------------------------- exemple, personne, texte dicté, registre

@pytest.mark.parametrize("text, kept", [
    ("wesh ça va frr", True), ("ok", True), ("a", False), ("x" * 301, False), ("x" * 300, True),
    ("écris-moi sur lea@exemple.test", False), ("mon mot de passe est zorblax42", False),
    ("appelle le 0470123456", False), ("regarde https://exemple.test/x", False), ("   ", False), (None, False),
])
def test_clean_example(text, kept):
    assert (style.clean_example(text) is not None) is kept


def test_clean_example_folds_spaces_and_never_keeps_a_mask():
    assert style.clean_example("  wesh   frr \n ok ") == "wesh frr ok"
    assert style.clean_example("viens au 12 rue des Lilas code 4821") is None


def test_same_person_key_by_sms_and_whatsapp_when_in_the_book():
    book = [{"name": "Léa Martin", "number": "+32470112233"}]
    by_sms = people.resolve("", "0470112233", "com.google.android.apps.messaging", book)
    by_whatsapp = people.resolve("Léa Martin", "", "com.whatsapp", book)
    assert by_sms.known and by_whatsapp.known
    assert style.person_key(by_sms, "0470112233") == style.person_key(by_whatsapp, "")
    stranger = people.resolve("", "0471000099", "tel", book)
    other = people.resolve("", "+32 471 00 00 99", "tel", book)
    assert not stranger.known and style.person_key(stranger, "0471000099") == style.person_key(other, "+32 471 00 00 99")
    assert style.person_key(stranger, "0471000099") != style.person_key(by_sms, "0470112233")


@pytest.mark.parametrize("text, request_text, expected", [
    ("j'arrive", "dis à Léa j'arrive ce soir", True),
    ("J'arrive ce soir", "réponds : j'arrive ce soir", True),
    ("j'arrive", "dis-lui que j'arrive", False),
    ("j'arrive demain", "dis-lui qu'il faut que j'arrive demain", False),
    ("j'arrive", "ne dis pas à Léa j'arrive", False),
    ("viens vite", "dis à Léa j'arrive", False),
    ("", "dis à Léa j'arrive", False),
])
def test_verbatim(text, request_text, expected):
    assert style.verbatim(text, request_text) is expected


@pytest.mark.parametrize("request_text, register, expected", [
    ("Léa c'est une amie", "ami", True), ("c'est un pote", "ami", True), ("c'est mon collègue", "pro", True),
    ("c'est un client", "pro", True), ("c'est de la famille", "prive", True), ("c'est ma chérie", "amour", True),
    ("c'est ma copine", "amour", True), ("c'est mon copain de coeur", "amour", True),
    ("c'est mon copain de coeur", "ami", False), ("ce n'est pas un ami", "ami", False),
    ("elle est inconnue", "inconnu", False), ("c'est un inconnu", "inconnu", True), ("c'est un ami", "pro", False),
])
def test_register_in(request_text, register, expected):
    assert style.register_in(request_text, register) is expected


# ---------------------------------------------------------------- choix (D4)

def fill(store, register, count, source="sms", pkey="", start=0):
    for i in range(count):
        assert store.add(register, "message numéro %d wesh" % (start + i), source, pkey)


def test_choose_prefers_three_examples_of_this_person(tmp_path):
    store, clock = make_store(tmp_path)
    fill(store, "ami", 5)
    for i in range(8):
        clock.now += 1
        assert store.add("", "pour lui seulement %d" % i, "sms", "p1")
    batch = style.choose(store, "p1", True, {})
    assert batch.scope == "person" and len(batch.examples) == 6 and not batch.ask
    assert all(t.startswith("pour lui") for t in batch.examples) and batch.examples[0] == "pour lui seulement 7"


def test_choose_uses_the_register_of_the_person_then_unknown_outside_the_book(tmp_path):
    store, clock = make_store(tmp_path)
    fill(store, "ami", 4)
    fill(store, "inconnu", 2, start=50)
    store.set_register("p1", "ami")
    assert style.choose(store, "p1", True, {}).register == "ami"
    batch = style.choose(store, "p2", False, {})
    assert batch.scope == "register" and batch.register == "inconnu" and not batch.ask and len(batch.examples) == 2


def test_choose_registers_pick_three_manual_first_and_eight_at_most(tmp_path):
    store, clock = make_store(tmp_path)
    fill(store, "ami", 12)
    for i in range(4):
        clock.now -= 100
        assert store.add("ami", "écrit à la main %d" % i, "manuel", "")
    store.set_register("p1", "ami")
    batch = style.choose(store, "p1", True, {})
    assert len(batch.examples) == 8 and sum(1 for t in batch.examples if t.startswith("écrit")) == 3


def test_choose_asks_once_for_a_person_of_the_book_without_register(tmp_path):
    store, clock = make_store(tmp_path)
    fill(store, "inconnu", 3)
    batch = style.choose(store, "p9", True, {})
    assert batch.ask and batch.register == "inconnu" and len(batch.examples) == 3
    store.mark_asked("p9")
    again = style.choose(store, "p9", True, {})
    assert not again.ask and len(again.examples) == 3
    clock.now += style.ASK_EVERY_S + 1
    assert style.choose(store, "p9", True, {}).ask
    assert not style.choose(store, "p9", True, {"style_ask_register": "off"}).ask


def test_choose_asks_even_when_the_unknown_lot_is_empty_but_never_with_an_empty_store(tmp_path):
    store, _ = make_store(tmp_path)
    assert style.choose(store, "p1", True, {}) == style.Batch(register="inconnu")
    fill(store, "ami", 2)
    batch = style.choose(store, "p1", True, {})
    assert batch.ask and batch.empty


def test_choose_empty_lot_means_no_examples(tmp_path):
    store, _ = make_store(tmp_path)
    fill(store, "pro", 3)
    assert style.choose(store, "p2", False, {}).empty


# ---------------------------------------------------------------- magasin

def test_store_limits_per_register_and_per_person(tmp_path):
    store, clock = make_store(tmp_path)
    for i in range(style.PER_REGISTER_MAX + 5):
        clock.now += 1
        store.add("ami", "exemple %d" % i, "sms", "")
    texts = [e["t"] for e in store.register_examples("ami")]
    assert len(texts) == style.PER_REGISTER_MAX and "exemple 0" not in texts and "exemple 64" in texts
    for i in range(style.PER_PERSON_MAX + 3):
        clock.now += 1
        store.add("pro", "pour elle %d" % i, "sms", "pk")
    mine = store.person_examples("pk")
    assert len(mine) == style.PER_PERSON_MAX and "pour elle 0" not in [e["t"] for e in mine]


def test_a_full_register_drops_the_oldest_non_manual_and_refuses_when_only_manual_remain(tmp_path):
    store, clock = make_store(tmp_path)
    for i in range(style.PER_REGISTER_MAX):
        clock.now += 1
        assert store.add("ami", "main %d" % i, "manuel", "")
    assert not store.add("ami", "robot", "sms", "")
    assert store.add("ami", "main de plus", "manuel", "")
    assert len(store.register_examples("ami")) == style.PER_REGISTER_MAX


def test_store_keeps_500_people_at_most(tmp_path):
    store, clock = make_store(tmp_path)
    for i in range(style.PEOPLE_MAX + 3):
        clock.now += 1
        assert store.set_register("p%d" % i, "ami")
    assert store.person_count() == style.PEOPLE_MAX and store.register_of("p0") == "" and store.register_of("p502") == "ami"


def test_store_ignores_bad_examples_and_duplicates(tmp_path):
    store, _ = make_store(tmp_path)
    assert not store.add("ami", "a", "sms") and not store.add("ami", "x" * 301, "sms")
    assert not store.add("ami", "mon mot de passe est zorblax42", "sms")
    assert not store.add("nimporte", "ok ça marche", "sms") and not store.add("ami", "ok ça marche", "robot")
    assert store.add("ami", "ok ça marche", "sms") and not store.add("ami", "OK  ça marche", "dicte")
    assert store.total() == 1


def test_set_register_moves_the_unsorted_examples(tmp_path):
    store, _ = make_store(tmp_path)
    store.add("", "salut toi", "sms", "pz")
    store.add("", "autre personne", "sms", "pq")
    assert store.register_examples("amour") == []
    assert store.set_register("pz", "amour")
    assert [e["t"] for e in store.register_examples("amour")] == ["salut toi"]
    assert store.register_of("pz") == "amour" and store.total() == 2
    assert not store.set_register("pz", "n'importe quoi")


def test_corrupted_or_oversized_file_reads_as_empty_and_is_never_rewritten(tmp_path):
    store, _ = make_store(tmp_path)
    path = store._path
    path.parent.mkdir(parents=True)
    path.write_text("{ pas du json", encoding="utf-8")
    assert store.total() == 0 and not store.add("ami", "ok ça marche", "sms")
    assert path.read_text(encoding="utf-8") == "{ pas du json"
    path.write_text(" " * (style.FILE_MAX + 1), encoding="utf-8")
    assert store.total() == 0 and not store.add("ami", "ok ça marche", "sms")
    assert path.stat().st_size == style.FILE_MAX + 1


def test_oversized_write_drops_the_oldest_sms_first_then_refuses(tmp_path, monkeypatch):
    store, clock = make_store(tmp_path)
    monkeypatch.setattr(style, "FILE_MAX", 2500)
    for i in range(30):
        clock.now += 1
        store.add("ami", "un message d'exemple assez long numéro %d de plus" % i, "sms", "")
    assert store._path.stat().st_size <= 2500
    assert store.register_examples("ami")[-1]["t"].endswith("29 de plus")
    for i in range(30):
        clock.now += 1
        store.add("pro", "ecrit a la main numero %d, lui aussi assez long" % i, "manuel", "")
    assert store._path.stat().st_size <= 2500


@pytest.mark.skipif(os.name == "nt", reason="droits POSIX invérifiables sous Windows")
def test_file_and_folder_permissions(tmp_path):
    store, _ = make_store(tmp_path)
    store.add("ami", "ok ça marche", "sms")
    assert store._path.stat().st_mode & 0o777 == 0o600


def test_write_is_atomic_and_the_file_has_no_name(tmp_path):
    store, _ = make_store(tmp_path)
    store.add("ami", "ok ça marche", "sms", "cle")
    assert [p.name for p in store._path.parent.iterdir()] == [style.FILE_NAME]
    data = json.loads(store._path.read_text(encoding="utf-8"))
    assert data["version"] == 1 and data["examples"]["ami"][0]["p"] == "cle"


def test_counts_and_manual_views(tmp_path):
    store, _ = make_store(tmp_path)
    store.add("ami", "un sms envoyé", "sms")
    store.add("ami", "dicté", "dicte")
    kept, rejected = store.replace_manual("ami", ["à la main", "ok", "mon mot de passe est zorblax42", "x"])
    assert (kept, rejected) == (2, 2)
    assert store.counts()["ami"] == {"total": 4, "sms": 1, "dicte": 1, "manuel": 2}
    assert store.manual()["ami"] == ["à la main", "ok"]
    store.replace_manual("ami", ["seul"])
    assert store.manual()["ami"] == ["seul"] and store.counts()["ami"]["sms"] == 1


def test_own_and_seen_fingerprints_expire_and_stay_bounded(tmp_path):
    store, clock = make_store(tmp_path)
    store.mark_own("f1")
    assert store.is_own("f1")
    clock.now += style_store.OWN_LIFE_S + 1
    assert not store.is_own("f1")
    store.mark_seen(["a%d" % i for i in range(style_store.SEEN_MAX + 50)])
    assert len(store.seen_set()) == style_store.SEEN_MAX and not store.seen("a0")
