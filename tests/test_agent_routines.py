"""1.58 : l'outil `routine` du modèle (créer, modifier, allumer, éteindre, supprimer une routine à la voix). Aucun réseau.

Ce qui est prouvé : porte lexicale, gardes dans l'ordre du contrat, carte d'accord pour tout effet sur le téléphone (même en
`never`), une écriture par tour, aucun nom, phrase ni texte dans un journal."""
import json
import logging

import pytest

from clovis import agent as agent_module
from clovis import (agent_cards, agent_drive, agent_loop, agent_routines as ar, agent_tools, intro, journal, own_requests,
                    policy, routine_rules, routines, server)
from tests import notif_harness as nh

NAME, PHRASE, TEXT = "zorglub", "pingouin", "tartempion"
SOIREE = "crée une routine bonne soirée qui allume la lampe"


class Env:
    def __init__(self, tmp_path):
        self.config = {"copilot": "off", "confirm_mode": policy.CONFIRM_NEVER}
        self.agent = agent_module.Agent(lambda: self.config, lambda kind, data: None)
        self.desk = routines.RoutineDesk(tmp_path / "routines.json", lambda: self.config)
        self.agent._routines = self.desk
        self.cards, self.answer, self.logs, self.masks, self.events = [], None, [], [], []
        self.agent._confirm = self._confirm
        self.agent._log = lambda kind, **fields: self.logs.append((kind, fields))
        self.agent._mask_request = lambda marker: self.masks.append(marker)
        self.agent._emit = lambda kind, data: self.events.append((kind, data))
        self.turn = 0

    def _confirm(self, reason, summary, disk_summary=None):
        self.cards.append((reason, summary, disk_summary))
        return self.answer

    def ask(self, text, earlier=(), new_turn=True):
        """Pose la demande du tour (nouvel échange) et, si besoin, des demandes d'avant (texte, âge en secondes)."""
        agent = self.agent
        if new_turn:
            self.turn += 1
        agent._exchange, agent._request_text, agent._source, agent._from_user = "e%d" % self.turn, text, "page", True
        agent._read_data = agent._third_party = agent._notes_read = False
        agent._own_requests = tuple(own_requests.OwnRequest(agent._clock() - age, "voix", old, "old%d" % i)
                                    for i, (old, age) in enumerate(earlier))
        return agent

    def run(self, **args):
        return ar.run(self.agent, args)

    def save(self, name="bonne soirée", steps=None, phrases=None, active=True):
        raw = {"id": "", "nom": name, "livree": False, "actif": active,
               "declencheur": {"type": "phrase", "phrases": phrases or [name]}, "conditions": {},
               "actions": steps or [{"type": "saluer"}]}
        status, body = self.desk.save(raw)
        assert status == 200, body
        return body["id"]


@pytest.fixture
def env(tmp_path):
    return Env(tmp_path)


def written(env, name="bonne soirée"):
    return env.desk.find_by_name(name)


def refused(key):
    return ar.REFUSALS[key]


# ---------------------------------------------------------------- porte et réglage
def test_default_is_on_and_off_removes_the_tool(env):
    assert policy.setting({}, "routines_voice") == "on" and policy.setting({"routines_voice": "zzz"}, "routines_voice") == "on"
    env.ask(SOIREE)
    assert ar.tools(env.agent) == [ar.TOOL] and ar.TOOL in agent_loop.tools(env.agent)
    env.config["routines_voice"] = "off"
    assert ar.tools(env.agent) == [] and ar.TOOL not in agent_loop.tools(env.agent)


def test_the_declaration_is_short_and_closed_to_the_known_types():
    function = ar.TOOL["function"]
    assert function["name"] == "routine" and len(function["description"]) <= 220
    assert function["parameters"]["required"] == ["action"]
    assert function["parameters"]["properties"]["action"]["enum"] == ["list", "create", "update", "enable", "disable", "delete"]
    assert len(json.dumps(ar.TOOL, ensure_ascii=False, sort_keys=True)) <= 1000
    for kind in routine_rules.ALLOWED_ACTIONS:
        assert kind in function["description"]


