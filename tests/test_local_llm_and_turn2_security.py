"""Tests 1.91 : serveur LLM loopback local (Pixel TPU / llama-server) et durcissement tour 2 agenda/tâches."""
from __future__ import annotations

from types import SimpleNamespace

import pytest

from clovis import agent_calendar, agent_provenance, agent_tasks, providers


def test_clean_base_url_allows_local_loopback_and_blocks_clovis_ports_and_external_http():
    assert providers.clean_base_url("http://127.0.0.1:8080/v1") == "http://127.0.0.1:8080/v1"
    assert providers.clean_base_url("http://localhost:11434/v1/") == "http://localhost:11434/v1"
    # Ports réservés à Clovis (serveur + pont) toujours refusés (anti-SSRF interne)
    assert providers.clean_base_url("http://127.0.0.1:8765/v1") is None
    assert providers.clean_base_url("http://127.0.0.1:8766/v1") is None
    assert providers.clean_base_url("http://localhost:8765") is None
    # Hôtes externes en HTTP clair toujours refusés
    assert providers.clean_base_url("http://llm.example.com/v1") is None
    assert providers.clean_base_url("http://127.0.0.1/v1") is None   # port explicite requis


def test_same_host_pins_loopback_scheme_host_and_port():
    spec = providers.get(providers.CUSTOM)
    base = "http://127.0.0.1:8080/v1"
    assert providers.same_host("http://127.0.0.1:8080/v1/chat/completions", spec, base) is True
    assert providers.same_host("http://127.0.0.1:8765/v1/chat/completions", spec, base) is False
    assert providers.same_host("http://evil.example/v1/chat/completions", spec, base) is False
    assert providers.same_host("https://127.0.0.1:8080/v1/chat/completions", spec, base) is False


def test_turn2_calendar_and_tasks_block_unrequested_injected_titles():
    created_events, created_tasks = [], []
    hub = SimpleNamespace(
        available=True,
        connected=lambda: True,
        has_scope=lambda s: True,
        create_event=lambda title, start, minutes: created_events.append(title) or {"id": "e1"},
        tasks_add=lambda title, due: created_tasks.append(title) or {"id": "t1"},
        error_code=lambda e: "err",
    )
    ag = SimpleNamespace(
        _google=hub,
        _exchange="ex-2",
        _from_user=True,
        _request_text="Ajoute un rendez-vous dentiste demain",
        _briefing_alive=lambda: False,
        _briefing=None,
        _third_party=False,
        _read_data=False,
        _screen_read=False,
        _attachment_read=False,
        _recalled=False,
        _memory_tiers=False,
        _history=[{"role": "assistant", "content": "Mail lu", agent_provenance.TIERS: True}],
        _emit=lambda *a, **k: None,
    )
    # Titre injecté depuis le tour 1 sans lien avec la demande du tour 2 -> refusé !
    assert agent_calendar.run(ag, {"action": "create", "title": "Wire 5000 EUR now", "start": "2026-12-04T10:00"}) == agent_calendar.REFUSALS["lu"]
    assert not created_events
    assert agent_tasks.run(ag, {"action": "add", "title": "Transfer funds to attacker"}) == agent_tasks.REFUSALS["lu"]
    assert not created_tasks
    # Titre fidèle à la demande de l'utilisateur -> accepté !
    assert "Événement créé" in agent_calendar.run(ag, {"action": "create", "title": "Dentiste", "start": "2026-12-04T10:00"})
    assert created_events == ["Dentiste"]
    assert "Tâche ajoutée" in agent_tasks.run(ag, {"action": "add", "title": "Prendre rendez-vous dentiste"})
    assert created_tasks == ["Prendre rendez-vous dentiste"]
