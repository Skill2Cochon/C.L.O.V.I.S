"""2.14 : découverte et commande locale d'appareils Google Cast / TV / Nest Hub (100 % gratuit, Wi-Fi local).

Protocole CastV2 (TLS sur port TCP 8009, encadrement 4 octets + protobuf binaire minimal) en bibliothèque standard
pure, sans serveur tiers ni API payante. Garde SSRF stricte : seules les adresses IPv4 privées RFC 1918 sont permises.
"""
from __future__ import annotations

import ipaddress
import json
import logging
import re
import socket
import ssl
import struct
import threading
import time
import unicodedata
from dataclasses import dataclass
from pathlib import Path
from typing import Callable

from . import privacy, runtime

log = logging.getLogger("clovis.home")

PORT_DEFAULT = 8009
PORT_MIN = 8008
PORT_MAX = 8015
IO_TIMEOUT_S = 5.0
MDNS_ADDR = ("224.0.0.251", 5353)
CAST_PTR = "_googlecast._tcp.local"
CACHE_TTL_S = 24 * 3600
MAX_DEVICES = 24
MAX_MANUAL = 8
MAX_FRAME_BYTES = 262144

SOURCE_ID = "sender-clovis"
RECEIVER_ID = "receiver-0"
NS_CONN = "urn:x-cast:com.google.cast.tp.connection"
NS_HEARTBEAT = "urn:x-cast:com.google.cast.tp.heartbeat"
NS_RECEIVER = "urn:x-cast:com.google.cast.receiver"
NS_MEDIA = "urn:x-cast:com.google.cast.media"

APP_IDS: dict[str, tuple[str, str]] = {
    "netflix": ("CA5E8412", "Netflix"),
    "nf": ("CA5E8412", "Netflix"),
    "youtube": ("233637DE", "YouTube"),
    "yt": ("233637DE", "YouTube"),
    "youtube music": ("233637DE", "YouTube"),
    "spotify": ("CC32E753", "Spotify"),
    "disney": ("C3DE6BC2", "Disney+"),
    "disney+": ("C3DE6BC2", "Disney+"),
    "prime": ("5E64762F", "Prime Video"),
    "prime video": ("5E64762F", "Prime Video"),
    "amazon prime": ("5E64762F", "Prime Video"),
    "plex": ("9AC194DC", "Plex"),
    "molotov": ("A6F8A8C2", "Molotov"),
    "twitch": ("00F7C5DD", "Twitch"),
    "web": ("CC1AD845", "Navigateur Cast"),
}

_HOST_PORT_RE = re.compile(r"([0-9]{1,3}(?:\.[0-9]{1,3}){3})(?::([0-9]{2,5}))?")


class CastError(Exception):
    """Erreur locale CastV2 ; `code` reste court (ssrf, network, timeout, launch_failed, no_media, unsupported)."""

    def __init__(self, code: str, message: str) -> None:
        super().__init__(message)
        self.code = code


@dataclass(frozen=True)
class CastDevice:
    name: str
    model: str
    host: str
    port: int = PORT_DEFAULT
    device_id: str = ""
    source: str = "wifi"   # wifi | manual

    def to_dict(self) -> dict:
        return {
            "name": self.name,
            "model": self.model,
            "host": self.host,
            "port": self.port,
            "id": self.device_id,
            "source": self.source,
        }


# ---------------------------------------------------------------- garde SSRF RFC 1918 & nettoyage

def is_lan_ipv4(host: object) -> bool:
    """Vrai uniquement pour une adresse IPv4 privée RFC 1918 (10/8, 172.16/12, 192.168/16)."""
    if not isinstance(host, str):
        return False
    text = host.strip()
    if not text or len(text) > 15 or ":" in text:
        return False
    try:
        ip = ipaddress.IPv4Address(text)
    except ValueError:
        return False
    if ip.is_unspecified or ip.is_loopback or ip.is_link_local or ip.is_multicast:
        return False
    b0, b1 = ip.packed[0], ip.packed[1]
    return b0 == 10 or (b0 == 172 and 16 <= b1 <= 31) or (b0 == 192 and b1 == 168)


