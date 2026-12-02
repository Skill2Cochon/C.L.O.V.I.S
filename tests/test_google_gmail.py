"""Gmail : history.list, classement par catégories, rangement et annulation. `fetch` simulé, aucun réseau."""
from __future__ import annotations

import json
import time
import urllib.parse

import pytest

from jarvis import gmail
from jarvis.google_auth import GoogleAuth

GM = "https://gmail.googleapis.com/gmail/v1/users/me"


class Fake:
    """Mini Gmail : boîte de réception, libellés, historique."""

    def __init__(self) -> None:
        self.messages: dict[str, dict] = {}
        self.history: list[str] = []
        self.history_status = 200
        self.labels: list[dict] = []
        self.calls: list[tuple[str, str, object]] = []
        self.fail_modify = False

    def add(self, mid: str, labels: list[str], sender="Un Expéditeur <a@b.example>", subject="Sujet", snippet="Extrait") -> None:
        self.messages[mid] = {"id": mid, "threadId": "t" + mid, "labelIds": labels, "snippet": snippet,
                              "payload": {"headers": [{"name": "From", "value": sender}, {"name": "Subject", "value": subject}]}}
        self.history.append(mid)

    def __call__(self, method, url, headers, body, timeout):
        payload = json.loads(body) if body else None
        self.calls.append((method, url, payload))
        path = urllib.parse.urlsplit(url).path.replace("/gmail/v1/users/me", "")
        if url.startswith("https://oauth2.googleapis.com/token"):
            return 200, json.dumps({"access_token": "at", "expires_in": 3600}).encode()
        if path == "/profile":
            return self._ok({"historyId": "100"})
        if path == "/history":
            if self.history_status != 200:
                return self.history_status, b"{}"
            return self._ok({"historyId": "200", "history": [{"messagesAdded": [{"message": {"id": m}}]} for m in self.history]})
        if path == "/labels" and method == "GET":
            return self._ok({"labels": self.labels})
        if path == "/labels" and method == "POST":
            self.labels.append({"id": "Label_7", "name": payload["name"]})
            return self._ok({"id": "Label_7", "name": payload["name"]})
        if path.endswith("/modify"):
            if self.fail_modify:
                return 500, b"{}"
            mid = path.split("/")[2]
            labels = self.messages[mid]["labelIds"]
            for r in payload["removeLabelIds"]:
                if r in labels:
                    labels.remove(r)
            labels.extend(a for a in payload["addLabelIds"] if a not in labels)
            return self._ok({})
        if path.startswith("/messages/"):
            mid = path.split("/")[2]
            return (200, json.dumps(self.messages[mid]).encode()) if mid in self.messages else (404, b"{}")
        return 404, b"{}"

    @staticmethod
    def _ok(obj):
        return 200, json.dumps(obj).encode()


@pytest.fixture
def env(tmp_path):
    fake = Fake()
    path = tmp_path / "google.json"
    path.write_text(json.dumps({"version": 1, "client_id": "c", "refresh_token": "rt", "access_token": "at",
                                "access_expires": int(time.time()) + 3000, "scopes": [], "connected_at": 1, "gmail": {}}))
    auth = GoogleAuth(path, fake)
    yield auth, fake
    auth.close()


def known(sender: str) -> bool:
    return "ami@" in sender


def test_first_pass_reads_current_point_and_processes_nothing(env):
    auth, fake = env
    fake.add("old", ["INBOX", "CATEGORY_PROMOTIONS"])
    result = gmail.sync(auth, known)
    assert result == gmail.SyncResult((), (), 0, 0, "")
    assert auth.gmail_state()["history_id"] == "100"
    assert not any("/history" in c[1] or "/modify" in c[1] for c in fake.calls)


