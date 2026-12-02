"""1.63 partie 1 : le bloc « Moi » n'est plus dans la page ; le serveur garde /api/self tel quel."""
from pathlib import Path

from tests.test_self_accounts import call, srv  # noqa: F401

HTML = (Path(__file__).resolve().parent.parent / "jarvis" / "ui" / "index.html").read_text(encoding="utf-8")


def test_t1_1_self_block_is_gone_from_the_page():
    for gone in ('id="self-box"', "renderSelf", "loadSelf", "changeSelf", "SELF_ERRORS", "Ajouter à Moi", "Tes autres numéros",
                 "Aucun compte pour l'instant."):
        assert gone not in HTML, gone


def test_t1_2_the_page_no_longer_calls_api_self():
    assert "/api/self" not in HTML


def test_t1_3_server_side_is_unchanged(srv):  # noqa: F811
    port, key, _ = srv
    status, view = call(port, key, "GET", "/api/self")
    assert status == 200 and {"accounts", "candidates", "max"} <= set(view)
