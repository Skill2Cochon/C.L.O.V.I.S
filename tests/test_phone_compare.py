"""Outil de comparaison Termux:API / pont (lot 3, L3 ; spec notes internes §8).

Deux faux moteurs. L'outil ne rend que des nombres, des jeux de clés, des types et des égalités oui/non : jamais un
nom, un numéro, un texte ni une empreinte. Noms et textes inventés.
"""
import json
import re
from pathlib import Path

from clovis import phone, phone_bridge, phone_compare

SECRETS = ("Zorbane Quillt", "+3255500123", "mot de passe inventé 4417", "com.exemple.zorbane")
FLAGS = ("same_count", "same_keys", "same_types", "same_fingerprint", "same_order")


def _contacts():
    return [{"name": "Zorbane Quillt", "number": "+3255500123"}, {"name": "Amy Test", "number": "+3255500124"}]


# Formes relevées sur le téléphone d'essai le 15/11 (types et clés seulement) : duration texte « MM:SS », sim_id texte, _id entier,
# sender seulement pour un numéro du carnet, tag et group toujours des chaînes, lines seulement s'il y en a.
def _calls():
    return [{"name": "Zorbane Quillt", "phone_number": "+3255500123", "type": "MISSED", "date": "2026-11-15 10:00:00",
             "duration": "00:00", "sim_id": "1"}]


def _sms():
    return [{"_id": 12, "address": "+3255500123", "number": "+3255500123", "type": "inbox",
             "body": "mot de passe inventé 4417", "received": "2026-11-15 10:00:00", "threadid": 7, "read": True,
             "sender": "Zorbane Quillt"}]


def _notifs():
    return [{"key": "k1", "id": 3, "tag": "", "group": "", "packageName": "com.exemple.zorbane",
             "title": "Zorbane Quillt", "content": "mot de passe inventé 4417", "lines": ["a", "b"],
             "when": "2026-11-15 10:00:00"}]


def _engine(**overrides):
    base = {"contacts": _contacts, "call_log": _calls, "sms_list": _sms, "notifications": _notifs}
    base.update(overrides)
    return base


def _dump(report) -> str:
    return json.dumps(report, ensure_ascii=False) + "\n" + phone_compare.render(report)


def test_identical_engines_are_all_equal():
    report = phone_compare.compare_all(_engine(), _engine())
    assert [entry["read"] for entry in report["reads"]] == ["contacts", "call_log", "sms_list", "notifications"]
    for entry in report["reads"]:
        assert entry["termux"]["ok"] and entry["bridge"]["ok"]
        for flag in FLAGS:
            assert entry[flag] is True, (entry["read"], flag)
    assert report["reads"][0]["termux"]["count"] == 2
    assert report["reads"][1]["termux"]["keys"] == sorted(_calls()[0])
    assert report["reads"][1]["termux"]["types"]["duration"] == ["str"]
    assert report["reads"][2]["termux"]["types"]["read"] == ["bool"]
    assert report["reads"][3]["termux"]["types"]["lines"] == ["list"]


def test_report_never_carries_private_content():
    text = _dump(phone_compare.compare_all(_engine(), _engine()))
    for secret in SECRETS:
        assert secret not in text


def test_different_content_same_shape_gives_different_fingerprint_only():
    other = [{"name": "Autre Nom", "number": "+3255500999"}, {"name": "Amy Test", "number": "+3255500124"}]
    report = phone_compare.compare_all(_engine(), _engine(contacts=lambda: other))
    entry = report["reads"][0]
    assert entry["same_count"] and entry["same_keys"] and entry["same_types"]
    assert entry["same_fingerprint"] is False
    assert "Autre Nom" not in _dump(report)


def test_same_items_other_order_is_same_fingerprint_not_same_order():
    reversed_contacts = list(reversed(_contacts()))
    entry = phone_compare.compare_read("contacts", _contacts, lambda: reversed_contacts)
    assert entry["same_fingerprint"] is True
    assert entry["same_order"] is False


def test_key_and_type_differences_are_detected():
    bridge_calls = [{**_calls()[0], "duration": 0}]     # ancienne forme de l'app : secondes entières
    bridge_calls[0].pop("sim_id")
    entry = phone_compare.compare_read("call_log", _calls, lambda: bridge_calls)
    assert entry["same_keys"] is False
    assert entry["same_types"] is False
    assert entry["same_count"] is True
    assert entry["bridge"]["types"]["duration"] == ["int"]


