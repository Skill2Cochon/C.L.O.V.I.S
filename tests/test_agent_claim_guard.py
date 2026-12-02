"""1.29, volet B : garde de la réponse finale de l'agent (relance unique, puis phrase fixe).

Faux téléphone, faux modèle, faux pont des accès : aucune action réelle. Textes inventés."""
import logging

from clovis import access_claim, llm, phone, phone_bridge, policy
from tests.test_access import Bridge, Phone, make_agent, screen, scripted, tool_call

CLAIM = {"role": "assistant", "content": "L'écran reste illisible pour moi."}
SEEN_SETTINGS = {"role": "assistant", "content": "Je vois Réglages."}


def replies(events):
    return [data["text"] for kind, data in events if kind == "reply"]


def last_user(call):
    return [m for m in call["messages"] if m.get("role") == "user"][-1]["content"]


class Reads:
    """Compte les lectures d'écran faites par le faux téléphone."""

    def __init__(self, monkeypatch, current):
        self.count = 0
        fake = Phone(monkeypatch, current)

        def read(token):
            self.count += 1
            return fake.read_screen(token)

        monkeypatch.setattr(phone, "read_screen", read)


def test_case_0112_retry_then_read_screen(monkeypatch):
    reads = Reads(monkeypatch, screen("com.android.settings", ("Réglages",)))
    seen = scripted(monkeypatch, [CLAIM, tool_call("read_screen"), SEEN_SETTINGS])
    clovis, events, _, _ = make_agent(monkeypatch, bridge=Bridge(missing=("battery",)))
    clovis.handle("qu'est-ce qu'il y a à l'écran")
    assert len(seen) == 3 and last_user(seen[1]) == access_claim.RETRY_NOTE
    assert replies(events) == ["Je vois Réglages."] and reads.count == 1


def test_repeated_claim_gives_the_fixed_reply(monkeypatch):
    Phone(monkeypatch, screen("org.exemple.notes"))
    seen = scripted(monkeypatch, [CLAIM, CLAIM])
    clovis, events, _, _ = make_agent(monkeypatch, bridge=Bridge(missing=("battery",)))
    clovis.handle("lis l'écran")
    assert len(seen) == 2 and replies(events) == [access_claim.FALLBACK_REPLY]


def test_off_topic_retry_is_said_as_is(monkeypatch):
    reads = Reads(monkeypatch, screen("org.exemple.notes"))
    seen = scripted(monkeypatch, [CLAIM, {"role": "assistant", "content": "Vous avez deux appels manqués."}])
    clovis, events, _, _ = make_agent(monkeypatch, bridge=Bridge(missing=("battery",)))
    clovis.handle("des appels ?")
    assert len(seen) == 2 and replies(events) == ["Vous avez deux appels manqués."] and reads.count == 0


def test_termux_has_no_guard(monkeypatch):
    Phone(monkeypatch, screen("org.exemple.notes"))
    seen = scripted(monkeypatch, [CLAIM])
    clovis, events, _, _ = make_agent(monkeypatch, backend=policy.PHONE_TERMUX, bridge=Bridge(missing=("battery",)))
    clovis.handle("lis l'écran")
    assert len(seen) == 1 and replies(events) == [CLAIM["content"]]


def test_failed_read_screen_in_the_turn_keeps_the_reply(monkeypatch):
    Phone(monkeypatch, phone.PhoneError("x"))
    seen = scripted(monkeypatch, [tool_call("read_screen"), {"role": "assistant", "content": "L'écran reste illisible."}])
    clovis, events, _, _ = make_agent(monkeypatch, bridge=Bridge(missing=("battery",)))
    clovis.handle("lis l'écran")
    assert len(seen) == 2 and replies(events) == ["L'écran reste illisible."]
    assert not any(access_claim.RETRY_NOTE in str(m.get("content")) for call in seen for m in call["messages"])


