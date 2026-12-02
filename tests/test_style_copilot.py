"""1.35 : le style dans les propositions du copilote (D7, I6). Faux modèle, textes inventés."""
import json

from clovis import agent_style, copilot_analysis as ca, llm, style, style_store
from tests.test_copilot import make_briefing

SLANG = ["wesh frr t'es où", "wesh j'arrive ouiii", "ok frr à ce soir 😂", "wesh tkt 😂", "j'arrive frr 🔥"]
CONFIG = {"deepseek_key": "k"}


def batch_of(texts=SLANG):
    return style.Batch(tuple(texts), "ami", "register", style.profile(texts))


def answer(proposals):
    return json.dumps({"ignore": False, "category": "rdv", "urgency": "normal", "summary": "Marie propose demain.",
                       "proposals": proposals})


class Model:
    def __init__(self, monkeypatch, proposals):
        self.calls = []
        self.proposals = proposals
        monkeypatch.setattr(llm, "chat_json_config", self.chat)

    def chat(self, config, messages, max_tokens=600):
        self.calls.append(messages)
        return answer(self.proposals)


def test_style_block_comes_after_the_data_and_only_with_examples(monkeypatch):
    model = Model(monkeypatch, ["wesh ok frr"])
    brief = make_briefing(texts=("Dispo demain ?",))
    ca.analyze(CONFIG, brief, ca.empty_investigation(), None, batch_of())
    system, user = model.calls[0][0]["content"], model.calls[0][1]["content"]
    assert user.index("<<<FIN-") < user.index("<<<STYLE-") and "wesh frr t'es où" in user
    assert "Le style de l'utilisateur prime sur le ton du message reçu" in system and "{nonce}" not in system
    plain = Model(monkeypatch, ["Oui, avec plaisir."])
    ca.analyze(CONFIG, brief, ca.empty_investigation(), None, None)
    ca.analyze(CONFIG, brief, ca.empty_investigation(), None, style.Batch())
    for call in plain.calls:
        assert "STYLE" not in call[0]["content"] and "STYLE" not in call[1]["content"]


def test_prompt_without_a_lot_is_the_one_from_before(monkeypatch):
    brief = make_briefing(texts=("Dispo demain ?",))
    before = ca.build_messages(brief, ca.empty_investigation(), "abcd1234", "lundi")
    assert before == ca.build_messages(brief, ca.empty_investigation(), "abcd1234", "lundi", style_block="")


def test_profile_mode_sends_no_example(monkeypatch):
    model = Model(monkeypatch, ["wesh ok frr"])
    ca.analyze({**CONFIG, "style_mode": "profil"}, make_briefing(), ca.empty_investigation(), None, batch_of())
    user = model.calls[0][1]["content"]
    assert "Profil :" in user and not any(example in user for example in SLANG)


def test_style_off_adds_nothing(monkeypatch):
    model = Model(monkeypatch, ["Oui, avec plaisir."])
    result = ca.analyze({**CONFIG, "style_mode": "off"}, make_briefing(), ca.empty_investigation(), None, batch_of())
    assert "STYLE" not in model.calls[0][1]["content"] and result.proposals == ("Oui, avec plaisir.",)


def test_proposals_that_fail_the_guard_are_removed_with_no_second_call(monkeypatch):
    model = Model(monkeypatch, ["wesh ok frr", "Je serais ravi de venir demain", "wesh à 19h frr"])
    result = ca.analyze(CONFIG, make_briefing(texts=("Dispo demain ?",)), ca.empty_investigation(), None, batch_of())
    assert result.proposals == ("wesh ok frr",) and len(model.calls) == 1
    copy = Model(monkeypatch, ["wesh j'arrive ouiii", "wesh ouiii frr"])
    kept = ca.analyze(CONFIG, make_briefing(texts=("Dispo demain ?",)), ca.empty_investigation(), None, batch_of())
    assert kept.proposals == ("wesh ouiii frr",) and len(copy.calls) == 1


def test_a_time_taken_from_the_received_message_is_allowed(monkeypatch):
    Model(monkeypatch, ["wesh ok pour 15h frr"])
    result = ca.analyze(CONFIG, make_briefing(texts=("On se voit à 15h ?",)), ca.empty_investigation(), None, batch_of())
    assert result.proposals == ("wesh ok pour 15h frr",)


def test_job_batch_follows_the_person_and_never_asks(tmp_path):
    store = style_store.StyleStore(tmp_path / "style.json", dict)
    for text in SLANG:
        store.add("inconnu", text, "sms")
    brief = make_briefing(sender="Marie", number="+32471556677", digits="471556677", package="com.whatsapp")
    batch = agent_style.job_batch(store, {}, brief, [])
    assert batch is not None and batch.register == "inconnu" and not batch.ask and len(batch.examples) == 5
    book = [{"name": "Marie", "number": "+32471556677"}]
    again = agent_style.job_batch(store, {}, brief, book)   # au carnet, sans registre : lot « inconnu », sans question
    assert again is not None and not again.ask
    assert agent_style.job_batch(None, {}, brief, []) is None
    off = style_store.StyleStore(tmp_path / "style.json", lambda: {"style_mode": "off"})
    assert agent_style.job_batch(off, {}, brief, []) is None
    empty = style_store.StyleStore(tmp_path / "vide.json", dict)
    assert agent_style.job_batch(empty, {}, brief, []) is None
