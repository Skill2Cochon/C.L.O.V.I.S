"""Fond d'écran : adresse refusée avant tout réseau, téléchargement durci, signature du « oui » vocal (cahier 1.73 § 2.6).

Aucun réseau : la résolution (`socket.getaddrinfo`) et l'ouvreur HTTP sont remplacés. Noms et adresses inventés.
"""
import hashlib
import hmac
import io
import urllib.error

import pytest

from jarvis import phone, phone_bridge, policy

SECRET = "A" * 21 + "b-_" + "c" * 19
PUBLIC = "93.184.216.34"


# ---------------------------------------------------------------- règle d'adresse

@pytest.mark.parametrize("source", [
    "http://exemple.org/a.png",
    "HTTP://exemple.org/a.png",
    "ftp://exemple.org/a.png",
    "file:///etc/passwd",
    "content://media/external/1",
    "/sdcard/DCIM/a.png",
    "C:\\Users\\x\\a.png",
    "a.png",
    "",
    "   ",
    "https://",
    "https:///a.png",
    "https://localhost/a.png",
    "https://LOCALHOST./a.png",
    "https://intranet/a.png",
    "https://127.0.0.1/a.png",
    "https://8.8.8.8/a.png",              # un littéral IP est refusé même public
    "https://[::1]/a.png",
    "https://[2606:4700::1111]/a.png",
    "https://[::ffff:127.0.0.1]/a.png",
    "https://2130706433/a.png",           # entier
    "https://0x7f000001/a.png",           # hexadécimal
    "https://0x7f.1/a.png",
    "https://017700000001/a.png",         # octal
    "https://127.1/a.png",
    "https://box.local/a.png",
    "https://truc.localhost/a.png",
    "https://api.internal/a.png",
    "https://nas.lan/a.png",
    "https://routeur.home/a.png",
    "https://1.0.0.127.in-addr.arpa/a.png",
    "https://exemple.org/a b.png",
    "https://exemple.org\\@127.0.0.1/a.png",
])
def test_wallpaper_refuses_http_file_local_private_numeric(source):
    assert policy.wallpaper_refusal(source) == policy.WALLPAPER_REFUSAL


@pytest.mark.parametrize("source", [
    "https://exemple.org/photo.png",
    "https://cdn.exemple.org/a/b/c.jpg?x=1",
    "HTTPS://Exemple.ORG:8443/a.png",
    "https://exemple.co.uk/a.png",
])
def test_wallpaper_accepts_a_public_https_address(source):
    assert policy.wallpaper_refusal(source) is None


def test_host_is_private_on_names_and_literals():
    for host in ("localhost", "intranet", "10.0.0.5", "192.168.1.1", "172.16.0.1", "127.0.0.1", "169.254.1.1",
                 "0.0.0.0", "100.64.0.1", "224.0.0.1", "240.0.0.1", "::1", "fe80::1", "fc00::1", "ff02::1",
                 "::ffff:10.0.0.1", "[::1]", "box.local", "x.arpa", ""):
        assert policy.host_is_private(host), host
    for host in (PUBLIC, "8.8.8.8", "2606:4700::1111", "exemple.org", "cdn.exemple.org"):
        assert not policy.host_is_private(host), host


# ---------------------------------------------------------------- téléchargement

class FakeOpener:
    """Rend les réponses prévues dans l'ordre ; garde les adresses demandées."""

    def __init__(self, steps):
        self.steps = list(steps)
        self.asked = []

    def open(self, request, timeout=None):
        self.asked.append(request.full_url)
        step = self.steps.pop(0)
        if isinstance(step, tuple):   # redirection
            raise urllib.error.HTTPError(request.full_url, step[0], "Redirect", {"Location": step[1]}, io.BytesIO())
        return io.BytesIO(step)


@pytest.fixture
def web(monkeypatch):
    """Réseau factice : tout nom se résout en adresse publique sauf indication contraire."""
    state = {"resolutions": [], "map": {}}

    def getaddrinfo(host, port, *args, **kwargs):
        state["resolutions"].append(host)
        return [(2, 1, 6, "", (a, port)) for a in state["map"].get(host, [PUBLIC])]

    monkeypatch.setattr(phone_bridge.socket, "getaddrinfo", getaddrinfo)

    def install(steps):
        opener = FakeOpener(steps)
        monkeypatch.setattr(phone_bridge, "_wallpaper_opener", lambda: opener)
        return opener

    state["install"] = install
    return state


def test_download_gets_a_public_https_image_and_resolves_each_hop(web):
    opener = web["install"]([(302, "/b.png"), (301, "https://cdn.exemple.org/c.png"), b"IMAGE"])
    assert phone_bridge._download("https://exemple.org/a.png") == b"IMAGE"
    assert opener.asked == ["https://exemple.org/a.png", "https://exemple.org/b.png", "https://cdn.exemple.org/c.png"]
    assert web["resolutions"] == ["exemple.org", "exemple.org", "cdn.exemple.org"]