def test_refused_sms_in_the_turn_keeps_the_reply(monkeypatch):
    Phone(monkeypatch, screen("org.exemple.notes"))

    def refused(number, text):
        raise phone_bridge.BridgeError(phone_bridge.PERMISSION_MESSAGE % "Envoi de SMS", 403, "permission",
                                       "sms_send", "send_sms")

    monkeypatch.setattr(phone, "send_sms", refused)
    seen = scripted(monkeypatch, [tool_call("send_sms", number="0470000000", text="ok"),
                                  {"role": "assistant", "content": "Je n'ai pas accès à l'écran."}])
    clovis, events, _, _ = make_agent(monkeypatch, nag="off", bridge=Bridge(missing=("battery",)))
    clovis.handle("envoie ok au 0470000000")
    assert len(seen) == 2 and replies(events) == ["Je n'ai pas accès à l'écran."]


def test_really_missing_contacts_keeps_the_reply(monkeypatch):
    Phone(monkeypatch, screen("org.exemple.notes"))
    text = "Il me manque l'accès à l'écran et aux contacts."
    seen = scripted(monkeypatch, [{"role": "assistant", "content": text}])
    clovis, events, _, _ = make_agent(monkeypatch, bridge=Bridge(missing=("contacts",)))
    clovis.handle("appelle Zorbanette")
    assert len(seen) == 1 and replies(events) == [text]


def test_copilot_turn_has_no_guard(monkeypatch):
    Phone(monkeypatch, screen("org.exemple.notes"))
    seen = scripted(monkeypatch, [CLAIM])
    clovis, events, _, _ = make_agent(monkeypatch, bridge=Bridge(missing=("battery",)))
    monkeypatch.setattr(clovis, "_briefing_alive", lambda: True)
    clovis.handle("lis l'écran")
    assert len(seen) == 1 and replies(events) == [CLAIM["content"]]


def test_one_retry_per_request_reset_on_the_next(monkeypatch):
    Phone(monkeypatch, screen("org.exemple.notes"))
    hello = {"role": "assistant", "content": "Bonjour."}
    seen = scripted(monkeypatch, [CLAIM, hello, CLAIM, hello])
    clovis, events, _, _ = make_agent(monkeypatch, bridge=Bridge(missing=("battery",)))
    clovis.handle("lis l'écran")
    clovis.handle("et maintenant ?")
    assert len(seen) == 4 and replies(events) == ["Bonjour.", "Bonjour."]
    assert last_user(seen[1]) == access_claim.RETRY_NOTE and last_user(seen[3]) == access_claim.RETRY_NOTE


def test_retry_costs_no_budget_and_is_not_a_record(monkeypatch):
    Phone(monkeypatch, screen("com.android.settings", ("Réglages",)))
    scripted(monkeypatch, [CLAIM, tool_call("read_screen"), SEEN_SETTINGS])
    clovis, events, _, _ = make_agent(monkeypatch, bridge=Bridge(missing=("battery",)))
    clovis.handle("lis l'écran")
    assert len(clovis._records) == 1 and clovis._records[0].key.startswith("read_screen")
    assert [g.tool for g in clovis._gestures] == ["read_screen"]
    assert policy.budget_used(clovis._records) == 1


def test_logger_lines_have_no_reply_text(monkeypatch, caplog):
    Phone(monkeypatch, screen("org.exemple.notes"))
    scripted(monkeypatch, [CLAIM, CLAIM])
    clovis, _, _, _ = make_agent(monkeypatch, bridge=Bridge(missing=("battery",)))
    with caplog.at_level(logging.INFO, logger="clovis.agent"):
        clovis.handle("lis l'écran")
    lines = [r.getMessage() for r in caplog.records if r.name == "clovis.agent"]
    assert "accès : réponse démentie par l'état (relance)" in lines
    assert "accès : réponse démentie par l'état (réponse remplacée)" in lines
    assert not any("illisible pour moi" in line for line in lines)


