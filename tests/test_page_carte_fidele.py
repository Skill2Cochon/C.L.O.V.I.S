"""T4 : la page transmet le nonce de la carte à l'app et garde les sauts de ligne (cahier sécurité § 3, § 4)."""
import re
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SRC = ROOT / "jarvis" / "ui" / "src"
JS = (SRC / "js" / "parole-envoi.js").read_text(encoding="utf-8")
HTML = (SRC / "page.html").read_text(encoding="utf-8")
ASSEMBLED = (ROOT / "jarvis" / "ui" / "index.html").read_text(encoding="utf-8")


def test_confirm_card_passes_nonce_and_keeps_line_breaks():
    assert 'nativeCall("setConfirmPending", id, nonce || "")' in JS
    assert 'setConfirmPending(String(data.id), String(data.voice_nonce || ""))' in JS
    assert re.search(r"\.card\.confirm \{[^}]*white-space: pre-wrap", HTML)
    assert 'setConfirmPending("")' in JS   # carte close : aucun nonce gardé
    assert 'nativeCall("setConfirmPending", id, nonce || "")' in ASSEMBLED


def test_pending_card_is_shown_again_when_the_page_reopens():
    # Une page rouverte (depuis la notification d'un texte long) relit l'événement confirm et le remontre si l'agent attend.
    assert "replayedCard" in JS and "showReplayedCard" in JS
    # Rien ne la remontre si un message de réponse, d'erreur ou de fin l'a close depuis.
    assert '["user", "reply", "idle", "error"].includes(event.type)' in JS
