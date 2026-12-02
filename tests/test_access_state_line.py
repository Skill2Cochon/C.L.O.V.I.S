"""1.29, volet B : ligne d'état des accès toujours présente en moteur app, datée, qui dit aussi ce qui est accordé."""
from clovis import access, agent_access, policy
from tests.test_access import Bridge, Phone, make_agent, screen, scripted

NOW = "01 h 12"


def _state(missing=(), granted_none=False):
    return access.AccessState(tuple((i, False if granted_none else i not in missing) for i in access.ACCESS_IDS),
                              1, "access")


def test_all_granted():
    line = access.state_line(_state(), NOW)
    assert line.startswith("État des accès lu à 01 h 12 (vaut pour maintenant)")
    assert "accordés : " in line and "accessibilité" in line and "Manquants" not in line


def test_battery_only_missing():
    line = access.state_line(_state(("battery",)), NOW)
    assert line.endswith("Manquants : batterie (sans effet sur l'écran, les gestes, les messages ni les appels).")
    assert "accessibilité" in line.split("Manquants")[0]


def test_accessibility_missing():
    line = access.state_line(_state(("accessibility",)), NOW)
    missing = line.split("Manquants : ", 1)[1]
    assert "accessibilité" in missing and "sans effet" not in missing


def test_nothing_granted():
    assert "accordés : aucun." in access.state_line(_state(granted_none=True), NOW)


def test_unreadable_state():
    assert access.state_line(None, NOW) == (
        "État des accès illisible à 01 h 12 : n'affirme aucun manque d'accès, essaie l'outil.")


def test_time_is_given_as_is_and_no_overclaim():
    for state in (_state(), _state(("battery",)), _state(granted_none=True), None):
        line = access.state_line(state, "23 h 59")
        assert "23 h 59" in line and "vérifié" not in line and "fenêtre lisible" not in line


def test_example_of_the_spec():
    assert access.state_line(_state(("battery",)), NOW) == (
        "État des accès lu à 01 h 12 (vaut pour maintenant) : accordés : micro, notifications de Clovis, "
        "notifications, accessibilité, paramètres restreints, contacts, rôle d'assistant, journal d'appels, lecture "
        "des SMS, envoi de SMS, appels. Manquants : batterie (sans effet sur l'écran, les gestes, les messages ni les "
        "appels).")


def test_system_extra_termux_and_app(monkeypatch):
    Phone(monkeypatch, screen("org.exemple.notes"))
    clovis, _, _, _ = make_agent(monkeypatch, backend=policy.PHONE_TERMUX)
    assert agent_access.system_extra(clovis) == ""
    clovis, _, _, _ = make_agent(monkeypatch, bridge=Bridge(missing=()))
    extra = agent_access.system_extra(clovis)
    assert "État des accès lu à" in extra and "Manquants" not in extra


def test_line_reaches_the_model_when_nothing_is_missing(monkeypatch):
    Phone(monkeypatch, screen("org.exemple.notes"))
    seen = scripted(monkeypatch, [{"role": "assistant", "content": "Bonjour."}])
    clovis, _, _, _ = make_agent(monkeypatch, bridge=Bridge(missing=()))
    clovis.handle("salut")
    assert "État des accès lu à" in seen[0]["messages"][0]["content"]


def test_section_says_past_turns_prove_nothing():
    assert "tour passé" in agent_access.SECTION
    assert "réessaie l'outil dans CE tour" in agent_access.SECTION
    assert "n'est pas un manque d'accès" in agent_access.SECTION