def valid_port(port: object) -> bool:
    return isinstance(port, int) and not isinstance(port, bool) and PORT_MIN <= port <= PORT_MAX


def _clean_label(value: object, fallback: str = "", limit: int = 64) -> str:
    clean = "".join(c for c in str(value or "") if c == " " or (ord(c) >= 32 and ord(c) != 127))
    compact = " ".join(clean.split())[:limit]
    return compact or fallback


def _fold(text: str) -> str:
    nfkd = unicodedata.normalize("NFKD", str(text or "").lower())
    return "".join(c for c in nfkd if not unicodedata.combining(c))


def parse_manual(raw: object) -> list[CastDevice]:
    """Lit `home_cast_manual` (« Salon=192.168.1.50, Hub 192.168.1.51:8009 ») en ignorant toute IP non RFC 1918."""
    if not isinstance(raw, str) or not raw.strip():
        return []
    out: list[CastDevice] = []
    seen_hosts: set[str] = set()
    for part in re.split(r"[,;\n]+", raw):
        chunk = part.strip()
        if not chunk:
            continue
        m = _HOST_PORT_RE.search(chunk)
        if not m:
            continue
        host = m.group(1)
        port = int(m.group(2)) if m.group(2) else PORT_DEFAULT
        if not valid_port(port):
            port = PORT_DEFAULT
        if not is_lan_ipv4(host) or host in seen_hosts:
            continue
        prefix = chunk[:m.start()].rstrip("=:- ").strip()
        name = _clean_label(prefix, fallback=f"Cast {host}")
        seen_hosts.add(host)
        out.append(CastDevice(name=name, model="Manuel", host=host, port=port, device_id=host, source="manual"))
        if len(out) >= MAX_MANUAL:
            break
    return out


# ---------------------------------------------------------------- registre privé 0600