def test_download_refuses_private_resolution_and_http_redirect(web):
    for address in ("10.0.0.5", "127.0.0.1", "169.254.169.254", "192.168.1.1", "::1", "fe80::1", "224.0.0.1",
                    "0.0.0.0", "100.64.0.1"):
        web["map"]["piege.exemple.org"] = [address]
        opener = web["install"]([b"IMAGE"])
        with pytest.raises(phone.PhoneError) as raised:
            phone_bridge._download("https://piege.exemple.org/a.png")
        assert str(raised.value) == policy.WALLPAPER_REFUSAL
        assert opener.asked == [], address               # refusé AVANT la requête
    # une seule adresse privée parmi plusieurs suffit à refuser
    web["map"]["double.exemple.org"] = [PUBLIC, "10.0.0.5"]
    opener = web["install"]([b"IMAGE"])
    with pytest.raises(phone.PhoneError):
        phone_bridge._download("https://double.exemple.org/a.png")
    assert opener.asked == []
    # redirection vers http, vers un littéral IP, vers un nom qui se résout en privé : refusées
    web["map"]["interne.exemple.org"] = ["192.168.0.9"]
    for target in ("http://exemple.org/b.png", "https://127.0.0.1/b.png", "https://interne.exemple.org/b.png",
                   "file:///etc/passwd", "ftp://exemple.org/b.png"):
        opener = web["install"]([(302, target), b"IMAGE"])
        with pytest.raises(phone.PhoneError) as raised:
            phone_bridge._download("https://exemple.org/a.png")
        assert str(raised.value) == policy.WALLPAPER_REFUSAL, target
        assert opener.asked == ["https://exemple.org/a.png"], target


def test_download_refuses_http_and_a_literal_address_at_the_start(web):
    opener = web["install"]([b"IMAGE"])
    for link in ("http://exemple.org/a.png", "https://127.0.0.1/a.png", "https://localhost/a.png"):
        with pytest.raises(phone.PhoneError):
            phone_bridge._download(link)
    assert opener.asked == [] and web["resolutions"] == []


def test_download_allows_three_redirects_and_refuses_a_fourth(web):
    web["install"]([(302, "/1"), (302, "/2"), (302, "/3"), b"IMAGE"])
    assert phone_bridge._download("https://exemple.org/0") == b"IMAGE"
    opener = web["install"]([(302, "/1"), (302, "/2"), (302, "/3"), (302, "/4"), b"IMAGE"])
    with pytest.raises(phone.PhoneError):
        phone_bridge._download("https://exemple.org/0")
    assert len(opener.asked) == 4


def test_download_unresolvable_or_failing_is_unreachable_and_big_images_are_refused(web, monkeypatch):
    def broken(host, port, *args, **kwargs):
        raise OSError("pas de réseau")

    monkeypatch.setattr(phone_bridge.socket, "getaddrinfo", broken)
    with pytest.raises(phone.PhoneError, match="injoignable"):
        phone_bridge._download("https://exemple.org/a.png")
    monkeypatch.setattr(phone_bridge.socket, "getaddrinfo",
                        lambda host, port, *a, **k: [(2, 1, 6, "", (PUBLIC, port))])
    web["install"]([(302, "")])
    with pytest.raises(phone.PhoneError, match="injoignable"):
        phone_bridge._download("https://exemple.org/a.png")
    monkeypatch.setattr(phone_bridge, "WALLPAPER_MAX_BYTES", 10)
    web["install"]([b"x" * 11])
    with pytest.raises(phone.PhoneError, match="trop grosse"):
        phone_bridge._download("https://exemple.org/a.png")


def test_a_wallpaper_link_through_invoke_goes_through_the_same_checks(web, monkeypatch, tmp_path):
    monkeypatch.setattr(phone_bridge, "CONFIG_DIR", tmp_path)
    phone_bridge.reset()
    (tmp_path / "bridge.json").write_text('{"secret": "%s"}\n' % SECRET, encoding="utf-8")
    web["install"]([b"IMAGE"])
    with pytest.raises(phone.PhoneError):
        phone_bridge._wallpaper_bytes("http://exemple.org/a.png")
    phone_bridge.reset()


# ---------------------------------------------------------------- signature du « oui » vocal

def test_app_mac_is_none_without_bridge(monkeypatch, tmp_path):
    monkeypatch.setattr(phone_bridge, "CONFIG_DIR", tmp_path)
    phone_bridge.reset()
    assert phone_bridge.app_mac("jarvis-verdict\nc1\nn1\naccepte") is None
    (tmp_path / "bridge.json").write_text("pas du json", encoding="utf-8")
    assert phone_bridge.app_mac("x") is None
    phone_bridge.reset()


def test_app_mac_is_the_hmac_sha256_hex_of_the_current_key(monkeypatch, tmp_path):
    monkeypatch.setattr(phone_bridge, "CONFIG_DIR", tmp_path)
    phone_bridge.reset()
    (tmp_path / "bridge.json").write_text('{"secret": "%s"}\n' % SECRET, encoding="utf-8")
    message = "jarvis-verdict\ncarte-1\n0123456789abcdef\naccepte"
    expected = hmac.new(SECRET.encode("ascii"), message.encode("utf-8"), hashlib.sha256).hexdigest()
    assert phone_bridge.app_mac(message) == expected
    assert phone_bridge.app_mac(message) != phone_bridge.app_mac(message.replace("carte-1", "carte-2"))
    assert SECRET not in expected
    phone_bridge.reset()
