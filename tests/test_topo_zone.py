"""19.5 : fuseau du téléphone et ville de la météo (`topo_zone`). Aucune commande réelle."""
from __future__ import annotations

from types import SimpleNamespace

import pytest

from jarvis import topo_zone


def fake_run(out: bytes):
    calls = []

    def run(command, **kwargs):
        calls.append((command, kwargs))
        return SimpleNamespace(stdout=out)
    return run, calls


def test_zone_reads_the_android_property_without_a_shell():
    run, calls = fake_run(b"Europe/Brussels\n")
    assert topo_zone.zone(run) == "Europe/Brussels"
    assert calls[0][0] == ("/system/bin/getprop", "persist.sys.timezone") and "shell" not in calls[0][1]
    assert calls[0][1]["timeout"] == topo_zone.TIMEOUT_S


@pytest.mark.parametrize("value", [b"", b"Europe/Par is", b"../etc", b"A" * 80 + b"/" + b"B" * 5, "Zürich".encode()])
def test_zone_refuses_empty_or_odd_values(value):
    assert topo_zone.zone(fake_run(value)[0]) == ""


def test_zone_swallows_every_failure():
    def broken(*_args, **_kwargs):
        raise OSError("absente")
    assert topo_zone.zone(broken) == "" and isinstance(topo_zone.zone(), str)


@pytest.mark.parametrize("zone,city", [("Europe/Brussels", "Brussels"), ("America/Argentina/Buenos_Aires", "Buenos Aires"),
                                       ("Asia/Ho_Chi_Minh", "Ho Chi Minh"), ("America/Port-au-Prince", "Port-au-Prince")])
def test_city_is_the_last_segment_with_spaces(zone, city):
    assert topo_zone.city_of(zone) == city


@pytest.mark.parametrize("zone", ["Etc/UTC", "Etc/GMT+5", "UTC", "GMT", "Etc/Greenwich", "", None, 3, "a b", "Europe/"])
def test_city_is_refused_for_generic_zones(zone):
    assert topo_zone.city_of(zone) == ""