def test_tool_history_error_after_retry_keeps_the_request(monkeypatch):
    """Relecture 2, défaut 1 : après la relance, un 400 « tool » aplatit le tour ; la demande doit rester."""
    Phone(monkeypatch, screen("com.android.settings", ("Réglages",)))
    queue = [CLAIM, tool_call("read_screen"), llm.LLMError("DeepSeek a répondu 400 : tool"), SEEN_SETTINGS]
    seen = []

    def fake_chat(api_key, messages, tools, model=llm.DEFAULT_MODEL):
        seen.append({"messages": messages})
        reply = queue.pop(0) if queue else {"role": "assistant", "content": "Terminé."}
        if isinstance(reply, Exception):
            raise reply
        return reply

    monkeypatch.setattr(llm, "chat", fake_chat)
    clovis, events, _, _ = make_agent(monkeypatch, bridge=Bridge(missing=("battery",)))
    clovis.handle("DEMANDE-X qu'est-ce qu'il y a à l'écran")
    users = [str(m.get("content")) for m in seen[-1]["messages"] if m.get("role") == "user"]
    assert len(seen) == 4 and any("DEMANDE-X" in text for text in users)
    assert replies(events) == ["Je vois Réglages."]


def test_correct_negated_reply_is_said_as_is(monkeypatch):
    """Relecture 2, défaut 2 : une réponse juste qui nie le manque n'est ni relancée ni remplacée."""
    Phone(monkeypatch, screen("org.exemple.notes"))
    text = "L'accès à l'écran n'est pas coupé, il est accordé."
    seen = scripted(monkeypatch, [{"role": "assistant", "content": text}])
    clovis, events, _, _ = make_agent(monkeypatch, bridge=Bridge(missing=("battery",)))
    clovis.handle("tu as accès à l'écran ?")
    assert len(seen) == 1 and replies(events) == [text]


def test_other_wording_of_the_old_belief_is_retried(monkeypatch):
    """Relecture 2, défaut 3 : une autre forme de la vieille croyance déclenche aussi la relance."""
    Phone(monkeypatch, screen("com.android.settings", ("Réglages",)))
    claim = {"role": "assistant", "content": "Je n'ai pas accès aux appels ni à l'écran."}
    seen = scripted(monkeypatch, [claim, tool_call("read_screen"), SEEN_SETTINGS])
    clovis, events, _, _ = make_agent(monkeypatch, bridge=Bridge(missing=("battery",)))
    clovis.handle("qu'est-ce qu'il y a à l'écran")
    assert len(seen) == 3 and last_user(seen[1]) == access_claim.RETRY_NOTE
    assert replies(events) == ["Je vois Réglages."]


# ---------------------------------------------------------------- 1.44, lot D : bilan du tour et portée de la garde

def _notes_turn(tmp_path, monkeypatch, request, script):
    """Un tour avec le vrai outil notes (faux modèle) ; rend les réponses dites et le nombre d'appels au modèle."""
    from tests.test_budget import ListPhone
    from tests.test_notes import make, scripted as notes_scripted
    ListPhone(monkeypatch)
    clovis, events, _, _, _ = make(tmp_path)
    seen = []
    notes_scripted(monkeypatch, script, seen)
    clovis.handle(request)
    return replies(events), len(seen), clovis


def _call(call_id, **args):
    from tests.test_notes import notes_call
    return notes_call(call_id, **args)


def _say(text):
    return {"role": "assistant", "content": text}


def test_refused_then_other_note_ok_reply_is_partial(tmp_path, monkeypatch):
    from clovis import note_claim
    said, _, _ = _notes_turn(tmp_path, monkeypatch, "note plombier appeler jeudi", [
        _call("n1", action="write_note", name="plombier", text="inventé totalement autre chose"),
        _call("n2", action="write_note", name="plombier", text="appeler jeudi"), _say("C'est noté.")])
    assert len(said) == 1 and said[0].startswith(note_claim.PARTIAL_SOME_NOTE) and said[0] != "C'est noté."


