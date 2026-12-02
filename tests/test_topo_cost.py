"""Topo autonome § 19.3 et 19.6 (7) : prix datés, plafonds jour et mois, réserver puis régler (aucun réseau)."""
from __future__ import annotations

import json
import os
import threading
import time
from datetime import date, datetime, timedelta

import pytest

from clovis import topo_cost
from clovis.topo_cost import CostBook, DAY_CAP, MONTH_CAP


class Clock:
    def __init__(self, day: date = date(2026, 12, 1), hour: int = 10) -> None:
        self.now = datetime(day.year, day.month, day.day, hour, 0).timestamp()

    def __call__(self) -> float:
        return self.now

    def advance(self, hours: float) -> None:
        self.now += hours * 3600


def book(tmp_path, clock):
    return CostBook(tmp_path / "cout.json", clock)


def test_prices_dated():
    assert topo_cost.price(date(2026, 12, 31)) == topo_cost.PRICE_2026
    assert topo_cost.price(date(2027, 1, 1)) == topo_cost.PRICE_2027
    assert topo_cost.PRICE_2026.audio == 9_000_000 and topo_cost.PRICE_2027.audio == 18_000_000
    assert topo_cost.PRICE_2026.text == 500_000 and topo_cost.PRICE_2027.text == 1_000_000


def test_estimate_807_seconds_2026_and_2027():
    old = topo_cost.estimate(2200, 807, date(2026, 12, 1)) / 1e6
    new = topo_cost.estimate(2200, 807, date(2027, 1, 2)) / 1e6
    assert old == pytest.approx(0.18, abs=0.01)
    assert new == pytest.approx(0.36, abs=0.01)
    assert topo_cost.estimate(0, 0, date(2026, 12, 1)) == 0
    assert CostBook(None).estimate(2200, 807, date(2026, 12, 1)) == topo_cost.estimate(2200, 807, date(2026, 12, 1))


def test_padded_adds_thirty_percent():
    assert topo_cost.padded(100_000) == 130_000
    assert topo_cost.padded(1) == 2


def test_day_cap_and_refund(tmp_path):
    clock = Clock()
    cb = book(tmp_path, clock)
    assert cb.reserve(250_000) and cb.reserve(250_000)
    assert not cb.reserve(250_000)                      # 750 000 > 600 000
    assert cb.spent() == (500_000, 500_000)
    cb.settle(250_000, 100_000)                          # coût réel plus bas
    assert cb.spent() == (350_000, 350_000)
    assert cb.reserve(250_000) and not cb.reserve(1)    # 600 000 pile : plafond atteint
    assert book(tmp_path, clock).spent() == (600_000, 600_000)   # persisté


def test_new_day_resets_day_not_month(tmp_path):
    clock = Clock()
    cb = book(tmp_path, clock)
    assert cb.reserve(DAY_CAP) and not cb.reserve(1)
    clock.advance(24)
    assert cb.spent() == (0, DAY_CAP)
    assert cb.reserve(DAY_CAP)
    assert cb.spent() == (DAY_CAP, 2 * DAY_CAP)


def test_month_cap(tmp_path):
    clock = Clock(date(2026, 12, 1))
    cb = book(tmp_path, clock)
    for _ in range(20):                                  # 20 x 0,60 $ = 12 $
        assert cb.reserve(DAY_CAP)
        clock.advance(24)
    assert cb.spent()[1] == MONTH_CAP and clock.now > 0
    assert not cb.reserve(1)                             # le jour est libre, pas le mois
    assert cb.spent()[0] == 0
    clock.now = datetime(2027, 1, 5, 10).timestamp()
    assert cb.reserve(DAY_CAP)                           # nouveau mois


def test_settle_straddling_midnight_hits_the_reservation_day(tmp_path):
    clock = Clock(hour=23)
    cb = book(tmp_path, clock)
    assert cb.reserve(300_000)
    clock.advance(2)                                     # 01 h : jour suivant
    cb.settle(300_000, 100_000)
    assert cb.spent() == (0, 100_000)                    # le nouveau jour n'est pas touché, le mois est corrigé
    assert cb.reserve(DAY_CAP)
    assert cb.spent() == (DAY_CAP, 700_000)


def test_settle_after_new_day_reservation_does_not_touch_new_day(tmp_path):
    clock = Clock(hour=23)
    cb = book(tmp_path, clock)
    assert cb.reserve(200_000)
    clock.advance(2)
    assert cb.reserve(100_000)                           # première réservation du nouveau jour
    cb.settle(200_000, 50_000)                           # règle l'ancienne : jour d'hier (disparu), mois -150 000
    assert cb.spent() == (100_000, 150_000)


def test_settle_never_negative_and_cost_above_reservation_counts(tmp_path):
    cb = book(tmp_path, Clock())
    assert cb.reserve(100_000)
    cb.settle(100_000, 0)
    assert cb.spent() == (0, 0)
    assert cb.reserve(100_000)
    cb.settle(100_000, 700_000)                          # facturé plus que prévu : compté, plafond dépassé
    assert cb.spent() == (700_000, 700_000) and not cb.reserve(1)


def test_threads_never_exceed_cap(tmp_path):
    cb = book(tmp_path, Clock())
    results: list[bool] = []

    def work():
        ok = cb.reserve(100_000)
        results.append(ok)
        if ok:
            cb.settle(100_000, 100_000)

    threads = [threading.Thread(target=work) for _ in range(24)]
    [t.start() for t in threads]
    [t.join() for t in threads]
    assert results.count(True) == 6 and cb.spent()[0] == 600_000


def test_unreadable_file_is_cap_reached(tmp_path):
    path = tmp_path / "cout.json"
    clock = Clock()
    for raw in ("pas du json", "[]", '{"jour":"2026-12-01","j":-1,"mois":"2026-12","m":0}', '{"jour":"x"}',
                '{"jour":"2026-12-01","j":true,"mois":"2026-12","m":0}'):
        path.write_text(raw, encoding="utf-8")
        cb = CostBook(path, clock)
        assert cb.spent() == (DAY_CAP, MONTH_CAP)
        assert not cb.reserve(1)


def test_unwritable_is_cap_reached(tmp_path):
    (tmp_path / "cout.json").mkdir()                     # un dossier à la place du fichier
    cb = CostBook(tmp_path / "cout.json", Clock())
    assert not cb.reserve(1)
    assert cb.spent() == (DAY_CAP, MONTH_CAP)


def test_future_date_is_prudent(tmp_path):
    path = tmp_path / "cout.json"
    path.write_text(json.dumps({"jour": "2027-03-01", "j": 5, "mois": "2027-03", "m": 5}), encoding="utf-8")
    cb = CostBook(path, Clock())
    assert not cb.reserve(1)


def test_file_content_only_numbers_and_mode(tmp_path):
    cb = book(tmp_path, Clock())
    cb.reserve(1234)
    data = json.loads((tmp_path / "cout.json").read_text(encoding="utf-8"))
    assert set(data) == {"jour", "j", "mois", "m"} and data["j"] == 1234
    if os.name != "nt":
        assert (tmp_path / "cout.json").stat().st_mode & 0o777 == 0o600


def test_memory_book_and_shared(tmp_path):
    cb = CostBook(None, Clock())
    assert cb.reserve(DAY_CAP) and not cb.reserve(1)
    assert topo_cost.shared(tmp_path) is topo_cost.shared(tmp_path)
    assert topo_cost.shared(tmp_path) is not topo_cost.shared(tmp_path / "autre")