def test_tool_absent_without_routine_word(env):
    env.ask("quelle heure est-il")
    assert ar.tools(env.agent) == [] and ar.TOOL not in agent_loop.tools(env.agent) and not ar.offered(env.agent)
    env.ask(SOIREE)
    env.agent._routines = None
    assert ar.tools(env.agent) == []
    env.agent._routines = env.desk
    env.agent._from_user = False
    assert ar.tools(env.agent) == []
    assert agent_tools.dispatch(env.agent, "routine", {"action": "list"}, "") == "Erreur : outil inconnu (routine)."


def test_tool_offered_from_an_own_request_within_three_minutes(env):
    env.ask("bonne soirée", earlier=[("crée une routine", 60)])
    assert ar.offered(env.agent)
    env.ask("bonne soirée", earlier=[("crée une routine", 400)])
    assert not ar.offered(env.agent)
    env.ask("bonne soirée", earlier=[("laisse tomber", 10), ("crée une routine", 60)])   # l'annulation coupe les plus anciennes
    assert not ar.offered(env.agent)
    env.ask("bonne soirée")
    env.agent._own_requests = (own_requests.OwnRequest(env.agent._clock() - 5, "copilote", "une routine", "old"),)
    assert not ar.offered(env.agent)   # seules les sources de l'utilisateur comptent


# ---------------------------------------------------------------- écriture et carte
def test_create_without_effect_writes_without_card(env):
    env.ask("crée une routine bonne soirée qui te salue")
    answer = env.run(action="create", name="bonne soirée", steps=[{"type": "saluer"}])
    assert answer.startswith("Fait. Réponds seulement : « Routine « bonne soirée » créée")
    routine = written(env)
    assert env.cards == [] and routine["actif"] is True and routine["livree"] is False
    assert routine["declencheur"]["phrases"] == ["bonne soirée"] and routine["conditions"]["jours"] == [1, 2, 3, 4, 5, 6, 7]


def test_create_with_effect_raises_a_card_even_in_confirm_never(env):
    assert env.config["confirm_mode"] == policy.CONFIRM_NEVER
    env.ask(SOIREE)
    answer = env.run(action="create", name="bonne soirée", steps=[{"type": "lampe", "etat": "on"}])
    assert answer.startswith("Fait.") and len(env.cards) == 1
    reason, summary, disk = env.cards[0]
    assert reason == "routine à effet" and summary == (
        "Créer la routine « bonne soirée », lancée par « bonne soirée » : lampe allumée")
    assert disk == "Routine à effet (1 actions : lampe)" and written(env) is not None


def test_update_with_effect_raises_a_card(env):
    env.save()
    env.ask("modifie la routine bonne soirée : allume la lampe")
    answer = env.run(action="update", name="bonne soirée", steps=[{"type": "lampe", "etat": "on"}])
    assert answer.startswith("Fait.") and len(env.cards) == 1 and env.cards[0][1].startswith("Modifier la routine")
    assert written(env)["actions"] == [{"type": "lampe", "etat": "on"}]
    assert written(env)["conditions"]["jours"] == [1, 2, 3, 4, 5, 6, 7]


def test_update_without_effect_has_no_card_and_a_noop_is_not_written(env):
    env.save()
    env.ask("modifie la routine bonne soirée : dis bonne nuit")
    assert env.run(action="update", name="bonne soirée", steps=[{"type": "dire", "texte": "bonne nuit"}]).startswith("Fait.")
    assert env.cards == []
    before = env.desk.listing()["rev"]
    env.ask("modifie la routine bonne soirée : dis bonne nuit")
    assert env.run(action="update", name="bonne soirée", steps=[{"type": "dire", "texte": "bonne nuit"}]) == ar.ERRORS["deja"]
    assert env.desk.listing()["rev"] == before


