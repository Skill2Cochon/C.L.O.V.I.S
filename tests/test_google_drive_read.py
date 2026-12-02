"""1.54 : le Drive en lecture générale (`google_drive.search` et `google_drive.read`). Aucun réseau : transport simulé."""
from __future__ import annotations

import json
import urllib.parse

import pytest

from clovis import google_drive
from clovis.google_auth import GoogleError

DOC, SHEET = "application/vnd.google-apps.document", "application/vnd.google-apps.spreadsheet"
FOLDER = "application/vnd.google-apps.folder"


class Auth:
    """Compte factice : `fetch` rend les réponses JSON prévues dans l'ordre."""

    def __init__(self, replies=()):
        self.replies, self.calls = list(replies), []

    def access_token(self):
        return "tok"

    def force_refresh(self):
        return "tok2"

    def fetch(self, method, url, headers, body, timeout):
        self.calls.append((method, url))
        status, payload = self.replies.pop(0)
        return status, json.dumps(payload).encode()


def params(url):
    return dict(urllib.parse.parse_qsl(urllib.parse.urlsplit(url).query))


class Sink:
    def __init__(self):
        self.data = bytearray()

    def write(self, block):
        self.data += block


def streamer(*replies):
    queue, calls = list(replies), []

    def stream(url, headers, timeout):
        calls.append(url)
        status, head, blocks = queue.pop(0)
        return status, head, iter(blocks)

    stream.calls = calls
    return stream


def meta(mime, size=None, parents=("P1",), trashed=False):
    body = {"id": "FILE1", "mimeType": mime, "parents": list(parents), "trashed": trashed}
    if size is not None:
        body["size"] = str(size)
    return 200, body


NO_TOPO = (200, {"files": []})


# ---------------------------------------------------------------- recherche
def test_search_sends_a_name_and_text_query_without_trash_folders_and_the_topo_folder():
    auth = Auth([(200, {"files": [{"id": "T1"}]}),
                 (200, {"files": [{"id": "A", "name": "Plan", "mimeType": "text/plain", "size": "10",
                                   "modifiedTime": "2026-11-01T10:00:00Z", "extra": "x"}]})])
    found = google_drive.search(auth, "plan d'été")
    assert found == [{"id": "A", "name": "Plan", "mimeType": "text/plain", "size": "10",
                      "modifiedTime": "2026-11-01T10:00:00Z"}]
    lookup, listing = params(auth.calls[0][1]), params(auth.calls[1][1])
    assert lookup["q"] == ("name = 'Clovis-topo' and mimeType = 'application/vnd.google-apps.folder' "
                           "and trashed = false")
    query = listing["q"]
    assert "(name contains 'plan' or fullText contains 'plan')" in query
    assert "(name contains 'd\\'été' or fullText contains 'd\\'été')" in query
    assert "trashed = false" in query and "mimeType != 'application/vnd.google-apps.folder'" in query
    assert "not 'T1' in parents" in query
    assert listing["fields"] == "files(id,name,mimeType,size,modifiedTime,parents)" and listing["pageSize"] == "10"
    assert {method for method, _ in auth.calls} == {"GET"}


def test_search_never_returns_more_than_ten_results():
    files = [{"id": "F%d" % n, "name": "n", "mimeType": "text/plain"} for n in range(25)]
    assert len(google_drive.search(Auth([NO_TOPO, (200, {"files": files})]), "x")) == 10


@pytest.mark.parametrize("words", ["", "   ", "\x00\x01", None, 5])
def test_an_empty_or_invalid_query_never_reaches_google(words):
    auth = Auth()
    with pytest.raises(GoogleError) as error:
        google_drive.search(auth, words)
    assert error.value.code == "requete" and auth.calls == []


def test_search_bounds_the_number_and_length_of_terms():
    auth = Auth([NO_TOPO, (200, {"files": []})])
    google_drive.search(auth, " ".join(["mot%d" % n for n in range(20)]) + " " + "z" * 500)
    assert params(auth.calls[1][1])["q"].count("fullText contains") <= google_drive.TERMS_MAX
    assert "z" * (google_drive.TERM_MAX + 1) not in auth.calls[1][1]


def test_search_drops_a_result_that_lives_in_the_topo_folder():
    auth = Auth([(200, {"files": [{"id": "T1"}]}), (200, {"files": [
        {"id": "A", "name": "a", "mimeType": "text/plain", "parents": ["T1"]},
        {"id": "B", "name": "b", "mimeType": "text/plain", "parents": ["P"]}]})])
    assert [item["id"] for item in google_drive.search(auth, "a")] == ["B"]


def test_search_scope_missing_is_drive_scope():
    body = {"error": {"errors": [{"reason": "insufficientPermissions"}]}}
    with pytest.raises(GoogleError) as error:
        google_drive.search(Auth([(403, body)]), "x")
    assert error.value.code == "drive_scope"


# ---------------------------------------------------------------- lecture
def test_a_google_doc_is_exported_as_plain_text():
    auth, stream = Auth([meta(DOC), NO_TOPO]), streamer((200, {}, [b"Bonjour ", b"le monde"]))
    result = google_drive.read(auth, "FILE1", stream)
    assert result["kind"] == "doc" and result["text"] == "Bonjour le monde" and result["clipped"] is False
    assert stream.calls == ["https://www.googleapis.com/drive/v3/files/FILE1/export?mimeType=text%2Fplain"]