class CastRegistry:
    """Cache des appareils Cast découverts par l'app Android (NsdManager) ou par sonde mDNS."""

    def __init__(self, config_dir: Path | None = None, clock: Callable[[], float] = time.time) -> None:
        self._dir = config_dir
        self._clock = clock
        self._lock = threading.RLock()
        self._entries: dict[str, tuple[CastDevice, float]] = {}
        self._loaded = False

    def _file(self) -> Path:
        return (self._dir or runtime.data_dir()) / "cast_devices.json"

    def _ensure_loaded(self) -> None:
        if self._loaded:
            return
        self._loaded = True
        try:
            raw = json.loads(self._file().read_text(encoding="utf-8"))
        except (OSError, ValueError):
            return
        now = self._clock()
        items = raw.get("devices") if isinstance(raw, dict) else []
        if not isinstance(items, list):
            return
        for item in items[:MAX_DEVICES]:
            if not isinstance(item, dict):
                continue
            host = str(item.get("host") or "").strip()
            port = item.get("port", PORT_DEFAULT)
            seen_at = item.get("seen_at")
            if not is_lan_ipv4(host) or not valid_port(port):
                continue
            if isinstance(seen_at, (int, float)) and now - float(seen_at) > CACHE_TTL_S:
                continue
            dev = CastDevice(
                name=_clean_label(item.get("name"), fallback=f"Cast {host}"),
                model=_clean_label(item.get("model"), fallback=""),
                host=host,
                port=int(port),
                device_id=_clean_label(item.get("id"), fallback=host, limit=80),
                source="wifi",
            )
            self._entries[host] = (dev, float(seen_at) if isinstance(seen_at, (int, float)) else now)

    def _save_unlocked(self) -> None:
        payload = {
            "devices": [{**dev.to_dict(), "seen_at": int(ts)} for dev, ts in self._entries.values()]
        }
        try:
            privacy.write_atomic(self._file(), json.dumps(payload, ensure_ascii=False))
        except OSError:
            pass

    def report_devices(self, raw_list: object, *, source: str = "wifi") -> int:
        if not isinstance(raw_list, list):
            return 0
        now = self._clock()
        accepted = 0
        with self._lock:
            self._ensure_loaded()
            for item in raw_list[:MAX_DEVICES]:
                if not isinstance(item, dict):
                    continue
                host = str(item.get("host") or "").strip()
                port = item.get("port", PORT_DEFAULT)
                if not is_lan_ipv4(host) or not valid_port(port):
                    continue
                dev = CastDevice(
                    name=_clean_label(item.get("name"), fallback=f"Cast {host}"),
                    model=_clean_label(item.get("model"), fallback=""),
                    host=host,
                    port=int(port),
                    device_id=_clean_label(item.get("id"), fallback=host, limit=80),
                    source=source,
                )
                self._entries[host] = (dev, now)
                accepted += 1
                if len(self._entries) > MAX_DEVICES:
                    oldest = min(self._entries, key=lambda k: self._entries[k][1])
                    self._entries.pop(oldest, None)
            if accepted:
                self._save_unlocked()
        if accepted:
            log.info("cast : %d appareil(s) enregistrés", accepted)
        return accepted

    def list_devices(self, manual_raw: object = "") -> list[CastDevice]:
        now = self._clock()
        with self._lock:
            self._ensure_loaded()
            expired = [h for h, (_, ts) in self._entries.items() if now - ts > CACHE_TTL_S]
            for h in expired:
                self._entries.pop(h, None)
            wifi_devs = [dev for dev, _ in self._entries.values()]
        by_host = {dev.host: dev for dev in wifi_devs}
        for dev in parse_manual(manual_raw):
            by_host.setdefault(dev.host, dev)
        return list(by_host.values())

    def match_device(self, target: str = "", manual_raw: object = "") -> CastDevice | None:
        devices = self.list_devices(manual_raw)
        if not devices:
            return None
        wanted = _fold(target).strip()
        if not wanted:
            return devices[0] if len(devices) == 1 else _pick_default_screen(devices)
        for dev in devices:
            if wanted == _fold(dev.name) or wanted == dev.host:
                return dev
        for dev in devices:
            if wanted in _fold(dev.name) or wanted in _fold(dev.model):
                return dev
        words = [w for w in wanted.split() if len(w) >= 2]
        if words:
            for dev in devices:
                hay = f"{_fold(dev.name)} {_fold(dev.model)}"
                if any(w in hay for w in words):
                    return dev
        return None


def _pick_default_screen(devices: list[CastDevice]) -> CastDevice | None:
    """Quand un seul mot générique (TV / projecteur) manque de cible, choisit l'unique TV/projecteur s'il est seul."""
    screens = [d for d in devices if any(k in _fold(f"{d.name} {d.model}") for k in ("tv", "proj", "chromecast", "hub"))]
    return screens[0] if len(screens) == 1 else devices[0] if len(devices) == 1 else None


# ---------------------------------------------------------------- sonde UDP mDNS locale (secours sans bridge Android)

def _encode_qname(name: str) -> bytes:
    parts = [p.encode("ascii") for p in name.strip(".").split(".") if p]
    return b"".join(bytes([len(p)]) + p for p in parts) + b"\x00"


def _read_dns_name(packet: bytes, offset: int) -> tuple[str, int]:
    labels: list[str] = []
    pos = offset
    jumped = False
    end_pos = offset
    visited = 0
    n = len(packet)
    while pos < n and visited < 32:
        visited += 1
        length = packet[pos]
        if length == 0:
            if not jumped:
                end_pos = pos + 1
            break
        if (length & 0xC0) == 0xC0:
            if pos + 1 >= n:
                break
            ptr = ((length & 0x3F) << 8) | packet[pos + 1]
            if not jumped:
                end_pos = pos + 2
            jumped = True
            pos = ptr
            continue
        pos += 1
        labels.append(packet[pos:pos + length].decode("utf-8", errors="replace"))
        pos += length
        if not jumped:
            end_pos = pos
    return ".".join(labels), end_pos


