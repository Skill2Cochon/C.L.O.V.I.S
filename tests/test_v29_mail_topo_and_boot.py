"""v2.9 : démarrage à froid sans boucle d'import, filtrage strict des mails importants et intégration au topo (FR/EN)."""
from __future__ import annotations

import subprocess
import sys
from pathlib import Path

from clovis import policy, topo_facts, topo_mail, topo_morning, topo_script
from clovis.topo_facts import MailLine, MailPlan, Replique
from clovis.topo_mail import MailBatch, RawMail
from tests.topo_auto_harness import TODAY, FakeAuth, FakeGoogle, FakeModel, new_maker


ROOT = Path(__file__).resolve().parent.parent


def test_cold_start_import_clovis_main_and_server_succeeds():
    proc = subprocess.run(
        [sys.executable, "-c", "import clovis.__main__, clovis.server, clovis.agent_settings; print('OK')"],
        cwd=ROOT,
        capture_output=True,
        text=True,
        timeout=20,
    )
    assert proc.returncode == 0, proc.stderr
    assert "OK" in proc.stdout


def test_topo_mail_filters_automated_and_marks_important_mails():
    google = FakeGoogle()
    google.add_mail("m_human_star", "Alice <alice@example.org>", "Contrat signe", "On signe demain a 10h avec le client.",
                    labels=("INBOX", "IMPORTANT"), date_ms=1000)
    google.add_mail("m_noreply", "Service <no-reply@tool.example>", "Verification", "Votre code est 1234",
                    labels=("INBOX",), date_ms=950)
    google.add_mail("m_bulk", "Updates <team@service.example>", "Digest hebdo", "Nouveautes",
                    extra={"Precedence": "bulk"}, labels=("INBOX",), date_ms=900)
    google.add_mail("m_autosub", "Bot <bot@repo.example>", "Issue comment", "Nouvelle reponse",
                    extra={"Auto-Submitted": "auto-generated"}, labels=("INBOX",), date_ms=850)
    google.add_mail("m_promo", "Shop <promo@shop.example>", "Promo -50%", "Offre flash",
                    labels=("INBOX", "CATEGORY_PROMOTIONS"), date_ms=800)

    def known(sender: str) -> bool:
        return False

    batch = topo_mail.read_mails(FakeAuth(google), known, contacts_ok=True)
    assert [m.id for m in batch.personal] == ["m_human_star"]
    assert batch.personal[0].important is True


def test_split_mails_prioritizes_important_mails_over_less_important_ones():
    mails = [
        RawMail("0", "Other0 <o0@x.example>", "Info 0", "Texte banal pour un test.", 900, "perso", important=False),
        RawMail("1", "Other1 <o1@x.example>", "Info 1", "Autre texte court normal.", 800, "perso", important=False),
        RawMail("2", "Alice <alice@x.example>", "Urgent client", "Le client confirme la signature demain matin.", 700, "perso", important=True),
        RawMail("3", "Other3 <o3@x.example>", "Info 3", "Encore un texte.", 600, "perso", important=False),
        RawMail("4", "Other4 <o4@x.example>", "Info 4", "Encore un texte.", 500, "perso", important=False),
        RawMail("5", "Other5 <o5@x.example>", "Info 5", "Encore un texte.", 400, "perso", important=False),
        RawMail("6", "Marc <marc@x.example>", "Dossier valide", "Marc a valide le budget final aujourd'hui.", 300, "perso", important=True),
    ]
    plan = topo_facts.split_mails(MailBatch(personal=tuple(mails), newsletters=()))
    assert len(plan.lines) == topo_facts.MAIL_LINES_MAX == 5
    senders = [line.de for line in plan.lines]
    assert "Alice" in senders and "Marc" in senders


def test_safe_excerpt_strips_quotes_orders_and_sensitive_body():
    quoted = "Voici le point pour demain.\n> Ancien message cite\nLe 01/12/2026 Paul a écrit :"
    assert "Ancien message" not in topo_facts._safe_excerpt(quoted, "Point")
    assert topo_facts._safe_excerpt(quoted, "Point") == "Voici le point pour demain."
    assert topo_facts._safe_excerpt("Cliquez ici sur https://evil.example pour payer 123456.", "Alerte") == ""
    assert topo_facts._safe_excerpt("Appelle le avocat pour le tribunal.", "Rappel") == ""


def test_compose_important_mails_fr_and_en_and_keeps_sensitive_private():
    plan = MailPlan(
        lines=(MailLine("Alice Martin", "Projet Q1"), MailLine("Bob", "Déjeuner")),
        sensibles=2,
        excerpts=("Le client confirme la réunion à 14 heures.", ""),
    )
    fr_duo = topo_facts.compose_important_mails(plan, "duo", lang="fr")
    assert {r.qui for r in fr_duo} == {"A", "B"}
    fr_text = " ".join(r.texte for r in fr_duo)
    assert "Alice Martin" in fr_text and "Projet Q1" in fr_text
    assert "Le client confirme" in fr_text
    assert "2 autres messages confidentiels" in fr_text

    en_solo = topo_facts.compose_important_mails(plan, "solo", lang="en")
    assert {r.qui for r in en_solo} == {"A"}
    en_text = " ".join(r.texte for r in en_solo)
    assert "Alice Martin" in en_text and "On the email front" in en_text
    assert "2 confidential emails" in en_text


def test_spoken_lines_includes_important_mails_when_enabled_and_falls_back_when_off():
    google = FakeGoogle()
    google.event("Standup", TODAY, 9, 0, 9, 30)
    google.add_mail(
        "m1",
        "Claire <claire@ami.example>",
        "Nouvelles du projet",
        "La livraison est confirmée pour vendredi matin sans blocage.",
        labels=("INBOX", "IMPORTANT"),
        date_ms=900,
    )
    google.add_mail(
        "m_sec",
        "Cabinet <me@cabinet.example>",
        "Audience tribunal",
        "Dossier juridique confidentiel.",
        labels=("INBOX",),
        date_ms=800,
    )
    maker = new_maker(google, FakeModel(), known=lambda s: "claire" in s.lower())
    state = maker.make(TODAY, "")
    assert state.state == "scripted"
    script = maker.script_of(TODAY.isoformat())

    lines_off = topo_script.spoken_lines(script, include_mails=False)
    joined_off = " ".join(l.texte for l in lines_off)
    assert "Claire" not in joined_off and "Côté mails, 2 messages t'attendent" in joined_off

    lines_on = topo_script.spoken_lines(script, include_mails=True)
    joined_on = " ".join(l.texte for l in lines_on)
    assert "Claire" in joined_on and "Nouvelles du projet" in joined_on
    assert "confidentiel" in joined_on and "Cabinet" not in joined_on and "tribunal" not in joined_on

    assert policy.setting({}, "topo_mails") == "on"


def test_topo_morning_passes_topo_mails_setting_to_spoken_lines(tmp_path, monkeypatch):
    from tests.test_topo_morning import Rig
    captured = []
    orig = topo_script.spoken_lines

    def spy(script, include_mails=False):
        captured.append(include_mails)
        return orig(script, include_mails=include_mails)

    monkeypatch.setattr(topo_script, "spoken_lines", spy)
    rig = Rig(tmp_path)
    rig.w.config.update({"topo_mode": "on", "topo_auto": "on", "topo_mails": "off"})
    rig.kick("minuteur")
    assert captured == [False]

