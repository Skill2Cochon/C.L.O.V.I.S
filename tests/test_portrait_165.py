"""1.65 : un mot du carnet ne fait écarter une ligne que s'il est plausiblement un nom propre (4 lettres et plus,
absent des mots courants) ; le journal d'un refus ne dit que des nombres et des noms de règles."""
import logging

from jarvis import style, style_learn, style_portrait as sp

SMALL = ("le la de du un et tu il ne pas sur par mon ton son van den der ben el al dr m mme").split()
FIRST = "marc sophie karim julien nadia thomas claire rose pierre franck".split()
# Les 50 prénoms français les plus donnés : aucun ne doit être dans la liste de mots courants, sauf ceux assumés.
TOP50 = ("marie jean pierre michel philippe alain patrick nicolas christophe pascal daniel thierry laurent eric "
         "bernard jacques julien david thomas sophie isabelle catherine nathalie sylvie martine christine valerie "
         "sandrine stephanie celine laure claire anne camille emma lucas hugo louis gabriel antoine alexandre "
         "maxime marc karim nadia rose jules arthur chloe manon").split()
ASSUMED = {"claire", "rose"}
STYLE = ["Tu écris court, sans point à la fin.", "Tu tutoies presque toujours.",
         "Tu ouvres souvent par un salut simple.", "Tes messages font une ou deux phrases.",
         "Tu mets peu de ponctuation."]


def carnet():
    words = set(SMALL) | set(FIRST)
    i = 0
    while len(words) < 1500:
        words.add("zq%dx" % i)
        i += 1
    book = [{"name": " ".join(chunk)} for chunk in (sorted(words)[k:k + 3] for k in range(0, len(words), 3))]
    return style.name_words(book)


SKIP = carnet()


def val(lines):
    return sp.validate(list(lines), ["salut ça va"], SKIP)


def test_carnet_is_big_and_holds_the_words():
    assert len(SKIP) >= 1500 and set(SMALL) <= SKIP and set(FIRST) <= SKIP


def test_ordinary_style_portrait_fully_accepted():
    assert val(STYLE) == tuple(STYLE)


def test_lowercase_first_name_dropped():
    assert val(STYLE[:3] + ["tu salues souvent karim", STYLE[3]]) == tuple(STYLE[:3] + [STYLE[3]])


def test_capitalized_first_name_at_line_start_dropped():
    assert val(STYLE[:3] + ["Karim revient souvent.", STYLE[3]]) == tuple(STYLE[:3] + [STYLE[3]])


def test_mid_capital_name_stays_a_signal():
    assert val(STYLE[:4] + ["Tu salues souvent Karim."]) is None


def test_common_first_names_are_description_words():
    for line in ("Tu écris d'un ton clair, rose et net.", "Tu restes claire et directe."):
        assert val(STYLE[:3] + [line, STYLE[3]]) == tuple(STYLE[:3] + [line, STYLE[3]])


def test_uncommon_first_name_dropped():
    assert val(STYLE[:3] + ["Tu salues souvent pierre.", STYLE[3]]) == tuple(STYLE[:3] + [STYLE[3]])
    assert val(STYLE[:3] + ["tu salues souvent marc", STYLE[3]]) == tuple(STYLE[:3] + [STYLE[3]])


def test_short_book_words_never_count():
    assert not sp._book_hits("tu écris le mot el al dr mme", SKIP)


def test_common_words_list_clean():
    assert len(sp.COMMON_WORDS) == len(set(sp.COMMON_WORDS))
    assert 400 <= len(sp.COMMON_WORDS) <= 650
    assert all(w == style.plain(w) and w.islower() and len(w) >= sp.NAME_MIN for w in sp.COMMON_WORDS)
    assert (set(TOP50) & set(sp.COMMON_WORDS)) <= ASSUMED
    assert len(set(TOP50)) == 50
    vocab = "message phrase court long point virgule majuscule minuscule emoji smiley souvent parfois rarement " \
            "toujours jamais direct simple familier poli merci bonjour bonsoir salut tutoie vouvoie ponctuation " \
            "abreviation exclamation question debut ouverture formule style ecris utilises termines commences".split()
    assert set(vocab) <= set(sp.COMMON_WORDS) | {"fin", "ton"}  # 3 lettres : jamais comptés de toute façon


