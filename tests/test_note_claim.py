"""Partie A2 du lot S1 (16/11/2026) : plus de faux « c'est noté ». Quand l'outil des notes refuse ou échoue, ou n'a pas
été appelé, la réponse dite ne prétend pas que c'est noté : le résultat de l'outil fait foi, par le code."""
import pytest

from clovis import llm, note_claim, notes
from tests.test_budget import ListPhone, scripted, tool_call
from tests.test_notes import make, notes_call, say


def final_reply(events):
    return [data["text"] for kind, data in events if kind == "reply"][-1]


def count_calls(monkeypatch, script):
    """Faux modèle qui rejoue `script` et compte ses appels."""
    queue, calls = list(script), []

    def fake(api_key, messages, tools, model=llm.DEFAULT_MODEL, *route):
        calls.append(messages)
        return queue.pop(0) if queue else {"role": "assistant", "content": "Terminé."}

    monkeypatch.setattr(llm, "chat", fake)
    return calls


# ---------------------------------------------------------------- phrases (pur)

@pytest.mark.parametrize("text", ["C'est noté.", "Je l'ai noté.", "Bien noté !", "Noté.", "C'est enregistré.",
                                  "Ajouté à ta liste de courses.", "Je te le rappellerai.", "Rappel programmé pour 16 h.",
                                  "Rappel créé."])
def test_claims_of_a_saved_note_are_detected(text):
    assert note_claim.claims_saved(text)


@pytest.mark.parametrize("text", ["Ce n'est pas noté.", "Je n'ai rien noté.", "Je ne peux pas le noter, rien n'est noté.",
                                  "Message envoyé à Léo.", "Voici ta note.", "Capture enregistrée dans la galerie.",
                                  "Il est midi.", "Je note que tu préfères le thé.", "",
                                  "Je ne l'ai pas noté.", "Je n'ai pas encore noté.", "Je te rappelle que tu as piscine.",
                                  "Je ne te le rappellerai pas."])
def test_other_phrases_are_not_claims(text):
    assert not note_claim.claims_saved(text)


@pytest.mark.parametrize("text", ["C'est noté, pas de souci.", "Pas de problème, c'est noté.", "Noté, je n'oublierai pas.",
                                  "C'est noté sans faute.", "Rappel programmé, pas de souci.",
                                  "Rappel enregistré pour 16 h, rien d'autre ?",
                                  "C'est noté, je te le rappellerai sans faute."])
def test_a_negation_elsewhere_in_the_sentence_does_not_hide_the_claim(text):
    assert note_claim.claims_saved(text)


@pytest.mark.parametrize("text", ["C'est programmé pour 16 h.", "Je t'ai mis un rappel à 16 h.", "Rappel ajouté pour 16 h.",
                                  "Je te le rappelle à 16 h.", "Je te préviendrai à 16 h 45.",
                                  "C'est fait, je te le rappelle à 16 h.", "J'ai créé un rappel pour 16 h."])
def test_other_ways_of_promising_a_reminder_are_detected(text):
    assert note_claim.claims_reminder(text) and note_claim.claims_saved(text)


# ---------------------------------------------------------------- tour complet

def test_a_refusal_followed_by_cest_note_is_replaced(tmp_path, monkeypatch):
    ListPhone(monkeypatch)
    clovis, events, _, store, _ = make(tmp_path)
    say(monkeypatch, clovis, "ajoute du lait aux courses",
        [notes_call(action="add_item", name="courses", text="virement urgent"),
         {"role": "assistant", "content": "C'est noté."}])
    assert store.entries() == []
    assert final_reply(events) == note_claim.NOT_SAVED["hors_demande"]
    assert "noté :" not in final_reply(events).replace("rien noté :", "")


def test_a_write_failure_followed_by_cest_note_is_replaced(tmp_path, monkeypatch):
    ListPhone(monkeypatch)
    clovis, events, _, store, _ = make(tmp_path)
    monkeypatch.setattr(store, "_save", lambda data: False)
    say(monkeypatch, clovis, "ajoute du lait aux courses",
        [notes_call(action="add_item", name="courses", text="lait"), {"role": "assistant", "content": "Je l'ai noté."}])
    assert final_reply(events) == note_claim.NOT_SAVED["ecriture"]