@pytest.mark.parametrize("verdict", [agent_cards.REFUSED, agent_cards.NO_ANSWER])
def test_refused_or_expired_card_writes_nothing(env, verdict):
    env.answer = verdict
    env.ask(SOIREE)
    assert env.run(action="create", name="bonne soirée", steps=[{"type": "lampe", "etat": "on"}]) == verdict
    assert written(env) is None and env.masks == [] and not env.agent._notes_read
    env.ask("modifie la routine bonne soirée : allume la lampe")
    env.save()
    assert env.run(action="update", name="bonne soirée", steps=[{"type": "lampe", "etat": "on"}]) == verdict
    assert written(env)["actions"] == [{"type": "saluer"}]


def test_card_disk_summary_has_no_content(env):
    env.ask("crée une routine zorglub qui dit tartempion et allume la lampe")
    env.run(action="create", name=NAME, steps=[{"type": "dire", "texte": TEXT}, {"type": "lampe", "etat": "on"}])
    _, summary, disk = env.cards[0]
    assert NAME in summary and TEXT in summary   # la carte dite à voix haute reprend les mots de l'utilisateur
    assert disk == "Routine à effet (2 actions : lampe)" and NAME not in disk and TEXT not in disk


# ---------------------------------------------------------------- les mots viennent de l'utilisateur
@pytest.mark.parametrize("args,key", [
    ({"name": "autre nom", "steps": [{"type": "saluer"}]}, "nom_hors_demande"),
    ({"name": "bonne soirée", "phrases": ["je rentre"], "steps": [{"type": "saluer"}]}, "phrase_hors_demande"),
    ({"name": "bonne soirée", "steps": [{"type": "dire", "texte": "texte inventé"}]}, "texte_hors_demande"),
    ({"name": "bonne soirée", "steps": [{"type": "minuteur", "secondes": 60, "libelle": "pâtes"}]}, "texte_hors_demande"),
])
def test_name_phrase_or_text_not_said_is_refused(env, args, key):
    env.ask("crée une routine bonne soirée qui dit bonjour la maison")
    assert env.run(action="create", **args) == refused(key)
    assert env.desk.listing()["routines"][-1]["id"] == "r3" and env.cards == []


def test_words_may_come_from_an_own_request_of_the_last_three_minutes(env):
    env.ask("crée une routine", earlier=[("elle s'appelle bonne soirée", 40), ("elle dit tartempion", 30)])
    answer = env.run(action="create", name="bonne soirée", steps=[{"type": "dire", "texte": "tartempion"}])
    assert answer.startswith("Fait.")
    env.ask("crée une routine", earlier=[("elle s'appelle autre soirée", 400)])
    assert env.run(action="create", name="autre soirée", steps=[{"type": "saluer"}]) == refused("nom_hors_demande")
    env.ask("crée une routine", earlier=[("laisse tomber", 5), ("elle s'appelle autre soirée", 30)])
    assert env.run(action="create", name="autre soirée", steps=[{"type": "saluer"}]) == refused("nom_hors_demande")


@pytest.mark.parametrize("mark", ["read_data", "third_party", "drive", "list_routines"])
def test_read_turn_cannot_write(env, mark):
    env.save()
    env.ask(SOIREE)
    if mark == "read_data":   # écran, notifications, pièce jointe, recall, note : tout ce qui marque `_read_data`
        env.agent._read_data = True
    elif mark == "third_party":
        env.agent._third_party = True
    elif mark == "drive":
        agent_drive.mark(env.agent)
    else:
        assert env.run(action="list").startswith("-")
    assert env.run(action="create", name="bonne soirée", steps=[{"type": "saluer"}]) == refused("lu")
    assert env.run(action="update", name="bonne soirée", steps=[{"type": "saluer"}]) == refused("lu")
    assert written(env)["actions"] == [{"type": "saluer"}] and env.cards == []


def test_list_marks_the_turn_read(env):
    env.save(phrases=["je rentre"], steps=[{"type": "lampe", "etat": "on"}])
    env.ask("quelles sont mes routines")
    answer = env.run(action="list")
    assert env.agent._read_data and env.agent._notes_read and env.cards == []
    assert "bonne soirée" in answer and "je rentre" in answer and "lampe allumée" in answer
    assert "bonjour" in answer and "livrée" in answer   # les routines livrées sont dites comme telles


