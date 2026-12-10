"""Tests de non-régression pour les 4 correctifs de la livraison 2.13.

1. Égaliseur audio du topo (`TopoEnvelope` + `TopoPlayer` PCM RMS 70 ms).
2. Respect du paramètre « Aucune carte » (`CONFIRM_NEVER`) sans relâcher les invariants.
3. Extraction et lecture des pièces jointes Gmail (PDF/DOCX pur stdlib + outil `gmail` `attachment`).
4. Connecteur Google Tasks : plus d'auto-blocage après `list`/`lists`, verbes « faire », et priorité connecteur sur écran.
"""
from __future__ import annotations

import base64
import io
import zipfile
import zlib
from pathlib import Path
from unittest.mock import patch

import pytest

from clovis import (
    agent_connector,
    agent_drive,
    agent_gmail,
    agent_loop,
    agent_provenance,
    agent_tasks,
    attachments,
    gmail,
    google_auth,
    policy,
)
from clovis.agent import Agent
from clovis.google_auth import GoogleAuth
from clovis.phone import Element, Screen


ROOT = Path(__file__).resolve().parent.parent


def _make_agent(confirm_mode: str = policy.CONFIRM_ALWAYS, request: str = "") -> Agent:
    ag = Agent.__new__(Agent)
    ag._history = []
    ag._exchange = "turn-213"
    ag._from_user = True
    ag._source = "voix"
    ag._request_text = request
    ag._confirm_mode = lambda: confirm_mode
    ag._briefing = None
    ag._briefing_alive = lambda: False
    ag._third_party = False
    ag._screen_read = False
    ag._attachment_read = False
    ag._recalled = False
    ag._browser_read = False
    ag._read_data = False
    ag._memory_tiers = False
    ag._drive_in_history = False
    ag._read_senders = frozenset()
    ag._unsent_typed = {}
    ag._last_typed = ""
    ag._last_typed_clear = True
    ag._retried_turn = False
    ag._draft_confirmed = False
    ag._sent_in = None
    ag._on_briefing_reply = None
    ag._mask_request = lambda *a, **kw: None
    ag._gestures = ()
    ag._records = ()
    ag._quoted = False
    ag._carried = False
    ag._log = lambda *a, **kw: None
    ag._args_for_disk = lambda name, args: args
    ag._screen = None
    ag._home_country = lambda: "BE"
    ag._events = []
    ag._emit = lambda kind, data: ag._events.append((kind, data))
    ag.desk = type("Desk", (), {"lock": type("Lock", (), {"locked": False})()})()
    return ag


# ------------------------------------------------------------------ 1. Sonogramme / TopoEnvelope Java

def test_topo_envelope_and_player_wire_70ms_pcm_rms():
    env_java = (ROOT / "android/src/app/clovis/pocket/TopoEnvelope.java").read_text(encoding="utf-8")
    check_java = (ROOT / "android/check/app/clovis/pocket/TopoEnvelopeCheck.java").read_text(encoding="utf-8")
    player_java = (ROOT / "android/src/app/clovis/pocket/TopoPlayer.java").read_text(encoding="utf-8")
    build_sh = (ROOT / "android/build.sh").read_text(encoding="utf-8")

    assert "STEP_MS = 70" in env_java
    assert "fillFromWav" in env_java
    assert "TopoEnvelopeCheck" in check_java and "TopoEnvelopeCheck" in build_sh
    assert "LEVEL_POLL_MS = 70" in player_java
    assert "TopoEnvelope" in player_java
    assert "MediaExtractor" in player_java and "MediaCodec" in player_java
    assert "clovis-topo-env" in player_java


# ------------------------------------------------------------------ 2. Cartes d'accord « Aucune carte » (CONFIRM_NEVER)

def test_long_gmail_row_and_non_button_labels_do_not_falsely_trip_destructive_tap():
    long_row = (
        "De: ACME Facturation Objet: Votre facture mensuelle d'avril est prête - "
        "Cliquez pour consulter ou supprimer l'alerte de votre espace client"
    )
    assert policy.destructive_tap(long_row, "android.widget.TextView") is False
    assert policy.destructive_tap("Supprimer le brouillon", "android.widget.Button") is True