def test_name_words_unchanged_for_profile():
    book = [{"name": "Dr Van Den Berg"}, {"name": "Marc"}]
    assert style.name_words(book) == frozenset({"dr", "van", "den", "berg", "marc"})
    texts = ["salut marc ça va"] * 10
    assert style.profile(texts, SKIP) == style.profile(texts, SKIP)


def test_summary_counts_by_class_and_rule():
    verdicts = [("ok", ""), ("ok", ""), ("banale", "carnet"), ("banale", "carnet"), ("signal", "guillemets")]
    assert sp.refusal_summary(5, verdicts) == "5 lignes : 2 saines, 2 banales [carnet 2], 1 signal [guillemets 1]"
    assert sp.refusal_summary(7, []) == "7 lignes : hors de 3 à 5"


def test_validate_report_refusal_has_summary_and_no_text():
    lines = ["Tu salues souvent karim", "Tu écris court.", "Tu dis « salut » souvent.", STYLE[0], STYLE[1]]
    kept, given, summary = sp.validate_report(lines, ["x"], SKIP)
    assert kept is None and given == 5
    assert summary == "5 lignes : 3 saines, 1 banales [carnet 1], 1 signal [guillemets 1]"
    assert "karim" not in summary and "salut" not in summary


def test_validate_report_accepted_has_empty_summary():
    assert sp.validate_report(STYLE, ["x"], SKIP) == (tuple(STYLE), 5, "")


def test_learning_log_on_refusal_says_rules_only(caplog):
    lines = ["Tu salues karim.", "Tu parles à pierre.", "Tu dis « oui » parfois.", STYLE[0], STYLE[1]]
    import json
    from jarvis import llm
    orig = (style_learn.llm.has_key, style_learn._call)

    def fake_call(config, messages, box):
        box["raw"] = json.dumps({"lignes": lines})
    style_learn.llm.has_key = lambda c: True
    style_learn._call = fake_call
    try:
        with caplog.at_level(logging.INFO, logger="jarvis.style"):
            kept, why = style_learn._describe({}, ["salut ça va"], style.profile(["salut ça va"] * 10, SKIP), SKIP)
    finally:
        style_learn.llm.has_key, style_learn._call = orig
    text = "\n".join(r.getMessage() for r in caplog.records)
    assert kept is None and why == "invalide"
    assert "style : portrait refusé (5 lignes : 2 saines, 2 banales [carnet 2], 1 signal [guillemets 1])" in text
    assert "karim" not in text and "pierre" not in text


# ---------------------------------------------------------------- relecture adverse 1.65
SHORT_BOOK = style.name_words([{"name": n} for n in (
    "Léa Dupont", "Zoé Van Den Berg", "Max", "Tom Ali", "Eva", "Jo", "Claire Rose", "Dr Ben", "Le Du")])


def vshort(line):
    return sp._line_verdict(line, ["x"], SHORT_BOOK)


def test_capitalized_short_book_name_dropped():
    for line in ("Léa revient souvent.", "Zoé et toi, ça va vite.", "Max : toujours bref.", "Tu finis par : Tom",
                 "Tu salues Jo souvent.", "Eva revient souvent."):
        assert vshort(line) == ("banale", "carnet"), line


def test_capitalized_assumed_common_name_dropped():
    assert vshort("Claire revient souvent.") == ("banale", "carnet")
    assert vshort("Rose : toujours bref.") == ("banale", "carnet")
    assert vshort("Tu restes claire et rose.") == ("ok", "")