def _parse_mdns_packet(packet: bytes) -> list[dict]:
    if len(packet) < 12:
        return []
    qdcount, ancount, nscount, arcount = struct.unpack("!HHHH", packet[4:12])
    pos = 12
    for _ in range(qdcount):
        _, pos = _read_dns_name(packet, pos)
        pos += 4
        if pos > len(packet):
            return []
    srvs: list[tuple[str, str, int]] = []
    txts: dict[str, dict[str, str]] = {}
    addrs: dict[str, str] = {}
    total = ancount + nscount + arcount
    for _ in range(min(total, 64)):
        if pos >= len(packet):
            break
        rr_name, pos = _read_dns_name(packet, pos)
        if pos + 10 > len(packet):
            break
        rtype, _rclass, _ttl, rdlength = struct.unpack("!HHIH", packet[pos:pos + 10])
        pos += 10
        rdata_end = pos + rdlength
        if rdata_end > len(packet):
            break
        if rtype == 33 and rdlength >= 6:   # SRV
            _prio, _weight, port = struct.unpack("!HHH", packet[pos:pos + 6])
            target, _ = _read_dns_name(packet, pos + 6)
            srvs.append((rr_name, target, port))
        elif rtype == 1 and rdlength == 4:   # A
            ip = socket.inet_ntoa(packet[pos:pos + 4])
            if is_lan_ipv4(ip):
                addrs[rr_name.lower()] = ip
        elif rtype == 16:   # TXT
            parsed: dict[str, str] = {}
            p = pos
            while p < rdata_end:
                ln = packet[p]
                p += 1
                item = packet[p:min(p + ln, rdata_end)].decode("utf-8", errors="replace")
                p += ln
                if "=" in item:
                    k, v = item.split("=", 1)
                    parsed[k] = v
            txts[rr_name] = parsed
        pos = rdata_end
    out: list[dict] = []
    for svc_name, target, port in srvs:
        host = addrs.get(target.lower())
        if not host or not valid_port(port):
            continue
        meta = txts.get(svc_name, {})
        short = svc_name.split("._googlecast", 1)[0]
        out.append({
            "name": meta.get("fn") or short or f"Cast {host}",
            "model": meta.get("md") or "",
            "host": host,
            "port": port,
            "id": meta.get("id") or host,
        })
    return out


def probe_mdns(timeout_s: float = 1.2) -> list[dict]:
    """Envoie une requête mDNS UDP `_googlecast._tcp.local` sur le LAN et collecte les réponses bornées."""
    query = struct.pack("!HHHHHH", 0, 0, 1, 0, 0, 0) + _encode_qname(CAST_PTR) + struct.pack("!HH", 12, 1)
    found: dict[str, dict] = {}
    sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM, socket.IPPROTO_UDP)
    try:
        sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        sock.setsockopt(socket.IPPROTO_IP, socket.IP_MULTICAST_TTL, 2)
        sock.settimeout(0.35)
        sock.sendto(query, MDNS_ADDR)
        deadline = time.monotonic() + min(max(timeout_s, 0.2), 3.0)
        while time.monotonic() < deadline:
            try:
                data, _ = sock.recvfrom(4096)
            except socket.timeout:
                continue
            except OSError:
                break
            for item in _parse_mdns_packet(data):
                found.setdefault(item["host"], item)
    except OSError as error:
        log.info("cast : sonde mDNS sans réponse (%s)", type(error).__name__)
    finally:
        sock.close()
    return list(found.values())


# ---------------------------------------------------------------- codec protobuf CastV2 minimal

def _encode_varint(value: int) -> bytes:
    out = bytearray()
    v = int(value) & 0xFFFFFFFFFFFFFFFF
    while True:
        byte = v & 0x7F
        v >>= 7
        if v:
            out.append(byte | 0x80)
        else:
            out.append(byte)
            return bytes(out)


def _decode_varint(buf: bytes, pos: int) -> tuple[int, int]:
    shift = 0
    result = 0
    while pos < len(buf) and shift < 64:
        b = buf[pos]
        pos += 1
        result |= (b & 0x7F) << shift
        if not (b & 0x80):
            return result, pos
        shift += 7
    raise ValueError("varint tronqué")