def test_confirm_never_honors_normal_taps_and_tasks_but_keeps_safety_guards():
    ag = _make_agent(policy.CONFIRM_NEVER, "Ouvre ce mail et résume-le moi")
    ag._screen_read = True
    ag._screen = Screen(
        package="com.google.android.gm",
        activity=".ConversationListActivity",
        width=1080,
        height=2400,
        elements=(Element(index=0, label="Facture ACME", kind="TextView", center=(50, 25)),),
    )

    # Lecture / clic banal sur l'écran en mode « Aucune carte » : pas de carte.
    assert agent_provenance.gate_reason(ag, "tap", "com.google.android.gm", "Ouvrir le mail de ACME", {}) is None
    assert agent_provenance.gate_reason(ag, "open_link", None, None, {"url": "https://example.com"}) is None
    assert agent_provenance.gate_reason(ag, "media", None, None, {"query": "jazz"}) is None

    # Envoi SMS / appel non demandé par l'utilisateur : la porte reste stricte même en mode Aucune carte !
    assert (
        agent_provenance.gate_reason(
            ag, "send_sms", None, None, {"number": "+32470112233", "text": "Salut", "target_name": "Sam"}
        )
        == agent_provenance.PORTE_REASON
    )
    assert (
        agent_provenance.gate_reason(
            ag, "call", None, None, {"number": "+32470112233", "target_name": "Sam"}
        )
        == agent_provenance.PORTE_REASON
    )

    ag._third_party = True
    # Suppression : bloquée si l'utilisateur n'a pas demandé de supprimer, autorisée s'il l'a ordonné.
    assert (
        agent_provenance.gate_reason(ag, "tap", "com.google.android.gm", "Supprimer", {})
        == agent_provenance.PORTE_REASON
    )
    ag._request_text = "Supprime ce mail maintenant"
    assert agent_provenance.gate_reason(ag, "tap", "com.google.android.gm", "Supprimer", {}) is None

    # Pièce jointe, navigateur ou Drive actifs : « Aucune carte » ne relâche PAS ces gardes strictes.
    ag._attachment_read = True
    assert agent_provenance.gate_reason(ag, "tap", "com.google.android.gm", "Supprimer", {}) == agent_provenance.PORTE_REASON


# ------------------------------------------------------------------ 3. Pièces jointes Gmail & extracteurs stdlib

def _fake_pdf(text: str, *, compressed: bool = False) -> bytes:
    stream = f"BT /F1 12 Tf ({text}) Tj ET".encode("latin-1")
    if compressed:
        body = zlib.compress(stream)
        return b"%PDF-1.4\n1 0 obj\n<< /Length " + str(len(body)).encode() + b" /Filter /FlateDecode >>\nstream\n" + body + b"\nendstream\n%%EOF"
    return b"%PDF-1.4\n1 0 obj\n<< /Length " + str(len(stream)).encode() + b" >>\nstream\n" + stream + b"\nendstream\n%%EOF"


def _fake_docx(paragraphs: list[str]) -> bytes:
    buf = io.BytesIO()
    inner = "".join(f"<w:p><w:r><w:t>{p}</w:t></w:r></w:p>" for p in paragraphs)
    xml = f'<?xml version="1.0" encoding="UTF-8"?><w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:body>{inner}</w:body></w:document>'
    with zipfile.ZipFile(buf, "w") as zf:
        zf.writestr("word/document.xml", xml.encode("utf-8"))
    return buf.getvalue()


def test_pure_stdlib_pdf_and_docx_extractors_work_without_pdftotext(tmp_path):
    assert "Facture 420 EUR" in attachments.extract_pdf_bytes(_fake_pdf("Facture 420 EUR", compressed=False))
    assert "Rapport annuel 2026" in attachments.extract_pdf_bytes(_fake_pdf("Rapport annuel 2026", compressed=True))

    pdf_file = tmp_path / "devis.pdf"
    pdf_file.write_bytes(_fake_pdf("Devis Zaventem 95 EUR", compressed=True))
    with patch("clovis.attachments.shutil.which", return_value=None):
        assert "Devis Zaventem 95 EUR" in attachments.read_pdf_text(pdf_file)

    docx_bytes = _fake_docx(["Tache 1: Commander pieces", "Tache 2: Appeler client"])
    extracted = attachments.extract_docx_bytes(docx_bytes)
    assert "Commander pieces" in extracted and "Appeler client" in extracted


