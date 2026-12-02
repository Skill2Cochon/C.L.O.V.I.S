"""1.58 reprise : un test par correction de la relecture (D1, G1/D2, D3, D4, D6)."""
from __future__ import annotations

from clovis import own_requests, routine_voice as voice
import pytest

from clovis import agent_routines as ar
from tests.test_agent_routines import Env, env, refused  # noqa: F401  (agent réel, bureau réel, carte simulée)


def test_delete_needs_the_word_routine_after_the_verb():
    assert voice.asked_verb("delete", "supprime la routine du soir")
    assert voice.asked_verb("delete", "efface ma routine bonne soirée")
    for text in ("modifie la routine bonne soirée, retire la lampe", "dans la routine bonne soirée enlève le volume",
                 "dans la routine bonne soirée efface le texte", "retire le salut de la routine bonne soirée"):
        assert not voice.asked_verb("delete", text)


def test_update_still_accepts_retire():
    assert voice.asked_verb("update", "retire la lampe de la routine bonne soirée")


def test_own_request_marks_a_turn_that_read():
    class A:
        _from_user, _source, _exchange, _asked_at = True, "voix", "e1", 1.0
        _own_requests: tuple = ()
        _read_data, _third_party = True, False
        def _clock(self): return 1.0
    a = A()
    own_requests.record(a, "lis la note de ma nouvelle routine")
    assert a._own_requests[0].tainted is True
    a2 = A(); a2._read_data = False
    own_requests.record(a2, "crée une routine")
    assert a2._own_requests[0].tainted is False


def test_d1_words_of_a_turn_that_read_cannot_write_next_turn(env):
    env.ask("fais-le")
    env.agent._own_requests = own_requests.add((), own_requests.OwnRequest(
        env.agent._clock(), "voix", "lis la note de ma nouvelle routine du soir", "e0", True), env.agent._clock())
    result = env.run(action="create", name="soir", steps=[{"type": "agenda_jour"}])
    assert result == refused("nom_hors_demande")
    assert env.desk.find_by_name("soir") is None


def test_d1_clean_earlier_request_still_works(env):
    env.ask("fais-le", earlier=[("crée une routine soir", 20)])
    assert env.run(action="create", name="soir", steps=[{"type": "agenda_jour"}]).startswith("Fait.")


def test_d3_update_of_intact_bonjour_points_to_the_setting(env):
    env.ask("modifie la routine bonjour : salue-moi")
    assert env.run(action="update", name="bonjour", steps=[{"type": "saluer"}]) == refused("reglage")


def test_d4_declined_cards_count_as_refusals(env):
    env.answer = False
    env.ask("crée une routine bonne soirée qui allume la lampe")
    args = dict(action="create", name="bonne soirée", steps=[{"type": "lampe", "etat": "on"}])
    for _ in range(ar.REFUSAL_TRIES):
        env.run(**args)
    assert env.run(**args) == refused("trop_essais")
    assert len(env.cards) == ar.REFUSAL_TRIES


def test_d6_tool_not_offered_when_the_engine_is_off(env):
    env.ask("crée une routine bonne soirée")
    assert ar.offered(env.agent)
    env.config["routines_mode"] = "off"
    assert not ar.offered(env.agent)


def test_d5_a_dropped_routine_leaves_a_bad_copy(tmp_path):
    import json
    from clovis import routines
    config = {"copilot": "off"}
    desk = routines.RoutineDesk(tmp_path / "routines.json", lambda: config)
    data = json.loads((tmp_path / "routines.json").read_text(encoding="utf-8"))
    data["routines"].append({"id": "r9", "nom": "cassée"})   # invalide : écartée seule
    raw = json.dumps(data, ensure_ascii=False)
    (tmp_path / "routines.json").write_text(raw, encoding="utf-8")
    routines.RoutineDesk(tmp_path / "routines.json", lambda: config)
    assert (tmp_path / "routines.json.bad").read_text(encoding="utf-8") == raw
    assert desk is not None