def encode_cast_message(source_id: str, destination_id: str, namespace: str, payload_utf8: str) -> bytes:
    """Encode un message `CastMessage` (protobuf CastV2, payload_type STRING=0)."""
    chunks = [
        b"\x08\x00",   # protocol_version = CASTV2_1_0 (0)
        b"\x12" + _encode_varint(len(source_id.encode("utf-8"))) + source_id.encode("utf-8"),
        b"\x1a" + _encode_varint(len(destination_id.encode("utf-8"))) + destination_id.encode("utf-8"),
        b"\x22" + _encode_varint(len(namespace.encode("utf-8"))) + namespace.encode("utf-8"),
        b"\x28\x00",   # payload_type = STRING (0)
    ]
    data = payload_utf8.encode("utf-8")
    chunks.append(b"\x32" + _encode_varint(len(data)) + data)
    return b"".join(chunks)


def decode_cast_message(raw: bytes) -> dict:
    """Décode un `CastMessage` protobuf CastV2 vers un dictionnaire Python."""
    pos = 0
    n = len(raw)
    msg: dict = {"protocol_version": 0, "source_id": "", "destination_id": "", "namespace": "", "payload_type": 0, "payload": ""}
    while pos < n:
        tag, pos = _decode_varint(raw, pos)
        field_num, wire = tag >> 3, tag & 0x07
        if wire == 0:
            val, pos = _decode_varint(raw, pos)
            if field_num == 1:
                msg["protocol_version"] = val
            elif field_num == 5:
                msg["payload_type"] = val
        elif wire == 2:
            ln, pos = _decode_varint(raw, pos)
            if ln < 0 or pos + ln > n:
                raise ValueError("champ protobuf tronqué")
            chunk = raw[pos:pos + ln]
            pos += ln
            if field_num == 2:
                msg["source_id"] = chunk.decode("utf-8", errors="replace")
            elif field_num == 3:
                msg["destination_id"] = chunk.decode("utf-8", errors="replace")
            elif field_num == 4:
                msg["namespace"] = chunk.decode("utf-8", errors="replace")
            elif field_num == 6:
                msg["payload"] = chunk.decode("utf-8", errors="replace")
        elif wire == 5:
            pos += 4
        elif wire == 1:
            pos += 8
        else:
            raise ValueError("type filaire protobuf invalide")
    return msg


def frame_message(source_id: str, destination_id: str, namespace: str, payload: dict) -> bytes:
    raw = encode_cast_message(source_id, destination_id, namespace, json.dumps(payload, separators=(",", ":")))
    return struct.pack(">I", len(raw)) + raw


def _recv_exact(sock, size: int) -> bytes:
    buf = bytearray()
    while len(buf) < size:
        chunk = sock.recv(size - len(buf))
        if not chunk:
            raise EOFError("connexion Cast fermée")
        buf.extend(chunk)
    return bytes(buf)


def read_framed_message(sock) -> dict:
    head = _recv_exact(sock, 4)
    (length,) = struct.unpack(">I", head)
    if length <= 0 or length > MAX_FRAME_BYTES:
        raise ValueError("taille de trame Cast hors bornes")
    msg = decode_cast_message(_recv_exact(sock, length))
    text = msg.get("payload") or ""
    try:
        msg["json"] = json.loads(text) if text else {}
    except ValueError:
        msg["json"] = {}
    return msg


# ---------------------------------------------------------------- sessions TLS CastV2