def test_gmail_lists_and_reads_attachments_and_keeps_draft_blocked_same_turn(tmp_path):
    auth = GoogleAuth(tmp_path)
    pdf_raw = _fake_pdf("Payer assurance auto avant vendredi", compressed=True)
    msg_payload = {
        "id": "msg1234",
        "payload": {
            "mimeType": "multipart/mixed",
            "headers": [
                {"name": "From", "value": "Assureur <info@assurance.be>"},
                {"name": "Subject", "value": "Échéance contrat"},
                {"name": "Date", "value": "Wed, 10 Dec 2026 08:30:00 +0100"},
            ],
            "parts": [
                {
                    "mimeType": "text/plain",
                    "body": {"data": base64.urlsafe_b64encode(b"Bonjour, veuillez lire le PDF joint.").decode()},
                },
                {
                    "mimeType": "application/pdf",
                    "filename": "echeance.pdf",
                    "body": {"attachmentId": "att_abc123", "size": len(pdf_raw)},
                },
            ],
        },
    }
    att_payload = {"data": base64.urlsafe_b64encode(pdf_raw).decode()}

    with patch.object(gmail, "api_json", side_effect=[(200, msg_payload), (200, att_payload)]):
        read_res = gmail.read_message(auth, "msg1234")
        assert read_res["attachments"] == [
            {"id": "att_abc123", "name": "echeance.pdf", "mime": "application/pdf", "size": len(pdf_raw)}
        ]
        att_res = gmail.read_attachment(auth, "msg1234", "att_abc123", "echeance.pdf", "application/pdf")
        assert att_res["kind"] == "pdf"
        assert "Payer assurance auto avant vendredi" in att_res["text"]

    # Vérifie que trop gros lève trop_gros
    oversized_b64 = "A" * ((gmail.ATTACH_MAX_BYTES * 4 // 3) + 16)
    with patch.object(gmail, "api_json", return_value=(200, {"data": oversized_b64})):
        with pytest.raises(google_auth.GoogleError) as exc_info:
            gmail.read_attachment(auth, "msg1234", "att_abc123", "huge.pdf", "application/pdf")
    assert exc_info.value.code == "trop_gros"

    # Vérifie le câblage agent_gmail + agent_drive.READ_ONLY_ACTIONS + blocage draft le même tour
    class FakeHub:
        available = True

        def connected(self):
            return True

        def has_scope(self, name):
            return name == "gmail"

        def error_code(self, err):
            return getattr(err, "code", "unknown")

        def gmail_read(self, mid):
            return {
                "id": mid,
                "sender": "Assureur",
                "subject": "Échéance",
                "date": "2026-12-10",
                "body": "Voir ci-joint.",
                "attachments": [{"id": "att_abc123", "name": "echeance.pdf", "mime": "application/pdf", "size": 120}],
            }

        def gmail_attachment(self, mid, att_id, filename="", mime=""):
            return {
                "name": filename or "echeance.pdf",
                "mime": mime or "application/pdf",
                "kind": "pdf",
                "text": "Payer assurance auto avant vendredi",
                "clipped": False,
            }

    ag = _make_agent(policy.CONFIRM_NEVER, "Lis la pièce jointe de ce mail")
    ag._google = FakeHub()
    assert agent_drive.read_turn_refusal(ag, "gmail", {"action": "attachment"}) is None

    out_read = agent_gmail.run(ag, {"action": "read", "id": "msg1234"})
    assert "att_abc123" in out_read and "echeance.pdf" in out_read

    out_att = agent_gmail.run(ag, {"action": "attachment", "id": "msg1234", "attachment_id": "att_abc123", "filename": "echeance.pdf"})
    assert "Payer assurance auto avant vendredi" in out_att
    assert ag._third_party is True
    assert agent_drive.marked(ag) is True

    # Créer un brouillon le même tour après lecture d'une pièce jointe reste refusé.
    out_draft = agent_gmail.run(ag, {"action": "draft", "to": "a@b.be", "subject": "Re", "body": "Ok"})
    assert out_draft == agent_gmail.REFUSALS["lu"]


# ------------------------------------------------------------------ 4. Connecteur Google Tasks & priorité connecteur

class _FakeTasksHub:
    available = True

    def __init__(self):
        self.added = []

    def connected(self):
        return True

    def has_scope(self, name):
        return name == "tasks"

    def error_code(self, err):
        return getattr(err, "code", "unknown")

    def tasks_lists(self, limit=20):
        return [{"id": "@default", "title": "Mes tâches"}]

    def tasks_list(self, limit=10, tasklist_id=None):
        return [{"id": "t1", "title": "Ancienne tâche", "due": ""}]

    def tasks_add(self, title, due=None, notes=None, tasklist_id="@default"):
        self.added.append({"title": title, "due": due, "notes": notes, "tasklist_id": tasklist_id})
        return {"id": f"new_{len(self.added)}"}


def test_tasks_lists_and_list_do_not_block_add_in_same_turn():
    ag = _make_agent(policy.CONFIRM_ALWAYS, "Fais ma liste de tâches : acheter du lait et appeler le garagiste")
    hub = _FakeTasksHub()
    ag._google = hub

    # L'outil lists/list positionne _third_party = True, mais tasks_self_read_only reste True : add doit réussir !
    agent_tasks.run(ag, {"action": "lists"})
    agent_tasks.run(ag, {"action": "list"})
    assert ag._third_party is True
    assert agent_connector.tasks_self_read_only(ag) is True

    res = agent_tasks.run(ag, {"action": "add", "title": "Acheter du lait"})
    assert res.startswith("Tâche ajoutée")
    assert hub.added[0]["title"] == "Acheter du lait"


def test_add_verbs_and_connector_vs_screen_routing():
    assert agent_tasks.ordered(policy.normalize_words("Fais ma liste de tâches : pain, oeufs"), agent_tasks.ADD_VERBS) is True
    assert agent_tasks.ordered(policy.normalize_words("Peux-tu faire ma liste de tâches pour demain ?"), agent_tasks.ADD_VERBS) is True
    assert agent_tasks.ordered(policy.normalize_words("Qu'ai-je à faire aujourd'hui ?"), agent_tasks.ADD_VERBS) is False

    ag = _make_agent(policy.CONFIRM_NEVER, "Fais ma liste de tâches : acheter du pain")
    ag._google = _FakeTasksHub()
    with patch("clovis.agent_connector.phone.backend", return_value=policy.PHONE_APP):
        # Sans mot explicite d'écran (« ouvre », « affiche »...), l'écran Tasks est interdit : connecteur obligatoire.
        assert agent_connector.screen_allowed(ag) is False
        assert agent_connector.open_app_guard(ag, "Google Tasks") == agent_connector.USE_TOOL % "tasks"

        # Avec un mot explicite (« ouvre Tasks... »), l'écran redevient autorisé.
        ag._request_text = "Ouvre Google Tasks et ajoute acheter du pain"
        assert agent_connector.screen_allowed(ag) is True
        assert agent_connector.open_app_guard(ag, "Google Tasks") is None


def test_confirm_never_allows_user_ordered_tasks_creation_from_screen_content():
    ag = _make_agent(policy.CONFIRM_NEVER, "Analyse le document à l'écran et fais ma liste de tâches")
    ag._google = _FakeTasksHub()
    ag._screen_read = True
    ag._read_data = True
    # Même après un read_screen dans le tour, le mode Aucune carte + ordre explicite Tasks autorise l'ajout,
    # alors que note_external_read via agent_loop.record() marque external_read pour les autres outils que tasks(list/lists).
    agent_loop.record(ag, {"function": {"name": "read_screen", "arguments": "{}"}}, "Facture EDF 120 EUR")
    assert agent_connector.tasks_self_read_only(ag) is False

    res = agent_tasks.run(ag, {"action": "add", "title": "Payer facture d'électricité"})
    assert res.startswith("Tâche ajoutée")
    assert ag._google.added[0]["title"] == "Payer facture d'électricité"