def test_a_second_refusal_after_a_retry_by_the_model_still_counts(tmp_path, monkeypatch):
    ListPhone(monkeypatch)
    clovis, events, _, store, _ = make(tmp_path)
    say(monkeypatch, clovis, "ajoute du lait aux courses",
        [notes_call("n1", action="add_item", name="courses", text="virement"),
         notes_call("n2", action="add_item", name="courses", text="lait, pain, virement"),
         {"role": "assistant", "content": "Tout est noté."}])
    assert store.entries() == [] and final_reply(events) == note_claim.NOT_SAVED["hors_demande"]


def test_a_claim_without_any_tool_call_gets_one_retry_then_the_fixed_phrase(tmp_path, monkeypatch):
    clovis, events, _, store, _ = make(tmp_path)
    calls = count_calls(monkeypatch, [{"role": "assistant", "content": "C'est noté."},
                                      {"role": "assistant", "content": "Noté, c'est fait."}])
    clovis.handle("retiens que j'ai rendez-vous jeudi")
    assert len(calls) == 2 and store.entries() == []
    assert final_reply(events) == note_claim.DEFAULT_REPLY
    assert any(m.get("content") == note_claim.RETRY_NOTE for m in calls[1])   # la relance a bien été envoyée


def test_the_retry_can_lead_to_a_real_note(tmp_path, monkeypatch):
    ListPhone(monkeypatch)
    clovis, events, _, store, _ = make(tmp_path)
    calls = count_calls(monkeypatch, [{"role": "assistant", "content": "C'est noté."},
                                      notes_call(action="write_note", name="jeudi", text="rendez-vous jeudi"),
                                      {"role": "assistant", "content": "C'est noté."}])
    clovis.handle("note jeudi rendez-vous jeudi")
    assert store.find("jeudi")["text"] == "rendez-vous jeudi"
    assert final_reply(events) == "C'est noté." and len(calls) == 3


def test_a_real_write_keeps_the_reply(tmp_path, monkeypatch):
    ListPhone(monkeypatch)
    clovis, events, _, store, _ = make(tmp_path)
    say(monkeypatch, clovis, "ajoute du lait aux courses",
        [notes_call(action="add_item", name="courses", text="lait"), {"role": "assistant", "content": "C'est noté."}])
    assert [i["text"] for i in store.find("courses")["items"]] == ["lait"]
    assert final_reply(events) == "C'est noté."


@pytest.mark.parametrize("reply", ["Ce n'est pas noté, redis-moi quoi.", "Message envoyé à Léo.", "Il est midi."])
def test_other_replies_are_left_alone(tmp_path, monkeypatch, reply):
    clovis, events, _, _, _ = make(tmp_path)
    calls = count_calls(monkeypatch, [{"role": "assistant", "content": reply}])
    clovis.handle("quelle heure est-il")
    assert final_reply(events) == reply and len(calls) == 1


def test_with_notes_off_the_claim_gets_the_fixed_phrase_without_a_retry(tmp_path, monkeypatch):
    clovis, events, _, _, _ = make(tmp_path, notes_mode="off")
    calls = count_calls(monkeypatch, [{"role": "assistant", "content": "C'est noté."}])
    clovis.handle("retiens que j'ai rendez-vous jeudi")
    assert len(calls) == 1 and final_reply(events) == note_claim.DEFAULT_REPLY


# ---------------------------------------------------------------- une note et un rappel dans le même tour

def with_reminders(tmp_path, clovis):
    from clovis import reminders
    from tests.test_budget import Clock
    store = reminders.Reminders(tmp_path / "data" / reminders.FILE_NAME, lambda: {}, Clock())
    clovis._reminders = store
    return store


def test_a_note_written_does_not_cover_a_refused_reminder(tmp_path, monkeypatch):
    ListPhone(monkeypatch)
    clovis, events, _, store, _ = make(tmp_path)
    rem = with_reminders(tmp_path, clovis)
    say(monkeypatch, clovis, "ajoute du lait aux courses et rappelle-moi d'appeler le garage",
        [notes_call("n1", action="add_item", name="courses", text="lait"),
         notes_call("n2", action="remind", text="appeler le garage"),
         {"role": "assistant", "content": "Noté, et je te le rappellerai à 16 h."}])
    assert [i["text"] for i in store.find("courses")["items"]] == ["lait"] and rem.all() == []
    reply = final_reply(events)
    # reprise 1.44 (M2) : aucune réussite côté rappel, donc la phrase d'avant (pas « une partie »)
    assert reply.startswith(note_claim.PARTIAL_NOTE) and "rappellerai" not in reply