# ---------------------------------------------------------------- effacer, allumer, éteindre
def test_delete_needs_verb_and_name_in_current_request(env):
    env.save()
    env.ask("la routine bonne soirée")
    assert env.run(action="delete", name="bonne soirée") == refused("verbe")
    env.ask("oui", earlier=[("supprime la routine bonne soirée", 20)])   # une demande d'avant ne suffit pas
    assert env.run(action="delete", name="bonne soirée") == refused("verbe")
    env.ask("supprime la routine")
    assert env.run(action="delete", name="bonne soirée") == refused("nom_hors_demande")
    env.ask("ne supprime pas la routine bonne soirée")
    assert env.run(action="delete", name="bonne soirée") == refused("verbe")
    assert written(env) is not None
    env.ask("supprime la routine bonne soirée")
    assert env.run(action="delete", name="bonne soirée") == "Fait. Réponds seulement : « Routine « bonne soirée » supprimée. »"
    assert written(env) is None and env.cards == []


def test_delivered_routine_is_not_deleted(env):
    env.ask("supprime la routine bonne nuit")
    assert env.run(action="delete", name="bonne nuit") == refused("livree")
    assert written(env, "bonne nuit") is not None


def test_enable_disable_need_verb_and_name(env):
    env.save(active=False)
    env.ask("la routine bonne soirée")
    assert env.run(action="enable", name="bonne soirée") == refused("verbe")
    env.ask("active la routine")
    assert env.run(action="enable", name="bonne soirée") == refused("nom_hors_demande")
    env.ask("active la routine bonne soirée")
    assert env.run(action="enable", name="bonne soirée") == "Fait. Réponds seulement : « Routine « bonne soirée » allumée. »"
    assert written(env)["actif"] is True and env.cards == []
    env.ask("active la routine bonne soirée")
    assert env.run(action="enable", name="bonne soirée") == ar.ERRORS["deja"]
    env.ask("active la routine bonne soirée")
    assert env.run(action="disable", name="bonne soirée") == refused("verbe")   # un verbe d'une autre action ne vaut pas
    env.ask("désactive la routine bonne soirée")
    assert env.run(action="disable", name="bonne soirée") == "Fait. Réponds seulement : « Routine « bonne soirée » éteinte. »"
    assert written(env)["actif"] is False
    env.ask("désactive la routine inconnue")
    assert env.run(action="disable", name="inconnue") == ar.ERRORS["introuvable"]


def test_pristine_bonjour_toggle_points_to_the_setting(env):
    env.ask("désactive la routine bonjour")
    assert env.run(action="disable", name="bonjour") == refused("reglage")
    env.ask("active la routine bonjour")
    assert env.run(action="enable", name="bonjour") == refused("reglage")
    assert written(env, "bonjour")["actif"] is True
    assert "réglages" in refused("reglage")


# ---------------------------------------------------------------- bornes et gardes de tour
def test_one_write_per_turn_and_two_refusals(env):
    env.ask(SOIREE)
    assert env.run(action="create", name="bonne soirée", steps=[{"type": "saluer"}]).startswith("Fait.")
    assert env.run(action="create", name="bonne soirée", steps=[{"type": "saluer"}]) == refused("un_par_tour")
    env.ask(SOIREE)   # nouvelle demande : deux refus au plus, puis plus rien
    for _ in range(2):
        assert env.run(action="create", name="nom absent", steps=[{"type": "saluer"}]) == refused("nom_hors_demande")
    assert env.run(action="create", name="bonne soirée", steps=[{"type": "saluer"}]) == refused("trop_essais")
    assert env.agent._routine_turn == (env.agent._exchange, 0, 3)   # (échange, écritures, refus) : le refus `trop_essais` compte aussi
    env.ask(SOIREE)   # le compteur repart avec la demande suivante
    assert env.run(action="create", name="nom absent", steps=[{"type": "saluer"}]) == refused("nom_hors_demande")