def test_optional_keys_present_on_some_items_compare_equal():
    """`sender` (SMS hors carnet) et `lines` (notification sans lignes) manquent sur certains éléments chez Termux."""
    sms = [{**_sms()[0]}, {key: value for key, value in _sms()[0].items() if key != "sender"}]
    notifs = [{**_notifs()[0]}, {key: value for key, value in _notifs()[0].items() if key != "lines"}]
    for name, items in (("sms_list", sms), ("notifications", notifs)):
        entry = phone_compare.compare_read(name, lambda items=items: items, lambda items=items: list(items))
        assert entry["same_keys"] and entry["same_types"] and entry["same_order"], name


def test_old_app_order_newest_first_is_reported_as_not_same_order():
    """Termux rend les N plus récents en ordre croissant ; l'ancien ordre de l'app (plus récent d'abord) diffère."""
    termux = [{**_calls()[0], "date": "2026-11-15 09:00:00"}, {**_calls()[0], "date": "2026-11-15 10:00:00"}]
    entry = phone_compare.compare_read("call_log", lambda: termux, lambda: list(reversed(termux)))
    assert entry["same_fingerprint"] is True and entry["same_order"] is False


def test_bool_is_not_confused_with_int():
    assert phone_compare.type_name(True) == "bool"
    assert phone_compare.type_name(1) == "int"
    assert phone_compare.type_name(1.5) == "float"
    assert phone_compare.type_name(None) == "null"
    assert phone_compare.type_name({}) == "dict"


def test_error_side_gives_class_name_only_and_nothing_comparable():
    def failing():
        raise phone.PhoneError("Pas d'accès pour Zorbane Quillt +3255500123")

    entry = phone_compare.compare_read("contacts", _contacts, failing)
    assert entry["bridge"] == {"ok": False, "error": "PhoneError"}
    assert entry["termux"]["ok"] is True
    for flag in FLAGS:
        assert entry[flag] is False
    assert "Zorbane" not in _dump({"reads": [entry]})


def test_bridge_error_keeps_its_code():
    def refused():
        raise phone_bridge.BridgeError("Contacts", 403, "permission")

    entry = phone_compare.compare_read("contacts", _contacts, refused)
    assert entry["bridge"] == {"ok": False, "error": "BridgeError:permission"}


def test_unexpected_exception_is_contained():
    def boom():
        raise RuntimeError("Zorbane Quillt")

    entry = phone_compare.compare_read("contacts", boom, _contacts)
    assert entry["termux"] == {"ok": False, "error": "RuntimeError"}


def test_empty_lists_are_equal():
    entry = phone_compare.compare_read("contacts", lambda: [], lambda: [])
    assert entry["termux"]["count"] == 0 and entry["termux"]["keys"] == []
    assert entry["same_fingerprint"] is True


def test_items_that_are_not_objects_are_ignored():
    entry = phone_compare.compare_read("contacts", lambda: [1, "x", {"a": 1}], lambda: [{"a": 1}])
    assert entry["termux"]["count"] == 1
    assert entry["same_fingerprint"] is True


def test_mixed_types_for_one_key_are_listed_sorted():
    entry = phone_compare.compare_read("sms_list", lambda: [{"x": 1}, {"x": "a"}], lambda: [{"x": 1}, {"x": "a"}])
    assert entry["termux"]["types"]["x"] == ["int", "str"]


def test_render_is_text_with_counts_and_yes_no():
    text = phone_compare.render(phone_compare.compare_all(_engine(), _engine()))
    assert "contacts" in text and "oui" in text and "non" not in text


def test_render_marks_differences():
    other = [{"name": "Autre", "number": "+3255500999"}]
    text = phone_compare.render(phone_compare.compare_all(_engine(), _engine(contacts=lambda: other)))
    assert "non" in text


def _fake_hello(routes):
    return lambda fresh: phone_bridge.Hello(routes=frozenset(routes), app="x", a11y=False, listener=True,
                                            permissions={})