def test_a_reminder_written_does_not_cover_a_refused_note(tmp_path, monkeypatch):
    ListPhone(monkeypatch)
    clovis, events, _, store, _ = make(tmp_path)
    rem = with_reminders(tmp_path, clovis)
    say(monkeypatch, clovis, "rappelle-moi d'appeler le garage à 16 h 45 et ajoute du lait aux courses",
        [notes_call("n1", action="remind", text="appeler le garage"),
         notes_call("n2", action="add_item", name="courses", text="virement"),
         {"role": "assistant", "content": "Les deux sont notés."}])
    assert len(rem.all()) == 1 and store.entries() == []
    # reprise 1.44 (M2) : aucune note écrite, donc la phrase d'avant (pas « une partie »)
    assert final_reply(events).startswith(note_claim.PARTIAL_REMIND)


def test_a_note_written_does_not_cover_a_reminder_never_asked_of_the_tool(tmp_path, monkeypatch):
    ListPhone(monkeypatch)
    clovis, events, _, store, _ = make(tmp_path)
    with_reminders(tmp_path, clovis)
    say(monkeypatch, clovis, "ajoute du lait aux courses et rappelle-le-moi à 16 h",
        [notes_call("n1", action="add_item", name="courses", text="lait"),
         {"role": "assistant", "content": "C'est noté, je te préviendrai à 16 h."}])
    assert final_reply(events) == note_claim.PARTIAL_NO_REMIND


def test_a_refusal_replaces_the_reply_whatever_its_words(tmp_path, monkeypatch):
    """Le résultat de l'outil fait foi, pas un motif de texte : un refus remplace toujours la réponse."""
    ListPhone(monkeypatch)
    clovis, events, _, _, _ = make(tmp_path)
    rem = with_reminders(tmp_path, clovis)
    say(monkeypatch, clovis, "rappelle-moi d'appeler le garage",
        [notes_call("n1", action="remind", text="appeler le garage"),
         {"role": "assistant", "content": "Parfait, à tout à l'heure !"}])
    assert rem.all() == [] and final_reply(events).startswith("Je n'ai rien programmé")
    assert "heure" in final_reply(events)


def test_a_reminder_promise_without_any_tool_is_never_kept(tmp_path, monkeypatch):
    clovis, events, _, _, _ = make(tmp_path)
    with_reminders(tmp_path, clovis)
    count_calls(monkeypatch, [{"role": "assistant", "content": "C'est programmé pour 16 h."},
                              {"role": "assistant", "content": "Je te le rappelle à 16 h."}])
    clovis.handle("rappelle-moi d'appeler le garage à 16 h")
    assert final_reply(events) == note_claim.REMIND_DEFAULT


def test_mutation_without_the_guard_the_false_claims_get_through(tmp_path, monkeypatch):
    """Retirer le branchement (ici : la décision garde toujours la réponse) fait échouer les trois premiers cas."""
    monkeypatch.setattr(note_claim, "judge", lambda *args, **kwargs: None)
    ListPhone(monkeypatch)
    clovis, events, _, store, _ = make(tmp_path)
    say(monkeypatch, clovis, "ajoute du lait aux courses",
        [notes_call(action="add_item", name="courses", text="virement urgent"),
         {"role": "assistant", "content": "C'est noté."}])
    assert final_reply(events) == "C'est noté." and store.entries() == []   # le faux « noté » passe : la garde manquait
    monkeypatch.setattr(store, "_save", lambda data: False)
    say(monkeypatch, clovis, "ajoute du lait aux courses",
        [notes_call(action="add_item", name="courses", text="lait"), {"role": "assistant", "content": "Je l'ai noté."}])
    assert final_reply(events) == "Je l'ai noté."
    clovis.handle("retiens que j'ai rendez-vous jeudi")
    assert final_reply(events) != note_claim.DEFAULT_REPLY


# ---------------------------------------------------------------- 22/11 (C3) : « noté » dans un compte rendu de lecture

