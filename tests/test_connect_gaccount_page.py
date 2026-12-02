"""1.48 L6 : bloc « Compte Google » (Connexions) et journal du rangement des mails.

Les attentes viennent de notes internes (L6), pas du code. Fonctions pures de la page lancées par node.
"""
import json
import re
import shutil
import subprocess
from pathlib import Path

import pytest

PAGE = Path(__file__).resolve().parent.parent / "jarvis" / "ui" / "index.html"
HTML = PAGE.read_text(encoding="utf-8")
NODE = shutil.which("node")


def _between(begin: str, end: str) -> str:
    start = HTML.index(begin)
    return HTML[start:HTML.index(end, start)]


def _pure(expression: str):
    if NODE is None:
        pytest.skip("node absent")
    code = _between("// v148-pure:begin", "// v148-pure:end")
    script = "%s\nprocess.stdout.write(JSON.stringify(%s));" % (code, expression)
    out = subprocess.run([NODE, "-"], input=script.encode("utf-8"), capture_output=True, timeout=30, check=True)
    return json.loads(out.stdout.decode("utf-8"))


def _fn(name: str) -> str:
    start = HTML.index(name)
    return HTML[start:HTML.index("\n  }\n", start)]


def _connect_body() -> str:
    return HTML[HTML.index('$("google-connect").onclick'):HTML.index('$("google-disconnect").onclick')]


def test_block_is_inside_the_connexions_view_and_secret_field_is_a_password_field():
    view = _between('data-view="connexions"', 'data-view="memoire"')
    assert 'id="google-box"' in view
    assert re.search(r'<input id="google-client-secret" type="password" autocomplete="off"', view)
    assert 'id="google-connect"' in view and 'id="google-disconnect"' in view and 'id="google-log"' in view


def test_client_id_pattern_matches_the_contract():
    assert _pure('googleIdOk("123456789012-abcdefghij.apps.googleusercontent.com")') is True
    for bad in ("", "abc", "12345-abcdefghij.apps.googleusercontent.com", "123456789012-ABCDEFGHIJ.apps.googleusercontent.com",
                "123456789012-abcdefghij.apps.googleusercontent.com.evil.com", "123456789012-abc.apps.googleusercontent.com"):
        assert _pure("googleIdOk(%s)" % json.dumps(bad)) is False, bad


def test_secret_up_to_100_characters_and_empty_allowed():
    assert _pure("googleSecretOk('')") is True
    assert _pure("googleSecretOk('x'.repeat(100))") is True
    assert _pure("googleSecretOk('x'.repeat(101))") is False


def test_only_a_google_https_address_is_ever_opened():
    assert _pure('googleAuthUrlOk("https://accounts.google.com/o/oauth2/v2/auth?x=1")') is True
    for bad in ("http://accounts.google.com/x", "https://accounts.google.com.evil.com/x", "javascript:alert(1)", None):
        assert _pure("googleAuthUrlOk(%s)" % json.dumps(bad)) is False, bad
    body = _connect_body()
    assert "location.href = data.auth_url" in body and body.index("googleAuthUrlOk(data.auth_url)") < body.index("location.href")


def test_secret_is_cleared_before_the_request_and_never_stored():
    body = _connect_body()
    assert body.index('$("google-client-secret").value = ""') < body.index('api("/api/google/connect"')
    block = _between("// --- L6 : compte Google", "// --- L8")
    for forbidden in ("localStorage", "sessionStorage", "console."):
        assert forbidden not in block
    assert block.count("secret") == block.count("secret") and "google.secret" not in block


def test_status_polled_every_3_seconds_only_while_pending_and_visible():
    body = _fn("async function googleLoad")
    # 1.50 : la relève dure aussi pendant les 2 minutes qui suivent le clic (le retour passe par l'app)
    assert "(!data.connected || data.relink === true) && (data.pending === true || googleWatching()) && googleViewVisible()" in body and "setTimeout(googleLoad, 3000)" in body
    assert "googleStopPolling()" in _fn("function showView")           # quitter la vue arrête le sondage
    assert 'if (!data || typeof data.connected !== "boolean") { google.status = null; renderGoogle(); return; }' in body   # ancien serveur : masqué


def test_every_failure_code_has_a_french_sentence_and_http_n_is_handled():
    for code in ("not_connected", "bad_client", "denied", "state", "exchange", "revoked", "network", "quota"):
        assert _pure("googleErrorText(%s)" % json.dumps(code)), code
    assert _pure('googleErrorText("http_503")') == "Google a répondu par une erreur (503)."
    assert _pure('googleErrorText("n_importe_quoi")') == "La connexion à Google a échoué."
    assert _pure('googleErrorText("")') == ""


def test_scopes_are_named_without_showing_urls():
    assert _pure('googleScopesText(["https://www.googleapis.com/auth/gmail.modify", "https://www.googleapis.com/auth/calendar.events", "https://www.googleapis.com/auth/tasks"])') == "Gmail, Agenda, Tâches"
    assert _pure("googleScopesText(null)") == ""


def test_mail_log_shows_date_fixed_label_and_undo_never_a_mail_text():
    assert _pure('googleLogLabel("pub_archive")') == "Publicité rangée"
    assert _pure('googleLogLabel("autre")') == "Mail rangé"
    assert _pure('googleLogIdOk("g00000001")') is True and _pure('googleLogIdOk("x1")') is False
    body = _fn("function buildGoogleLogRow")
    for forbidden in (".subject", ".sender", ".snippet", ".msg", ".from", ".objet"):
        assert forbidden not in body
    assert 'api("/api/google/mail/undo", { id: entry.id })' in body and "Annulé." in body
    assert 'api("/api/google/mail/log?limit=50")' in HTML


def test_disconnect_posts_empty_object_and_tells_if_google_was_revoked():
    body = HTML[HTML.index('$("google-disconnect").onclick'):HTML.index("// --- L8")]
    assert 'api("/api/google/disconnect", {})' in body
    assert "L'accès a aussi été retiré chez Google." in body and "Je n'ai pas pu retirer l'accès chez Google" in body


def test_new_texts_use_tutoiement():
    block = _between("// --- L6 : compte Google", "// --- L8")
    assert not re.search(r"\b(vous|votre|vos)\b", block)