def test_system_request_and_copilot_refuse_writes(env):
    env.ask(SOIREE)
    env.agent._from_user = False
    assert env.run(action="create", name="bonne soirée", steps=[{"type": "saluer"}]) == refused("systeme")
    env.ask("")
    assert env.run(action="create", name="bonne soirée", steps=[{"type": "saluer"}]) == refused("systeme")
    env.ask(SOIREE)
    env.agent._briefing_alive = lambda: True
    assert env.run(action="create", name="bonne soirée", steps=[{"type": "saluer"}]) == refused("copilote")
    assert written(env) is None


def test_desk_codes_map_to_errors(env, monkeypatch):
    env.ask(SOIREE)
    cases = [((400, {"error": "nom de 1 à 30 caractères", "champ": "nom"}), "Erreur : nom de 1 à 30 caractères (nom)"),
             ((400, {"error": "phrase déjà prise par une autre routine", "champ": "declencheur.phrases"}), ar.ERRORS["prise"]),
             ((404, {"error": "inconnue"}), ar.ERRORS["introuvable"]),
             ((409, {"error": "plein"}), ar.ERRORS["plein"]),
             ((500, {"error": "ecriture"}), ar.ERRORS["ecriture"])]
    for reply, expected in cases:
        monkeypatch.setattr(env.desk, "save", lambda raw, reply=reply: reply)
        env.ask(SOIREE)
        assert env.run(action="create", name="bonne soirée", steps=[{"type": "saluer"}]) == expected
    assert set(ar.ERRORS) >= {"action", "trop_long", "introuvable", "invalide", "prise", "plein", "ecriture", "deja"}
    assert set(ar.REFUSALS) == {"systeme", "copilote", "lu", "verbe", "nom_hors_demande", "phrase_hors_demande",
                                "texte_hors_demande", "un_par_tour", "trop_essais", "livree", "reglage", "declencheur", "verrouille"}


def test_a_phrase_already_taken_is_an_error_not_a_write(env):
    env.ask("crée une routine bonne nuit qui te salue")
    answer = env.run(action="create", name="bonne nuit", steps=[{"type": "saluer"}])
    assert answer == ar.ERRORS["prise"] and len(env.desk.listing()["routines"]) == 3


def test_unknown_action_and_oversized_arguments(env):
    env.ask(SOIREE)
    assert env.run(action="zzz") == ar.ERRORS["action"] and env.run() == ar.ERRORS["action"]
    assert env.run(action="create", name="x" * 201) == ar.ERRORS["trop_long"]
    assert env.run(action="create", name="bonne soirée", steps=[{"type": "saluer"}] * 9) == ar.ERRORS["trop_long"]
    assert env.run(action="create", name="bonne soirée", phrases=["a b"] * 7) == ar.ERRORS["trop_long"]
    assert written(env) is None


def test_unknown_or_forbidden_step_type_is_refused(env):
    env.ask(SOIREE)
    for kind in ("sms", "appel", "ouvrir_app", "routine", "tap", "inconnu"):
        answer = env.run(action="create", name="bonne soirée", steps=[{"type": kind}])
        assert answer.startswith("Erreur :") and "(actions[0])" in answer, kind
        env.ask(SOIREE)
    assert written(env) is None and env.cards == []
    env.ask(SOIREE)
    assert env.run(action="create", name="bonne soirée", steps="pas une liste").startswith("Erreur :")
    assert env.run(action="create", name="bonne soirée", steps=["texte"]).startswith("Erreur :")
    assert env.run(action="create", name="bonne soirée", steps=[{"type": "saluer"}]) == refused("trop_essais")


def test_the_model_cannot_launch_a_routine_or_rename(env):
    assert "run" not in ar.TOOL["function"]["parameters"]["properties"]["action"]["enum"]
    env.ask("lance la routine bonjour")
    assert env.run(action="run", name="bonjour") == ar.ERRORS["action"]