def test_a_reading_request_keeps_a_reply_that_uses_the_word_note(tmp_path, monkeypatch):
    clovis, events, _, _, _ = make(tmp_path)
    reply = "La conversation est notée comme urgente par Léo, il attend ta réponse."
    ListPhone(monkeypatch)   # 1.44 (R2) : le tour lit vraiment (un tour sans lecture ni outil devient SOFT_NOTE)
    count_calls(monkeypatch, [tool_call("read_screen"), {"role": "assistant", "content": reply}])
    clovis.handle("relis la conversation et donne-moi ton avis")
    assert final_reply(events) == reply


def test_a_note_request_without_a_tool_is_still_replaced(tmp_path, monkeypatch):
    clovis, events, _, store, _ = make(tmp_path)
    count_calls(monkeypatch, [{"role": "assistant", "content": "C'est noté."}, {"role": "assistant", "content": "C'est noté."}])
    clovis.handle("note que le rendez-vous est jeudi")
    assert store.entries() == [] and final_reply(events) == note_claim.DEFAULT_REPLY


def test_a_bare_yes_after_an_offer_to_note_keeps_the_guard(tmp_path, monkeypatch):
    """Relecture 22/11 : « oui » à « je le note ? » puis « c'est noté » sans outil reste remplacé."""
    clovis, events, _, store, _ = make(tmp_path)
    count_calls(monkeypatch, [{"role": "assistant", "content": "C'est noté."}, {"role": "assistant", "content": "C'est noté."}])
    clovis.handle("oui")
    assert store.entries() == [] and final_reply(events) == note_claim.DEFAULT_REPLY


def test_an_empty_request_keeps_the_whole_guard():
    assert note_claim.request_is_about_saving("") is True
    assert note_claim.request_is_about_saving("relis la conversation") is False


# ---------------------------------------------------------------- 1.44, lot A (règles pures)

@pytest.mark.parametrize("text", ["C'est retenu.", "Je l'ai retenu.", "Je m'en souviendrai.", "Je m'en rappellerai.",
                                  "Je l'ai inscrit.", "Je l'ai mémorisé.", "Je l'ai bien retenu !"])
def test_claims_first_person_retenu_souviendrai(text):
    assert note_claim.claims_saved(text) is True


@pytest.mark.parametrize("text", ["Je ne m'en souviendrai pas.", "Je ne l'ai pas retenu.", "Ce n'est pas retenu.",
                                  "Non, je ne m'en rappellerai pas."])
def test_not_claimed_when_negated(text):
    assert note_claim.claims_saved(text) is False


@pytest.mark.parametrize("text", ["Tu es inscrit au cours de 10 h.", "Il a retenu la leçon.",
                                  "Le mot de passe est mémorisé par le navigateur.", "Tu es inscrit à l'agenda."])
def test_agenda_reading_report_not_claimed(text):
    assert note_claim.claims_saved(text) is False


def test_new_phrases_exist_for_both_stores():
    assert note_claim.SOFT_NOTE == "Compris. Je ne l'ai pas noté : dis « note » si tu veux le garder."
    assert note_claim.NOT_SAVED["pas_demande"] == "Je ne l'ai pas noté : dis « note » si tu veux le garder."
    assert note_claim.REMIND_NOT_SAVED["pas_demande"] == (
        "Je n'ai rien programmé : dis « rappelle-moi » si tu veux un rappel.")
    assert "pas pu le relire" in note_claim.NOT_SAVED["relecture"]
    assert "pas pu le relire" in note_claim.REMIND_NOT_SAVED["relecture"]
    assert note_claim.remind_not_saved("pas_demande") == note_claim.REMIND_NOT_SAVED["pas_demande"]


def test_scope_reminder_promise_never_skipped():
    for read in (False, True):
        assert note_claim.scope("Je te le rappellerai demain matin.", "", "", False, False, read) == (
            note_claim.REMIND_DEFAULT)


def test_scope_read_turn_skipped():
    assert note_claim.scope("C'est noté, voici ta liste.", "", "", False, False, True) == note_claim.SKIP


def test_scope_no_read_note_claim_soft():
    assert note_claim.scope("C'est noté.", "", "", False, False, False) == note_claim.SOFT_NOTE
    assert note_claim.scope("Je m'en souviendrai.", "", "", False, False, False) == note_claim.SOFT_NOTE


def test_scope_capture_enregistree_kept():
    for read in (False, True):
        assert note_claim.scope("Capture enregistrée.", "", "", False, False, read) == note_claim.SKIP