class _CastConn:
    def __init__(self, host: str, port: int = PORT_DEFAULT, timeout_s: float = IO_TIMEOUT_S,
                 connector: Callable | None = None) -> None:
        if not is_lan_ipv4(host) or not valid_port(port):
            raise CastError("ssrf", "Adresse refusée : appareil hors réseau local autorisé.")
        self.host = host
        self.port = port
        self.timeout_s = timeout_s
        self._connector = connector
        self._sock = None
        self._req_id = 0
        self._connected_dests: set[str] = set()

    def __enter__(self) -> "_CastConn":
        if self._connector is not None:
            self._sock = self._connector(self.host, self.port, self.timeout_s)
            return self
        ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
        ctx.check_hostname = False
        ctx.verify_mode = ssl.CERT_NONE   # certificats locaux auto-signés des Chromecast/Nest
        try:
            raw = socket.create_connection((self.host, self.port), timeout=self.timeout_s)
            self._sock = ctx.wrap_socket(raw, server_hostname=self.host)
            self._sock.settimeout(self.timeout_s)
        except socket.timeout:
            raise CastError("timeout", "L'appareil Cast ne répond pas à temps sur le Wi-Fi.") from None
        except OSError:
            raise CastError("network", "Impossible de joindre l'appareil Cast sur le Wi-Fi.") from None
        return self

    def __exit__(self, *_exc) -> None:
        if self._sock is not None:
            try:
                self._sock.close()
            except OSError:
                pass
            self._sock = None

    def connect_dest(self, destination_id: str) -> None:
        if destination_id in self._connected_dests:
            return
        self._send(destination_id, NS_CONN, {"type": "CONNECT"})
        self._connected_dests.add(destination_id)

    def _send(self, destination_id: str, namespace: str, payload: dict) -> None:
        try:
            self._sock.sendall(frame_message(SOURCE_ID, destination_id, namespace, payload))
        except socket.timeout:
            raise CastError("timeout", "L'appareil Cast ne répond plus.") from None
        except OSError:
            raise CastError("network", "Connexion perdue avec l'appareil Cast.") from None

    def request(self, destination_id: str, namespace: str, payload: dict, expected_type: str = "") -> dict:
        self.connect_dest(destination_id)
        self._req_id += 1
        req_id = self._req_id
        body = {**payload, "requestId": req_id}
        self._send(destination_id, namespace, body)
        deadline = time.monotonic() + self.timeout_s
        while time.monotonic() < deadline:
            try:
                msg = read_framed_message(self._sock)
            except socket.timeout:
                raise CastError("timeout", "Délai dépassé en attendant l'appareil Cast.") from None
            except (EOFError, OSError, ValueError):
                raise CastError("network", "Réponse Cast interrompue.") from None
            ns = msg.get("namespace")
            js = msg.get("json") or {}
            msg_type = js.get("type")
            if ns == NS_HEARTBEAT and msg_type == "PING":
                self._send(RECEIVER_ID, NS_HEARTBEAT, {"type": "PONG"})
                continue
            if msg_type == "LAUNCH_ERROR":
                raise CastError("launch_failed", f"L'appareil a refusé le lancement ({js.get('reason', 'erreur')}).")
            if js.get("requestId") == req_id:
                return js
            if expected_type and msg_type == expected_type:
                return js
        raise CastError("timeout", "Aucune confirmation reçue de l'appareil Cast.")


def _parse_receiver_status(js: dict) -> dict:
    status = js.get("status") if isinstance(js.get("status"), dict) else {}
    vol = status.get("volume") if isinstance(status.get("volume"), dict) else {}
    apps = status.get("applications") if isinstance(status.get("applications"), list) else []
    app = apps[0] if apps and isinstance(apps[0], dict) else {}
    level = vol.get("level")
    pct = max(0, min(100, round(float(level) * 100))) if isinstance(level, (int, float)) else None
    return {
        "app_id": str(app.get("appId") or ""),
        "app_name": str(app.get("displayName") or ""),
        "session_id": str(app.get("sessionId") or ""),
        "transport_id": str(app.get("transportId") or ""),
        "status_text": str(app.get("statusText") or ""),
        "volume": pct,
        "muted": bool(vol.get("muted", False)),
    }


def get_status(host: str, port: int = PORT_DEFAULT, *, connector: Callable | None = None) -> dict:
    with _CastConn(host, port, connector=connector) as conn:
        js = conn.request(RECEIVER_ID, NS_RECEIVER, {"type": "GET_STATUS"}, "RECEIVER_STATUS")
        info = _parse_receiver_status(js)
        transport = info["transport_id"]
        if transport:
            try:
                mjs = conn.request(transport, NS_MEDIA, {"type": "GET_STATUS"}, "MEDIA_STATUS")
                items = mjs.get("status") if isinstance(mjs.get("status"), list) else []
                first = items[0] if items and isinstance(items[0], dict) else {}
                media = first.get("media") if isinstance(first.get("media"), dict) else {}
                meta = media.get("metadata") if isinstance(media.get("metadata"), dict) else {}
                info["player_state"] = str(first.get("playerState") or "")
                info["media_title"] = str(meta.get("title") or "")
            except CastError:
                pass
        return info