# ---------------------------------------------------------------- vie privée
def test_request_masked_after_write(env):
    env.ask(SOIREE)
    env.run(action="create", name="bonne soirée", steps=[{"type": "saluer"}])
    assert env.masks == ["[demande de routine, non journalisée : %d caractères]" % len(SOIREE)]
    assert env.agent._notes_read is True
    env.ask(SOIREE)
    env.masks.clear()
    env.run(action="create", name="nom absent", steps=[{"type": "saluer"}])   # un refus n'écrit rien : rien à masquer
    assert env.masks == []


def test_no_name_phrase_or_text_in_logs_and_journal(env, tmp_path, caplog):
    (tmp_path / "journal").mkdir()
    jr = journal.Journal(tmp_path / "journal", lambda: {"journal_mode": "on"}, env.agent._clock)
    env.agent._journal = jr
    env.agent._log = agent_module.Agent._log.__get__(env.agent)
    request = "crée une routine %s qui dit %s quand je dis %s et allume la lampe" % (NAME, TEXT, PHRASE)
    env.ask(request)
    with caplog.at_level(logging.DEBUG):
        env.run(action="create", name=NAME, phrases=[PHRASE], steps=[{"type": "dire", "texte": TEXT}, {"type": "lampe", "etat": "on"}])
        env.ask(request)
        env.run(action="create", name="absent", steps=[{"type": "saluer"}])
    assert ar.public_args({"action": "create", "name": NAME, "phrases": [PHRASE]}) == {"action": "create"}
    assert ar.public_args({"action": "zzz"}) == {"action": "inconnue"} and ar.public_args(None) == {"action": "inconnue"}
    files = list((tmp_path / "journal").glob("*.jsonl"))
    lines = [json.loads(line) for f in files for line in f.read_text(encoding="utf-8").splitlines()]
    routine_lines = [line for line in lines if line["kind"] == "routine"]
    assert [(l["event"], l["status"]) for l in routine_lines] == [("create", "ok"), ("create", "nom_hors_demande")]
    assert routine_lines[0]["routine_id"] == "r4" and routine_lines[0]["actions"] == 2 and routine_lines[0]["effets"] == 1
    everything = caplog.text + json.dumps(lines, ensure_ascii=False)
    for secret in (NAME, PHRASE, TEXT):
        assert secret not in everything, secret
    assert any(r.name == "clovis.routines" and "voix (create, ok, r4, 2 actions, 1 à effet)" in r.getMessage()
               for r in caplog.records)


def test_steps_shown_to_the_page_and_the_gestures_hide_the_arguments(env):
    env.ask(SOIREE)
    call = {"id": "c1", "function": {"name": "routine", "arguments": json.dumps(
        {"action": "create", "name": NAME, "phrases": [PHRASE], "steps": [{"type": "dire", "texte": TEXT}]})}}
    agent_tools.execute(env.agent, call, env.config)
    step = [data for kind, data in env.events if kind == "step"][0]
    assert step["args"] == {"action": "create"}
    agent_loop.record(env.agent, call, "Refusé : x")
    assert NAME not in repr(env.agent._gestures) and TEXT not in repr(env.agent._gestures)
    assert env.agent._read_data is False   # seul `list` marque le tour lu


# ---------------------------------------------------------------- branchement
def test_server_wires_the_desk_into_the_agent(monkeypatch, tmp_path):
    monkeypatch.setattr(server.ClovisHandler, "routine_desk", None)
    harness = nh.start(monkeypatch, tmp_path)
    try:
        assert isinstance(harness.agent._routines, routines.RoutineDesk)
        assert harness.agent._routines is server.ClovisHandler.routine_desk
    finally:
        harness.close()


# ---------------------------------------------------------------- 1.57 : routines à déclencheur d'événement
def save_charger(env, name="charge", active=True):
    raw = {"id": "", "nom": name, "livree": False, "actif": active, "declencheur": {"type": "chargeur", "etat": "branche"},
           "conditions": {}, "actions": [{"type": "lampe", "etat": "off"}]}
    status, body = env.desk.save(raw)
    assert status == 200, body
    return body["id"]