def test_first_note_ok_second_refused_says_partial(tmp_path, monkeypatch):
    from clovis import note_claim
    said, _, _ = _notes_turn(tmp_path, monkeypatch, "note plombier appeler jeudi", [
        _call("n1", action="write_note", name="plombier", text="appeler jeudi"),
        _call("n2", action="write_note", name="garage", text="inventé totalement autre chose"), _say("C'est noté.")])
    assert len(said) == 1 and said[0].startswith(note_claim.PARTIAL_SOME_NOTE)
    assert not said[0].startswith("Je n'ai rien noté")


def test_double_add_item_reply_kept(tmp_path, monkeypatch):
    said, _, _ = _notes_turn(tmp_path, monkeypatch, "ajoute lait à ma liste courses", [
        _call("n1", action="add_item", name="courses", text="lait"),
        _call("n2", action="add_item", name="courses", text="lait"), _say("C'est noté, le lait est dans la liste.")])
    assert said == ["C'est noté, le lait est dans la liste."]


def test_c3_long_claim_no_read_is_soft(tmp_path, monkeypatch):
    from clovis import note_claim
    said, calls, _ = _notes_turn(tmp_path, monkeypatch, "demain je suis chez le dentiste", [
        _say("C'est noté, je m'en souviendrai pour demain.")])
    assert said == [note_claim.SOFT_NOTE]
    assert calls == 1   # aucune relance : un seul appel au modèle (test_c3_no_retry_no_model_call)


def test_c3_reminder_promise_always_guarded(tmp_path, monkeypatch):
    from clovis import note_claim
    said, calls, _ = _notes_turn(tmp_path, monkeypatch, "demain matin je vois le dentiste", [
        _say("Très bien, je te le rappellerai demain matin.")])
    assert said == [note_claim.REMIND_DEFAULT] and calls == 1


def test_c3_reminder_promise_guarded_even_after_a_read(tmp_path, monkeypatch):
    from clovis import note_claim
    said, _, _ = _notes_turn(tmp_path, monkeypatch, "montre ce que j'ai", [
        _call("n1", action="list"), _say("Tu as une note. Je te le rappellerai demain matin.")])
    assert said == [note_claim.REMIND_DEFAULT]


def test_c3_tool_report_enregistre_unchanged(tmp_path, monkeypatch):
    said, _, _ = _notes_turn(tmp_path, monkeypatch, "montre ce que j'ai", [
        _call("n1", action="list"), _say("Capture enregistrée.")])
    assert said == ["Capture enregistrée."]


def test_c3_reading_report_unchanged(tmp_path, monkeypatch):
    said, _, _ = _notes_turn(tmp_path, monkeypatch, "qu'est-ce que j'ai de noté", [
        _call("n1", action="list"), _say("Rien de noté pour demain.")])
    assert said == ["Rien de noté pour demain."]


def test_c3_agenda_reading_not_replaced_by_nothing_noted(tmp_path, monkeypatch):
    said, calls, _ = _notes_turn(tmp_path, monkeypatch, "c'est quoi mon agenda", [
        _say("Tu es inscrit au cours de 10 h demain.")])
    assert said == ["Tu es inscrit au cours de 10 h demain."] and calls == 1


def test_c3_no_retry_no_model_call(tmp_path, monkeypatch):
    said, calls, clovis = _notes_turn(tmp_path, monkeypatch, "demain je suis chez le dentiste", [
        _say("C'est retenu."), _say("autre")])
    assert calls == 1 and len(said) == 1 and not clovis._claim_retried


def test_bilan_line_has_numbers_only(tmp_path, monkeypatch, caplog):
    with caplog.at_level(logging.INFO, logger="clovis.agent"):
        _notes_turn(tmp_path, monkeypatch, "note plombier appeler jeudi", [
            _call("n1", action="write_note", name="plombier", text="appeler jeudi"), _say("C'est noté.")])
    lines = [r.getMessage() for r in caplog.records if "bilan tour" in r.getMessage()]
    assert len(lines) == 1 and "réussites 1, échec ouvert aucun, réponse remplacée non" in lines[0]
    assert "plombier" not in lines[0] and "jeudi" not in lines[0]
