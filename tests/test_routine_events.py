from datetime import datetime

from clovis import routine_events as ev

NOW = datetime(2026, 11, 29, 8, 0, 0)


def routine(actions=("lampe",), trigger="chargeur", **cond):
    base = {"heures": None, "jours": [1, 2, 3, 4, 5, 6, 7], "une_fois_par_jour": False}
    base.update(cond)
    acts = [{"type": a} for a in actions]
    return {"id": "r4", "nom": "x", "actif": True, "declencheur": {"type": trigger, "phrases": []}, "conditions": base,
            "actions": acts}


def sig(**kw):
    return {"type": "chargeur", "etat": "branche", "genre": "", "sortie_privee": False, "calme": "", **kw}


def run(r, signal=None, state=None, locked=False, busy=False, now=NOW):
    return ev.decide(r, signal or sig(), now, state or ev.EventState(), locked, busy)


def test_lancee_and_orders():
    assert run(routine()) == "lancee"
    assert run(routine(), sig(calme="appel"), busy=True) == "calme"
    assert run(None, sig(calme="appel")) == "calme"
    assert run(None) == "aucune"
    assert run(routine(jours=[1]), now=NOW) == "jour"   # dimanche
    assert run(routine(heures=["18:00", "20:00"])) == "heure"
    assert run(routine(), busy=True) == "occupe"


def test_rebond_boundaries():
    state = ev.EventState().with_run("r4", NOW.timestamp() - 3599, "2026-11-29", False)
    assert run(routine(), state=state) == "rebond"
    state = ev.EventState().with_run("r4", NOW.timestamp() - 3601, "2026-11-29", False)
    assert run(routine(), state=state) == "lancee"


def test_une_fois_par_jour_conditions():
    state = ev.EventState().with_run("r4", NOW.timestamp() - 7200, "2026-11-29", False)
    assert run(routine(une_fois_par_jour=True), state=state) == "deja_fait"


def test_unlock_once_a_day_then_tomorrow():
    r = routine(("lampe",), "deverrouillage_jour")
    s = sig(type="deverrouillage_jour", etat="")
    state = ev.EventState().with_run("r4", NOW.timestamp() - 10, "2026-11-29", True)
    assert run(r, s, state) == "deja_fait"
    tomorrow = datetime(2026, 11, 30, 8, 0)
    assert run(r, s, state, now=tomorrow) == "lancee"


def test_locked_private_and_exit_rules():
    private = routine(("agenda_jour",))
    assert run(private, sig(sortie_privee=True), locked=True) == "verrou_prive"
    assert run(private, locked=False) == "lancee"
    say = routine(("dire",))
    assert run(say, locked=True) == "sortie"
    assert run(say, sig(sortie_privee=True), locked=True) == "lancee"
    assert run(routine(("volume",)), locked=True) == "lancee"
    assert run(routine(("minuteur",)), locked=True) == "lancee"


def test_with_run_is_immutable():
    base = ev.EventState()
    new = base.with_run("r4", 5.0, "2026-11-29", True)
    assert dict(base.last_run) == {} and dict(base.unlock_day) == {}
    assert new.last_run["r4"] == 5.0 and new.unlock_day["r4"] == "2026-11-29"
    assert dict(base.with_run("r4", 1.0, "d", False).unlock_day) == {}