def resolve_app(app_name: object) -> tuple[str, str]:
    key = _fold(str(app_name or "")).strip()
    if key in APP_IDS:
        return APP_IDS[key]
    for alias, pair in APP_IDS.items():
        if alias in key or _fold(pair[1]) in key:
            return pair
    raise CastError("unsupported", f"Application Cast inconnue ({_clean_label(app_name, 'inconnue', 30)}).")


def launch_app(host: str, app_name: object, port: int = PORT_DEFAULT, *, connector: Callable | None = None) -> dict:
    app_id, label = resolve_app(app_name)
    with _CastConn(host, port, connector=connector) as conn:
        js = conn.request(RECEIVER_ID, NS_RECEIVER, {"type": "LAUNCH", "appId": app_id}, "RECEIVER_STATUS")
        info = _parse_receiver_status(js)
        log.info("cast : lancement %s sur %s", label, host)
        return {**info, "launched": label, "app_id": app_id}


def control(host: str, action: str, level: int | None = None, port: int = PORT_DEFAULT,
            *, connector: Callable | None = None) -> dict:
    with _CastConn(host, port, connector=connector) as conn:
        if action in ("mute", "unmute"):
            conn.request(RECEIVER_ID, NS_RECEIVER, {"type": "SET_VOLUME", "volume": {"muted": action == "mute"}},
                         "RECEIVER_STATUS")
            return {"action": action}
        if action in ("volume", "volume_up", "volume_down"):
            if action == "volume":
                if level is None or not (0 <= int(level) <= 100):
                    raise CastError("unsupported", "Donne un volume entre 0 et 100.")
                pct = int(level)
            else:
                st = _parse_receiver_status(conn.request(RECEIVER_ID, NS_RECEIVER, {"type": "GET_STATUS"}, "RECEIVER_STATUS"))
                cur = st["volume"] if st["volume"] is not None else 50
                pct = max(0, min(100, cur + (10 if action == "volume_up" else -10)))
            conn.request(RECEIVER_ID, NS_RECEIVER, {"type": "SET_VOLUME", "volume": {"level": round(pct / 100.0, 2)}},
                         "RECEIVER_STATUS")
            return {"action": action, "volume": pct}
        st = _parse_receiver_status(conn.request(RECEIVER_ID, NS_RECEIVER, {"type": "GET_STATUS"}, "RECEIVER_STATUS"))
        if action == "stop":
            sid = st["session_id"]
            if not sid:
                raise CastError("no_media", "Aucune session active à arrêter sur cet appareil.")
            conn.request(RECEIVER_ID, NS_RECEIVER, {"type": "STOP", "sessionId": sid}, "RECEIVER_STATUS")
            return {"action": "stop", "stopped": st["app_name"] or sid}
        if action in ("play", "pause"):
            transport = st["transport_id"]
            if not transport:
                raise CastError("no_media", "Aucun lecteur média actif sur cet appareil.")
            mjs = conn.request(transport, NS_MEDIA, {"type": "GET_STATUS"}, "MEDIA_STATUS")
            items = mjs.get("status") if isinstance(mjs.get("status"), list) else []
            first = items[0] if items and isinstance(items[0], dict) else {}
            msid = first.get("mediaSessionId")
            if msid is None:
                raise CastError("no_media", "Ce lecteur ne répond pas aux commandes lecture/pause à distance.")
            conn.request(transport, NS_MEDIA, {"type": "PLAY" if action == "play" else "PAUSE", "mediaSessionId": msid},
                         "MEDIA_STATUS")
            return {"action": action}
        raise CastError("unsupported", f"Commande Cast inconnue : {action}")