def test_classification_by_categories(env):
    auth, fake = env
    auth.save_gmail_state({"history_id": "100"})
    fake.add("m1", ["INBOX", "CATEGORY_PROMOTIONS"], subject="Soldes")
    fake.add("m2", ["INBOX", "CATEGORY_UPDATES"])
    fake.add("m3", ["INBOX", "CATEGORY_SOCIAL"])
    fake.add("m4", ["INBOX", "CATEGORY_FORUMS"])
    fake.add("m5", ["INBOX", "CATEGORY_PERSONAL"], sender="Ami <ami@x.example>")
    fake.add("m6", ["INBOX"], sender="Ami <ami@x.example>")
    result = gmail.sync(auth, known)
    assert result.error == "" and result.ads == 1 and result.to_model == 0
    assert [i.id for i in result.notices] == ["m2", "m3", "m4"]
    assert [i.id for i in result.personal] == ["m5", "m6"]
    assert all(i.category == "perso" for i in result.personal) and all(i.category == "notif" for i in result.notices)
    assert auth.gmail_state()["history_id"] == "200"


def test_ad_gets_label_and_leaves_inbox_never_trash(env):
    auth, fake = env
    auth.save_gmail_state({"history_id": "100"})
    fake.add("m1", ["INBOX", "CATEGORY_PROMOTIONS"])
    gmail.sync(auth, known)
    assert fake.messages["m1"]["labelIds"] == ["CATEGORY_PROMOTIONS", "Label_7"]
    assert fake.labels == [{"id": "Label_7", "name": "Jarvis/Publicité"}]
    sent = [c[2] for c in fake.calls if c[1].endswith("/modify")]
    assert sent == [{"addLabelIds": ["Label_7"], "removeLabelIds": ["INBOX"]}]
    assert not any("trash" in c[1].lower() or "TRASH" in json.dumps(c[2]) for c in fake.calls)
    state = auth.gmail_state()
    assert state["label_id"] == "Label_7"
    assert state["sorted"] == [{"id": "g00000001", "msg": "m1", "action": "pub_archive", "at": state["sorted"][0]["at"], "undone": False}]


def test_existing_label_is_reused(env):
    auth, fake = env
    fake.labels.append({"id": "Label_3", "name": "Jarvis/Publicité"})
    auth.save_gmail_state({"history_id": "100"})
    fake.add("m1", ["INBOX", "CATEGORY_PROMOTIONS"])
    gmail.sync(auth, known)
    assert "Label_3" in fake.messages["m1"]["labelIds"]
    assert not any(c[0] == "POST" and c[1].endswith("/labels") for c in fake.calls)


def test_doubt_uses_model_with_bounded_fields(env):
    auth, fake = env
    auth.save_gmail_state({"history_id": "100"})
    fake.add("m1", ["INBOX"], sender="x" * 300, subject="s" * 500, snippet="e" * 900)
    fake.add("m2", ["INBOX"])
    fake.add("m3", ["INBOX"])
    seen = []
    verdicts = {"m1": "perso", "m2": "pub", "m3": "n'importe quoi"}

    def doubt(item):
        seen.append(item)
        return verdicts[item.id]

    result = gmail.sync(auth, known, doubt)
    assert result.to_model == 3 and result.ads == 1
    assert [i.id for i in result.personal] == ["m1"] and [i.id for i in result.notices] == ["m3"]
    first = seen[0]
    assert (len(first.sender), len(first.subject), len(first.snippet)) == (120, 200, 300)
    assert "INBOX" not in fake.messages["m2"]["labelIds"] and "INBOX" in fake.messages["m3"]["labelIds"]


def test_doubt_without_model_or_with_failing_model_is_notice(env):
    auth, fake = env
    auth.save_gmail_state({"history_id": "100"})
    fake.add("m1", ["INBOX"])
    result = gmail.sync(auth, known)
    assert [i.id for i in result.notices] == ["m1"] and result.to_model == 0
    fake.add("m2", ["INBOX"])

    def broken(item):
        raise RuntimeError("modèle en panne")

    auth.save_gmail_state({"history_id": "100"})
    fake.history = ["m2"]
    result = gmail.sync(auth, known, broken)
    assert [i.id for i in result.notices] == ["m2"] and result.to_model == 1