def test_update_of_an_event_routine_is_refused_but_toggle_is_allowed(env):
    save_charger(env)
    env.ask("modifie la routine charge")
    assert env.run(action="update", name="charge") == refused("declencheur")
    assert written(env, "charge")["declencheur"]["type"] == "chargeur"
    env.ask("désactive la routine charge")
    assert env.run(action="disable", name="charge") == "Fait. Réponds seulement : « Routine « charge » éteinte. »"
    env.ask("active la routine charge")
    assert env.run(action="enable", name="charge") == "Fait. Réponds seulement : « Routine « charge » allumée. »"


def test_list_shows_the_event_trigger_in_plain_words(env):
    save_charger(env)
    env.ask("liste mes routines")
    text = env.run(action="list")
    assert "charge | phrases : chargeur branché |" in text


def test_the_tool_description_is_unchanged_by_events():
    assert len(json.dumps(ar.TOOL, ensure_ascii=False, sort_keys=True)) <= 1000
    assert "chargeur" not in ar.TOOL["function"]["description"]


# ---------------------------------------------------------------- 1.71 : la porte s'ouvre aussi sur une phrase de routine
def test_a_routine_phrase_without_the_word_routine_opens_the_door(env):
    env.ask("chaque matin allume la lampe")
    assert ar.offered(env.agent) and ar.tools(env.agent) == [ar.TOOL] and ar.TOOL in agent_loop.tools(env.agent)
    env.ask("allume la lampe")
    assert not ar.offered(env.agent) and ar.TOOL not in agent_loop.tools(env.agent)
    for phrase in intro.ROUTINE_PHRASES:   # chaque phrase du second accueil ouvre la porte, rien d'autre
        env.ask("%s allume la lampe" % phrase)
        assert ar.offered(env.agent), phrase


def test_a_routine_phrase_from_a_recent_own_request_opens_the_door_but_the_other_gates_stay(env):
    env.ask("bonne soirée", earlier=[("tous les jours à huit heures allume la lampe", 60)])
    assert ar.offered(env.agent)
    env.ask("bonne soirée", earlier=[("tous les jours à huit heures allume la lampe", 400)])
    assert not ar.offered(env.agent)   # plus de 3 minutes
    env.ask("chaque matin allume la lampe")
    env.agent._from_user = False
    assert not ar.offered(env.agent)   # seule une demande de l'utilisateur
    env.agent._from_user = True
    env.config["routines_voice"] = "off"
    assert not ar.offered(env.agent)   # réglage éteint
    env.config["routines_voice"] = "on"
    env.config["routines_mode"] = "off"
    assert not ar.offered(env.agent)   # moteur coupé
    env.config["routines_mode"] = "on"
    env.agent._routines = None
    assert not ar.offered(env.agent)   # pas de bureau branché


def test_the_card_is_still_required_for_an_effect_after_a_routine_phrase(env):
    """La porte plus large ne lève rien : un effet sur le téléphone demande TOUJOURS une carte, même en `never`."""
    assert env.config["confirm_mode"] == policy.CONFIRM_NEVER
    env.ask("chaque matin crée bonne soirée qui allume la lampe")   # aucun mot « routine » : seule la phrase ouvre la porte
    assert ar.offered(env.agent)
    answer = env.run(action="create", name="bonne soirée", steps=[{"type": "lampe", "etat": "on"}])
    assert answer.startswith("Fait.") and len(env.cards) == 1 and env.cards[0][0] == "routine à effet"
    assert written(env) is not None
    env.cards.clear()
    env.answer = agent_cards.REFUSED
    env.ask("chaque soir crée zorglub qui allume la lampe")
    assert env.run(action="create", name=NAME, steps=[{"type": "lampe", "etat": "on"}]) == agent_cards.REFUSED
    assert len(env.cards) == 1 and written(env, NAME) is None   # carte refusée : rien n'est écrit