def test_capitalized_short_common_words_not_names():
    for line in ("Tu écris court.", "Le ton reste simple.", "Du coup tu tutoies.", "Ben oui, tu tutoies.",
                 "Peu de ponctuation.", "Tes messages sont brefs.", "Un salut, puis le sujet.", "Ok et merci reviennent."):
        assert vshort(line) == ("ok", ""), line


def test_lowercase_short_book_words_still_ignored():
    assert vshort("tu écris le du van den au fil") == ("ok", "")


def measured_book():
    """Carnet à la forme mesurée : 1 567 mots, 170 de 1 à 3 lettres, 557 de 4 ou 5 lettres."""
    short = set(SMALL) | set(style.plain(w) for w in style._STOP if len(style.plain(w)) < 4)
    i = 0
    while len(short) < 170:
        short.add("q%02d" % i)
        i += 1
    mid = set(w for w in sp.COMMON_WORDS if 4 <= len(w) <= 5) | {"marc", "karim", "nadia", "rose"}
    i = 0
    while len(mid) < 557:
        mid.add("zk%02d" % i)
        i += 1
    rest = set(FIRST) - mid
    i = 0
    while len(short) + len(mid) + len(rest) < 1567:
        rest.add("zqlong%d" % i)
        i += 1
    words = sorted(short | mid | rest)
    return style.name_words([{"name": " ".join(words[k:k + 2])} for k in range(0, len(words), 2)])


def test_measured_case_ordinary_portrait_accepted():
    skip = measured_book()
    assert len(skip) == 1567
    assert sum(1 for w in skip if len(w) <= 3) == 170 and sum(1 for w in skip if 4 <= len(w) <= 5) == 557
    assert sp.validate(STYLE, ["salut ça va"], skip) == tuple(STYLE)


def test_name_words_and_profile_same_as_before():
    """name_words n'a pas bougé : même recette qu'en 1.64 (mots de _split_words des noms)."""
    book = [{"name": "Dr Van Den Berg"}, {"name": "Léa"}, {"name": None}, "x"]
    assert style.name_words(book) == frozenset({"dr", "van", "den", "berg", "lea"})
    texts = ["salut lea ça va", "ok berg à demain", "coucou van"] * 4
    p_book, p_none = style.profile(texts, style.name_words(book)), style.profile(texts, frozenset())
    assert "lea" not in " ".join(map(str, p_book.openings + p_book.closings))
    assert p_none.n == p_book.n


def test_learning_log_has_no_marker_from_texts_or_book(caplog):
    import json
    marker = "zqrepere"
    skip = SKIP | {marker}
    lines = ["Tu salues %s." % marker, "Tu dis « oui » parfois.", STYLE[0], STYLE[1], STYLE[2]]
    orig = (style_learn.llm.has_key, style_learn._call)

    def fake_call(config, messages, box):
        box["raw"] = json.dumps({"lignes": lines})
    style_learn.llm.has_key = lambda c: True
    style_learn._call = fake_call
    texts = ["salut %s ça va" % marker] * 10
    try:
        with caplog.at_level(logging.DEBUG):
            kept, why = style_learn._describe({}, texts, style.profile(texts, skip), skip)
    finally:
        style_learn.llm.has_key, style_learn._call = orig
    text = "\n".join(r.getMessage() for r in caplog.records)
    assert kept is None and "portrait refusé" in text
    assert marker not in text and "oui" not in text and "salut" not in text


def test_capitalized_common_surname_dropped_lowercase_kept():
    skip = style.name_words([{"name": "Paul Petit"}, {"name": "Aimé Grand"}])
    assert sp._line_verdict("Petit revient souvent.", ["x"], skip) == ("banale", "carnet")
    assert sp._line_verdict("Aimé : toujours bref.", ["x"], skip) == ("banale", "carnet")
    assert sp._line_verdict("Tu fais un petit salut, sans grand détail.", ["x"], skip) == ("ok", "")


def test_common_words_have_no_dead_compound():
    assert not {"peutetre", "celleci"} & set(sp.COMMON_WORDS)