def test_non_inbox_sent_and_missing_messages_are_skipped(env):
    auth, fake = env
    auth.save_gmail_state({"history_id": "100"})
    fake.add("m1", ["SENT"])
    fake.add("m2", ["INBOX", "DRAFT"])
    fake.add("m3", ["CATEGORY_UPDATES"])
    fake.history.append("disparu")
    result = gmail.sync(auth, known)
    assert result == gmail.SyncResult((), (), 0, 0, "")


def test_lost_history_resets_point(env):
    auth, fake = env
    auth.save_gmail_state({"history_id": "1"})
    fake.history_status = 404
    assert gmail.sync(auth, known).error == ""
    assert auth.gmail_state()["history_id"] == "100"


def test_errors_never_raise_and_point_does_not_advance(env):
    auth, fake = env
    auth.save_gmail_state({"history_id": "100"})
    fake.add("m1", ["INBOX", "CATEGORY_PROMOTIONS"])
    fake.fail_modify = True
    assert gmail.sync(auth, known).error == "http_500"
    assert auth.gmail_state()["history_id"] == "100"
    fake.history_status = 429
    assert gmail.sync(auth, known).error == "quota"


def test_not_connected_is_error_code(tmp_path):
    auth = GoogleAuth(tmp_path / "none.json", Fake())
    assert gmail.sync(auth, known).error == "not_connected"


def test_sorted_log_and_undo(env):
    auth, fake = env
    auth.save_gmail_state({"history_id": "100"})
    fake.add("m1", ["INBOX", "CATEGORY_PROMOTIONS"])
    fake.add("m2", ["INBOX", "CATEGORY_PROMOTIONS"])
    gmail.sync(auth, known)
    log = gmail.sorted_log(auth)
    assert [e["id"] for e in log] == ["g00000002", "g00000001"]
    assert set(log[0]) == {"id", "action", "at", "undone"}
    assert len(gmail.sorted_log(auth, 1)) == 1
    assert gmail.undo(auth, "g00000001") == 200
    assert "INBOX" in fake.messages["m1"]["labelIds"] and "Label_7" not in fake.messages["m1"]["labelIds"]
    assert gmail.undo(auth, "g00000001") == 409
    assert gmail.undo(auth, "g99999999") == 404
    assert gmail.sorted_log(auth)[1]["undone"] is True
    fake.fail_modify = True
    assert gmail.undo(auth, "g00000002") == 502
    assert gmail.sorted_log(auth)[0]["undone"] is False


def test_sorted_is_bounded_by_count_and_age(env):
    auth, fake = env
    old = int(time.time()) - 31 * 86400
    entries = [{"id": f"g{i:08d}", "msg": f"x{i}", "action": "pub_archive", "at": old if i == 1 else int(time.time()), "undone": False}
               for i in range(1, 206)]
    auth.save_gmail_state({"history_id": "100", "label_id": "Label_7", "sorted": entries})
    fake.add("m1", ["INBOX", "CATEGORY_PROMOTIONS"])
    gmail.sync(auth, known)
    kept = auth.gmail_state()["sorted"]
    assert len(kept) == 200 and kept[-1]["id"] == "g00000206" and kept[-1]["msg"] == "m1"
    assert all(e["id"] != "g00000001" for e in kept)


def test_log_line_has_counts_only(env, caplog):
    auth, fake = env
    auth.save_gmail_state({"history_id": "100"})
    fake.add("m1", ["INBOX", "CATEGORY_PROMOTIONS"], subject="SECRET-OBJET", sender="secret@x.example")
    with caplog.at_level("INFO"):
        gmail.sync(auth, known)
        gmail.undo(auth, "g00000001")
    assert "gmail : 1 nouveaux, 1 publicités rangées, 0 notifications, 0 personnels, 0 au modèle" in caplog.text
    assert "gmail : annulation (g00000001)" in caplog.text
    assert "SECRET" not in caplog.text and "secret@" not in caplog.text