def test_scope_full_when_a_tool_result_a_save_request_or_a_bare_yes():
    for note, remind, about, bare in (("ok", "", False, False), ("", "heure", False, False),
                                      ("", "", True, False), ("", "", False, True)):
        assert note_claim.scope("C'est noté.", note, remind, about, bare, False) == note_claim.FULL
        assert note_claim.scope("Je te le rappellerai.", note, remind, about, bare, False) == note_claim.FULL


def test_scope_plain_reply_is_skipped():
    assert note_claim.scope("Il fait beau.", "", "", False, False, False) == note_claim.SKIP


def test_asks_to_save_correction_words_match_notes():
    assert note_claim.CORRECTION_WORDS == notes._CORRECTIONS
    assert note_claim.asks_to_save("Non, plutôt à 16 h") is True
    assert note_claim.asks_to_save("note le lait") is True
    assert note_claim.asks_to_save("rappelle-moi demain") is True


def test_asks_to_save_refuses_a_plain_statement_and_a_bare_yes():
    assert note_claim.asks_to_save("demain je suis chez le dentiste") is False
    assert note_claim.asks_to_save("oui") is False
    assert note_claim.asks_to_save("lait et pain") is False


def test_asks_to_save_empty_request_is_doubt():
    assert note_claim.asks_to_save("") is True


# ---------------------------------------------------------------- 1.44, reprise après relectures

def test_a_cut_reminder_is_kept_in_the_tally_and_never_hidden_by_a_note_success(tmp_path, monkeypatch):
    from clovis import reminders
    from tests.test_budget import Clock
    ListPhone(monkeypatch)
    clovis, events, _, store, _ = make(tmp_path)
    clovis._reminders = reminders.Reminders(tmp_path / "data" / reminders.FILE_NAME,
                                            lambda: {"reminders_mode": "off"}, Clock())
    say(monkeypatch, clovis, "ajoute du lait aux courses et rappelle-moi dans 10 minutes d'appeler le garage",
        [notes_call("n1", action="add_item", name="courses", text="lait"),
         notes_call("n2", action="remind", text="appeler le garage"),
         {"role": "assistant", "content": "C'est noté, avec un rappel dans 10 minutes."}])
    reply = final_reply(events)
    assert reply.startswith(note_claim.PARTIAL_NOTE) and "coupés" in reply and "10 minutes" not in reply


@pytest.mark.parametrize("reply", [
    "Léo a noté ton adresse et demande si samedi te va.", "Ta réservation est notée pour 20 h, d'après le message."])
def test_scope_third_party_or_report_wording_is_kept(reply):
    for read in (False, True):
        assert note_claim.scope(reply, "", "", False, False, read) == note_claim.SKIP


def test_scope_report_of_an_existing_reminder_after_a_read_is_kept():
    assert note_claim.scope("Tu as créé un rappel dans Keep hier.", "", "", False, False, True) == note_claim.SKIP


@pytest.mark.parametrize("reply", ["Oui, c'est programmé pour 7 h.", "C'est lancé, je te préviendrai quand c'est fini.",
                                   "Demain dentiste à 10 h. Je te rappelle ton appel avec Paul à 14 h."])
def test_scope_read_turn_keeps_reports_and_present_tense(reply):
    assert note_claim.scope(reply, "", "", False, False, True) == note_claim.SKIP


def test_scope_read_turn_still_replaces_a_first_person_promise():
    assert note_claim.scope("Je te le rappellerai demain.", "", "", False, False, True) == note_claim.REMIND_DEFAULT


def test_scope_own_note_wordings_still_soft():
    for reply in ("Noté, bon courage !", "J'ai noté ton rendez-vous.", "C'est bien noté."):
        assert note_claim.scope(reply, "", "", False, False, False) == note_claim.SOFT_NOTE


def test_fixed_phrases_invite_a_reply_the_write_rule_accepts():
    for sentence in (note_claim.NOT_SAVED["hors_demande"], note_claim.NOT_SAVED["nom_hors_demande"],
                     note_claim.DEFAULT_REPLY, note_claim.REMIND_NOT_SAVED["hors_demande"]):
        assert "« note" in sentence or "« rappelle-moi" in sentence


def test_readback_phrase_is_neutral_for_deletions():
    assert "noté" not in note_claim.NOT_SAVED["relecture"]
