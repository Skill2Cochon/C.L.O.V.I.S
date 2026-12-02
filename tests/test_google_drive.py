"""1.51 : lecture seule du Drive (`google_drive`). Aucun réseau : transport simulé."""
from __future__ import annotations

import json
import re
import urllib.parse
from pathlib import Path

import pytest

from jarvis import google_drive
from jarvis.google_auth import GoogleError


class FakeAuth:
    """Compte relié factice : `fetch` rend les réponses prévues, dans l'ordre."""

    def __init__(self, replies=()):
        self.replies = list(replies)
        self.calls: list[tuple[str, str, dict]] = []
        self.refreshed = 0

    def access_token(self) -> str:
        return "tok-1"

    def force_refresh(self) -> str:
        self.refreshed += 1
        return "tok-2"

    def fetch(self, method, url, headers, body, timeout):
        self.calls.append((method, url, headers))
        status, payload = self.replies.pop(0)
        return status, json.dumps(payload).encode()


def query_of(url: str) -> dict:
    return dict(urllib.parse.parse_qsl(urllib.parse.urlsplit(url).query))


class Sink:
    def __init__(self):
        self.data = bytearray()

    def write(self, block):
        self.data += block


def streamer(*replies):
    """Transport de flux simulé : chaque réponse = (statut, en-têtes, liste de blocs)."""
    queue, calls = list(replies), []

    def stream(url, headers, timeout):
        calls.append((url, headers))
        status, headers_out, blocks = queue.pop(0)
        return status, headers_out, iter(blocks)

    stream.calls = calls
    return stream


# ---------------------------------------------------------------- dossier
def test_find_folder_sends_the_exact_request_and_returns_the_id():
    auth = FakeAuth([(200, {"files": [{"id": "F1"}]})])
    assert google_drive.find_folder(auth) == "F1"
    method, url, headers = auth.calls[0]
    params = query_of(url)
    assert method == "GET" and url.startswith("https://www.googleapis.com/drive/v3/files?")
    assert params["q"] == ("name = 'Jarvis-topo' and mimeType = 'application/vnd.google-apps.folder' "
                           "and 'root' in parents and trashed = false")
    assert params["fields"] == "files(id)" and params["pageSize"] == "2" and params["spaces"] == "drive"
    assert headers["Authorization"] == "Bearer tok-1"


@pytest.mark.parametrize("files", [[], [{"id": "a"}, {"id": "b"}]])
def test_zero_or_two_folders_give_none(files):
    assert google_drive.find_folder(FakeAuth([(200, {"files": files})])) is None


def test_list_day_sends_one_list_with_both_names_and_keeps_the_newest_of_each():
    auth = FakeAuth([(200, {"files": [
        {"id": "j2", "name": "topo-2026-11-28.json"}, {"id": "m2", "name": "topo-2026-11-28.mp3", "size": "5"},
        {"id": "j1", "name": "topo-2026-11-28.json"}, {"id": "x", "name": "autre.txt"}]})])
    result = google_drive.list_day(auth, "F1", "2026-11-28")
    assert result["json"]["id"] == "j2" and result["mp3"]["id"] == "m2"
    assert len(auth.calls) == 1
    params = query_of(auth.calls[0][1])
    assert params["q"] == ("'F1' in parents and trashed = false and "
                           "(name = 'topo-2026-11-28.json' or name = 'topo-2026-11-28.mp3')")
    assert params["fields"] == "files(id,name,size,sha256Checksum,modifiedTime)"
    assert params["orderBy"] == "modifiedTime desc" and params["pageSize"] == "10"


def test_list_day_with_nothing_gives_two_nones():
    assert google_drive.list_day(FakeAuth([(200, {"files": []})]), "F1", "2026-11-28") == {"json": None, "mp3": None}


def test_a_401_on_a_list_takes_one_new_token_then_retries():
    auth = FakeAuth([(401, {}), (200, {"files": [{"id": "F1"}]})])
    assert google_drive.find_folder(auth) == "F1"
    assert auth.refreshed == 1 and auth.calls[1][2]["Authorization"] == "Bearer tok-2"


def test_a_403_on_a_list_for_a_missing_scope_is_drive_scope():
    body = {"error": {"code": 403, "errors": [{"reason": "insufficientPermissions"}]}}
    with pytest.raises(GoogleError) as error:
        google_drive.find_folder(FakeAuth([(403, body)]))
    assert error.value.code == "drive_scope"


def test_other_403_and_404_on_a_list_are_plain_http_errors():
    with pytest.raises(GoogleError) as error:
        google_drive.find_folder(FakeAuth([(403, {"error": {"errors": [{"reason": "forbidden"}]}})]))
    assert error.value.code == "http_403"
    with pytest.raises(GoogleError) as error:
        google_drive.find_folder(FakeAuth([(404, {})]))
    assert error.value.code == "http_404"
    with pytest.raises(GoogleError) as error:
        google_drive.find_folder(FakeAuth([(403, {"error": {"errors": [{"reason": "rateLimitExceeded"}]}})]))
    assert error.value.code == "quota"