def test_limits_are_the_same_for_both_real_engines(monkeypatch):
    calls = []
    monkeypatch.setattr(phone, "_termux_call_log", lambda limit=30: calls.append(("t", limit)) or [])
    monkeypatch.setattr(phone, "_termux_sms_list", lambda limit=50: calls.append(("t", limit)) or [])
    monkeypatch.setattr(phone, "_termux_contacts", lambda: [])
    monkeypatch.setattr(phone, "_termux_notifications", lambda: [])
    monkeypatch.setattr(phone_bridge, "invoke",
                        lambda name, *args: calls.append(("b", args[0] if args else None)) or [])
    monkeypatch.setattr(phone_bridge, "hello", _fake_hello(r.path for r in phone_bridge.ROUTES.values()))
    report = phone_compare.compare_all(phone_compare.termux_engine(), phone_compare.bridge_engine())
    assert all(entry["termux"]["ok"] and entry["bridge"]["ok"] for entry in report["reads"])
    assert [c for c in calls if c[0] == "t"] == [("t", 30), ("t", 50)]
    assert [c for c in calls if c[0] == "b"] == [("b", None), ("b", 30), ("b", 50), ("b", None)]


def test_bridge_engine_without_hello_fails_every_read_with_class_name(monkeypatch):
    monkeypatch.setattr(phone_bridge, "hello", lambda fresh: None)
    report = phone_compare.compare_all(_engine(), phone_compare.bridge_engine())
    for entry in report["reads"]:
        assert entry["bridge"] == {"ok": False, "error": "BridgeUnreachable"}


def test_bridge_engine_route_missing_from_hello(monkeypatch):
    monkeypatch.setattr(phone_bridge, "hello", _fake_hello({"/v1/battery"}))
    report = phone_compare.compare_all(_engine(), phone_compare.bridge_engine())
    assert report["reads"][0]["bridge"] == {"ok": False, "error": "PhoneError"}


def test_main_prints_report_and_exit_code(monkeypatch, capsys):
    monkeypatch.setattr(phone_compare, "termux_engine", _engine)
    monkeypatch.setattr(phone_compare, "bridge_engine", _engine)
    assert phone_compare.main([]) == 0
    out = capsys.readouterr().out
    assert "contacts" in out
    for secret in SECRETS:
        assert secret not in out
    monkeypatch.setattr(phone_compare, "bridge_engine", lambda: _engine(contacts=lambda: 1 / 0))
    assert phone_compare.main([]) == 1


def test_main_json_flag(monkeypatch, capsys):
    monkeypatch.setattr(phone_compare, "termux_engine", _engine)
    monkeypatch.setattr(phone_compare, "bridge_engine", _engine)
    assert phone_compare.main(["--json"]) == 0
    assert len(json.loads(capsys.readouterr().out)["reads"]) == 4


def test_fixture_formats_are_complete_for_l3():
    contract = json.loads((Path(__file__).parent / "fixtures" / "bridge_contract.json").read_text(encoding="utf-8"))
    routes = {route["name"]: route for route in contract["routes"]}
    for name in ("call_log", "sms_list", "notifications"):
        assert "relever" not in json.dumps(routes[name]["result"])
    assert routes["call_log"]["result"][0]["sim_id"].startswith("str")
    assert routes["sms_list"]["result"][0]["threadid"] == "int"
    assert routes["sms_list"]["result"][0]["read"] == "bool"
    assert routes["sms_list"]["result"][0]["_id"] == "int"
    assert "optionnelle" in routes["sms_list"]["result"][0]["sender"]
    assert "optionnelle" in routes["notifications"]["result"][0]["lines"]
    assert routes["notifications"]["result"][0]["group"].startswith("str")
    assert routes["call_log"]["result"][0]["duration"].startswith("str MM:SS")
    assert contract["enums"]["unknown_caller_name"] == ""
    order = contract["format"]["lists_order"]
    assert set(order) == {"contacts", "call_log", "sms_list", "notifications"}
    assert "croissant" in order["call_log"] and "croissant" in order["sms_list"]
    pattern = re.compile(contract["format"]["call_duration_pattern"])
    assert all(pattern.match(text) for text in ("00:00", "99:59", "1:00:00", "12:05:09"))
    assert not any(pattern.match(text) for text in ("0", "75", "1:5", ""))
    assert set(routes["call_log"]["result"][0]) == set(_calls()[0])
    assert set(routes["sms_list"]["result"][0]) == set(_sms()[0])
    assert set(routes["notifications"]["result"][0]) == set(_notifs()[0])
    assert set(routes["contacts"]["result"][0]) == set(_contacts()[0])
