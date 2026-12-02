"""Banc 1.48 : un vrai serveur HTTP (port libre) avec agent, copilote, registre, économiseur et canal d'attente branchés
comme `server.serve()` le fait. Aucun réseau, aucun téléphone. Utilisé par test_wait_route, test_power, test_notif_routes,
test_routes_google_wiring, test_listen_auto, test_calendar_tool."""
from __future__ import annotations

import json
import threading
import urllib.error
import urllib.request
from dataclasses import dataclass

from clovis import agent as agent_module
from clovis import attachments, listen, listen_notes, phone, phone_bridge, server
from clovis.copilot import Copilot

KEY = "cle-de-test-148"
ATTRS = ("bus", "agent", "copilot", "reminder_store", "pc_store", "listen_desk", "ledger", "power_state", "waker",
         "google", "notif_watcher", "packages_cache", "topo_desk")


@dataclass
class Harness:
    httpd: object
    agent: object
    copilot: Copilot
    bus: object
    port: int

    def call(self, path: str, body=None, key: str | None = KEY, timeout: float = 15):
        request = urllib.request.Request("http://127.0.0.1:%d%s" % (self.port, path),
                                         data=None if body is None else json.dumps(body).encode(),
                                         method="GET" if body is None else "POST")
        if key:
            request.add_header("X-Clovis-Key", key)
        try:
            with urllib.request.urlopen(request, timeout=timeout) as reply:
                return reply.status, json.loads(reply.read().decode())
        except urllib.error.HTTPError as error:
            return error.code, json.loads(error.read().decode())

    def close(self) -> None:
        self.httpd.shutdown()
        self.httpd.server_close()
        if server.ClovisHandler.google is not None:
            server.ClovisHandler.google.close()


def start(monkeypatch, tmp_path, config=None, wire: bool = True) -> Harness:
    monkeypatch.setattr(server, "CONFIG_DIR", tmp_path)
    monkeypatch.setattr(server, "CONFIG_FILE", tmp_path / "config.json")
    monkeypatch.setattr(server, "LONG_POLL_S", 0.05)
    monkeypatch.setattr(phone, "portal_alive", lambda token: False)
    monkeypatch.setattr(phone, "contacts", lambda: [])
    monkeypatch.setattr(attachments, "UPLOAD_DIR", tmp_path / "uploads")
    monkeypatch.setattr(phone_bridge, "_reconnect_hooks", [])
    for name in ATTRS:
        monkeypatch.setattr(server.ClovisHandler, name, getattr(server.ClovisHandler, name, None), raising=False)
    server.save_config({"pair_key": KEY, **(config or {})})
    bus = server.EventBus()
    server.ClovisHandler.bus = bus
    agent = agent_module.Agent(server.load_config, bus.emit)
    server.ClovisHandler.agent = agent
    copilot = Copilot(server.load_config, bus.emit, tmp_path / "copilot.json")
    server.ClovisHandler.copilot = copilot
    server.ClovisHandler.reminder_store = None
    server.ClovisHandler.pc_store = None
    server.ClovisHandler.ledger = server.ClovisHandler.power_state = server.ClovisHandler.waker = None
    server.ClovisHandler.google = server.ClovisHandler.notif_watcher = server.ClovisHandler.topo_desk = None
    if wire:
        server.wire_notifications(copilot, agent, bus)
    server.ClovisHandler.listen_desk = listen.ListenDesk(
        server.load_config, listen_notes.ListenNotes(tmp_path / "listen-notes.json"), emit=bus.emit,
        agenda=server.ClovisHandler.google, undo_job=agent.desk.outbox.add_listen_undo, sweep_s=0)
    httpd = server.ThreadingHTTPServer((server.HOST, 0), server.ClovisHandler)
    port = httpd.server_address[1]
    monkeypatch.setattr(server, "PORT", port)
    threading.Thread(target=httpd.serve_forever, daemon=True).start()
    return Harness(httpd, agent, copilot, bus, port)