# ---------------------------------------------------------------- téléchargement
def test_download_copies_by_blocks_and_asks_for_alt_media():
    sink, stream = Sink(), streamer((200, {"Content-Length": "6"}, [b"abc", b"def"]))
    assert google_drive.download(FakeAuth(), "FILE", 100, sink, stream) == 6
    assert bytes(sink.data) == b"abcdef"
    url, headers = stream.calls[0]
    assert url == "https://www.googleapis.com/drive/v3/files/FILE?alt=media" and headers["Authorization"] == "Bearer tok-1"


def test_download_refuses_a_declared_size_above_the_cap_before_writing():
    sink = Sink()
    with pytest.raises(GoogleError) as error:
        google_drive.download(FakeAuth(), "F", 10, sink, streamer((200, {"content-length": "11"}, [b"x" * 11])))
    assert error.value.code == "trop_gros" and not sink.data


def test_download_refuses_a_lying_content_length_when_the_stream_grows_past_the_cap():
    with pytest.raises(GoogleError) as error:
        google_drive.download(FakeAuth(), "F", 10, Sink(), streamer((200, {"Content-Length": "3"}, [b"abc", b"d" * 20])))
    assert error.value.code == "trop_gros"


def test_the_real_cap_is_40_mib_and_the_card_cap_4096():
    assert google_drive.MP3_MAX == 40 * 1024 * 1024 and google_drive.JSON_MAX == 4096 and google_drive.FOLDER_NAME == "Jarvis-topo"
    with pytest.raises(GoogleError):
        google_drive.download(FakeAuth(), "F", google_drive.MP3_MAX, Sink(),
                              streamer((200, {"Content-Length": str(google_drive.MP3_MAX + 1)}, [])))


@pytest.mark.parametrize("status", [301, 302, 307, 308])
def test_a_redirect_is_refused_and_never_followed(status):
    stream = streamer((status, {"Location": "https://evil.example/x"}, [b""]))
    with pytest.raises(GoogleError) as error:
        google_drive.download(FakeAuth(), "F", 100, Sink(), stream)
    assert error.value.code == "redirection" and len(stream.calls) == 1


def test_a_401_takes_one_new_token_then_retries_once():
    auth, sink = FakeAuth(), Sink()
    stream = streamer((401, {}, [b"{}"]), (200, {"Content-Length": "2"}, [b"ok"]))
    assert google_drive.download(auth, "F", 100, sink, stream) == 2
    assert auth.refreshed == 1 and stream.calls[1][1]["Authorization"] == "Bearer tok-2"
    with pytest.raises(GoogleError) as error:
        google_drive.download(FakeAuth(), "F", 100, Sink(), streamer((401, {}, [b""]), (401, {}, [b""])))
    assert error.value.code == "http_401"


def test_a_403_for_a_missing_scope_is_drive_scope():
    body = json.dumps({"error": {"errors": [{"reason": "insufficientPermissions"}]}}).encode()
    with pytest.raises(GoogleError) as error:
        google_drive.download(FakeAuth(), "F", 100, Sink(), streamer((403, {}, [body])))
    assert error.value.code == "drive_scope"


def test_a_404_and_a_network_failure():
    with pytest.raises(GoogleError) as error:
        google_drive.download(FakeAuth(), "F", 100, Sink(), streamer((404, {}, [b"{}"])))
    assert error.value.code == "http_404"

    def broken(url, headers, timeout):
        raise OSError("coupé")

    with pytest.raises(GoogleError) as error:
        google_drive.download(FakeAuth(), "F", 100, Sink(), broken)
    assert error.value.code == "network"


def test_the_default_transport_refuses_a_foreign_host():
    with pytest.raises(OSError):
        google_drive._default_stream("https://evil.example/f?alt=media", {}, 1.0)
    with pytest.raises(OSError):
        google_drive._default_stream("http://www.googleapis.com/f", {}, 1.0)


# ---------------------------------------------------------------- aucune écriture
SOURCE = Path(google_drive.__file__).read_text(encoding="utf-8")


def test_the_module_never_writes_to_the_drive():
    assert not re.search(r"""["'](POST|PUT|PATCH|DELETE)["']""", SOURCE)
    assert re.findall(r"method\s*=\s*(\S+?)[,)]", SOURCE) == ['"GET"']
    methods = re.findall(r'api_json\(\s*auth\s*,\s*"([A-Z]+)"', SOURCE)
    assert methods and set(methods) == {"GET"}
    for forbidden in ("files.create", "files.update", "files.delete", "/upload/", "emptyTrash", "copy?", "/permissions"):
        assert forbidden not in SOURCE


def test_no_google_call_in_the_topo_modules_uses_a_write_method():
    root = Path(google_drive.__file__).parent
    for name in ("topo.py", "topo_rules.py", "topo_routes.py", "google_drive.py"):
        text = (root / name).read_text(encoding="utf-8")
        assert not re.search(r"""(api_json|fetch)\([^)]*["'](POST|PUT|PATCH|DELETE)["']""", text), name