def test_a_sheet_is_exported_as_csv_and_clipped_at_20_kib():
    auth = Auth([meta(SHEET), NO_TOPO])
    stream = streamer((200, {}, [b"a,b\n" * 10000]))
    result = google_drive.read(auth, "FILE1", stream)
    assert stream.calls == ["https://www.googleapis.com/drive/v3/files/FILE1/export?mimeType=text%2Fcsv"]
    assert result["kind"] == "sheet" and result["clipped"] is True and len(result["text"].encode()) <= 20 * 1024


@pytest.mark.parametrize("mime", ["text/plain", "text/markdown", "text/x-markdown"])
def test_a_text_or_markdown_file_is_read_with_alt_media(mime):
    stream = streamer((200, {"Content-Length": "5"}, [b"salut"]))
    result = google_drive.read(Auth([meta(mime, 5), NO_TOPO]), "FILE1", stream)
    assert result["text"] == "salut" and stream.calls == ["https://www.googleapis.com/drive/v3/files/FILE1?alt=media"]


def test_the_text_given_to_the_model_is_cut_at_8000_characters_and_says_so():
    big = ("é" * 9000).encode()
    result = google_drive.read(Auth([meta("text/plain", len(big)), NO_TOPO]), "FILE1",
                               streamer((200, {}, [big])))
    assert len(result["text"]) == google_drive.TEXT_OUT_MAX == 8000 and result["clipped"] is True


def test_a_file_above_5_mib_is_refused_before_any_download():
    stream = streamer()
    with pytest.raises(GoogleError) as error:
        google_drive.read(Auth([meta("text/plain", 5 * 1024 * 1024 + 1), NO_TOPO]), "FILE1", stream)
    assert error.value.code == "trop_gros" and stream.calls == []


def test_a_stream_that_grows_past_5_mib_is_cut_off():
    blocks = [b"x" * (1024 * 1024)] * 6
    with pytest.raises(GoogleError) as error:
        google_drive.read(Auth([meta(DOC), NO_TOPO]), "FILE1", streamer((200, {}, blocks)))
    assert error.value.code == "trop_gros"


@pytest.mark.parametrize("mime", ["image/png", "application/zip", FOLDER, "video/mp4"])
def test_other_types_are_not_readable_and_nothing_is_downloaded(mime):
    stream = streamer()
    with pytest.raises(GoogleError) as error:
        google_drive.read(Auth([meta(mime, 10), NO_TOPO]), "FILE1", stream)
    assert error.value.code == "type_illisible" and stream.calls == []


def test_a_pdf_is_read_by_pdftotext_when_it_exists(monkeypatch):
    seen = []
    monkeypatch.setattr(google_drive, "_pdf_text", lambda data: seen.append(data) or "texte du pdf")
    result = google_drive.read(Auth([meta("application/pdf", 4), NO_TOPO]), "FILE1",
                               streamer((200, {}, [b"%PDF"])))
    assert result["kind"] == "pdf" and result["text"] == "texte du pdf" and seen == [b"%PDF"]


def test_a_pdf_without_pdftotext_gives_a_clear_code_and_downloads_nothing(monkeypatch):
    monkeypatch.setattr(google_drive.shutil, "which", lambda name: None)
    stream = streamer()
    with pytest.raises(GoogleError) as error:
        google_drive.read(Auth([meta("application/pdf", 4), NO_TOPO]), "FILE1", stream)
    assert error.value.code == "pdf_absent" and stream.calls == []


def test_a_file_of_the_topo_folder_or_in_the_trash_is_not_found():
    for answer, listing in ((meta("text/plain", 1, parents=("T1",)), (200, {"files": [{"id": "T1"}]})),
                            (meta("text/plain", 1, trashed=True), NO_TOPO)):
        stream = streamer()
        with pytest.raises(GoogleError) as error:
            google_drive.read(Auth([answer, listing]), "FILE1", stream)
        assert error.value.code == "introuvable" and stream.calls == []


@pytest.mark.parametrize("file_id", ["", "../x", "a b", "x" * 200, None, 5])
def test_a_bad_identifier_never_reaches_google(file_id):
    auth = Auth()
    with pytest.raises(GoogleError) as error:
        google_drive.read(auth, file_id, streamer())
    assert error.value.code == "introuvable" and auth.calls == []


def test_unknown_file_scope_and_network_codes():
    with pytest.raises(GoogleError) as error:
        google_drive.read(Auth([(404, {})]), "FILE1", streamer())
    assert error.value.code == "introuvable"
    body = {"error": {"errors": [{"reason": "insufficientPermissions"}]}}
    with pytest.raises(GoogleError) as error:
        google_drive.read(Auth([(403, body)]), "FILE1", streamer())
    assert error.value.code == "drive_scope"

    def broken(url, headers, timeout):
        raise OSError("hors ligne")

    with pytest.raises(GoogleError) as error:
        google_drive.read(Auth([meta("text/plain", 3), NO_TOPO]), "FILE1", broken)
    assert error.value.code == "network"


def test_a_redirect_on_an_export_is_refused():
    with pytest.raises(GoogleError) as error:
        google_drive.read(Auth([meta(DOC), NO_TOPO]), "FILE1",
                          streamer((302, {"Location": "https://evil.example/"}, [b""])))
    assert error.value.code == "redirection"


def test_the_caps_are_the_documented_ones():
    assert (google_drive.READ_MAX, google_drive.SHEET_MAX, google_drive.TEXT_OUT_MAX, google_drive.SEARCH_MAX) == (
        5 * 1024 * 1024, 20 * 1024, 8000, 10)
