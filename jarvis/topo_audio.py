"""Topo autonome § 19.3 : audio pur (aucune E/S, aucune boucle par échantillon).

Genre lu dans les OCTETS (jamais cru sur parole), lecture WAV par blocs RIFF, marche des trames MP3 couche III (MPEG 1, 2 et
2.5) avec retrait de l'ID3v2, de l'ID3v1 et de la trame Xing/Info/VBRI, assemblage de blocs de même genre et de même
fréquence, durée exacte. Tout octet illisible ou mélange = ValueError("format").
"""
from __future__ import annotations

import struct

_BITRATES_V1 = (0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320)
_BITRATES_V2 = (0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160)
_RATES = {3: (44100, 48000, 32000), 2: (22050, 24000, 16000), 0: (11025, 12000, 8000)}   # clé : bits de version
_UNKNOWN = 0xFFFFFFFF


def _bad() -> ValueError:
    return ValueError("format")


def _header(data: bytes, pos: int):
    """Trame couche III à `pos` : (longueur, échantillons, fréquence, canaux, version, CRC) ou None."""
    if pos + 4 > len(data):
        return None
    b1, b2, b3 = data[pos], data[pos + 1], data[pos + 2]
    h4 = data[pos + 3]
    if b1 != 0xFF or (b2 & 0xE0) != 0xE0:
        return None
    version, layer = (b2 >> 3) & 3, (b2 >> 1) & 3
    if version == 1 or layer != 1:   # version réservée ; couche autre que III
        return None
    bitrate_index, rate_index = b3 >> 4, (b3 >> 2) & 3
    if bitrate_index in (0, 15) or rate_index == 3:
        return None
    rate = _RATES[version][rate_index]
    padding = (b3 >> 1) & 1
    if version == 3:
        length, samples = 144 * _BITRATES_V1[bitrate_index] * 1000 // rate + padding, 1152
    else:
        length, samples = 72 * _BITRATES_V2[bitrate_index] * 1000 // rate + padding, 576
    channels = 1 if (h4 >> 6) == 3 else 2
    return length, samples, rate, channels, version, not (b2 & 1)


def kind_of(data: bytes) -> str:
    """"wav", "mp3" ou "" d'après les premiers octets."""
    if not isinstance(data, (bytes, bytearray)):
        return ""
    data = bytes(data)
    if data[:4] == b"RIFF" and data[8:12] == b"WAVE":
        return "wav"
    if data[:3] == b"ID3" and len(data) >= 10:
        return "mp3"
    head = _header(data, 0)
    return "mp3" if head is not None and head[0] > 4 else ""


def parse_wav(data: bytes) -> tuple[bytes, int, int, int]:
    """(pcm, fréquence, canaux, octets par échantillon). Taille `data` à 0 ou 0xFFFFFFFF = jusqu'à la fin."""
    if kind_of(data) != "wav":
        raise _bad()
    data = bytes(data)
    pos, fmt, size = 12, None, len(data)
    while pos + 8 <= size:
        name, length = data[pos:pos + 4], struct.unpack_from("<I", data, pos + 4)[0]
        body = pos + 8
        if name == b"fmt ":
            if length < 16 or body + 16 > size:
                raise _bad()
            tag, channels, rate, _, _, bits = struct.unpack_from("<HHIIHH", data, body)
            if tag not in (1, 0xFFFE) or channels < 1 or rate < 1 or bits not in (8, 16, 24, 32):
                raise _bad()
            fmt = (rate, channels, bits // 8)
        elif name == b"data":
            if fmt is None:
                raise _bad()
            end = size if length in (0, _UNKNOWN) or body + length > size else body + length
            rate, channels, width = fmt
            frame = channels * width
            end = body + (end - body) // frame * frame   # jamais un demi-échantillon
            if end <= body:
                raise _bad()
            return data[body:end], rate, channels, width
        pos = body + length + (length & 1)
    raise _bad()


def _id3v2_size(data: bytes) -> int:
    """Octets de l'étiquette ID3v2 de tête (0 s'il n'y en a pas)."""
    if data[:3] != b"ID3":
        return 0
    if len(data) < 10 or any(byte & 0x80 for byte in data[6:10]):
        raise _bad()
    size = (data[6] << 21) | (data[7] << 14) | (data[8] << 7) | data[9]
    return 10 + size + (10 if data[5] & 0x10 else 0)


def _is_info_frame(data: bytes, pos: int, head) -> bool:
    """Vrai si la trame à `pos` est une trame Xing/Info/VBRI (pas de son)."""
    length, _, _, channels, version, crc = head
    side = (32 if channels == 2 else 17) if version == 3 else (17 if channels == 2 else 9)
    at = pos + 4 + (2 if crc else 0) + side
    return data[at:at + 4] in (b"Xing", b"Info") or data[pos + 36:pos + 40] == b"VBRI"


def _scan_mp3(data: bytes) -> tuple[bytes, float, tuple]:
    """(octets utiles, secondes exactes, (version, fréquence, canaux))."""
    if kind_of(data) != "mp3":
        raise _bad()
    data = bytes(data)
    start, end = _id3v2_size(data), len(data)
    if end - start >= 128 and data[end - 128:end - 125] == b"TAG":
        end -= 128
    pos, key, samples_total, first = start, None, 0, True
    keep_from = start
    while pos < end:
        head = _header(data, pos)
        if head is None:
            if not any(data[pos:end]):   # zéros de remplissage en queue
                break
            raise _bad()
        length, samples, rate, channels, version, _ = head
        if pos + length > end:   # dernière trame coupée : écartée
            break
        if first and _is_info_frame(data, pos, head):
            keep_from = pos + length
        else:
            frame_key = (version, rate, channels)
            if key is None:
                key = frame_key
            elif key != frame_key:
                raise _bad()
            samples_total += samples
        first, pos = False, pos + length
    if key is None:
        raise _bad()
    return data[keep_from:pos], samples_total / key[1], key


def mp3_frames(data: bytes) -> tuple[bytes, float]:
    """(octets utiles, secondes exactes) : sans étiquettes ni trame Xing, fréquence et canaux constants."""
    body, seconds, _ = _scan_mp3(data)
    return body, seconds


def _wav_header(pcm_len: int, rate: int, channels: int, width: int) -> bytes:
    return (b"RIFF" + struct.pack("<I", 36 + pcm_len) + b"WAVEfmt " + struct.pack(
        "<IHHIIHH", 16, 1, channels, rate, rate * channels * width, channels * width, width * 8)
        + b"data" + struct.pack("<I", pcm_len))


def assemble(blocks: list[bytes]) -> tuple[bytes, str, float]:
    """Colle des blocs de même genre : (octets, genre, secondes). Mélange ou fréquence différente = ValueError("format")."""
    if not blocks:
        raise _bad()
    kinds = {kind_of(block) for block in blocks}
    if len(kinds) != 1 or "" in kinds:
        raise _bad()
    kind = kinds.pop()
    if kind == "mp3":
        parts, keys, seconds = [], set(), 0.0
        for block in blocks:
            body, secs, key = _scan_mp3(block)
            parts.append(body)
            keys.add(key)
            seconds += secs
        if len(keys) != 1:
            raise _bad()
        return b"".join(parts), "mp3", seconds
    pcms, formats = [], set()
    for block in blocks:
        pcm, rate, channels, width = parse_wav(block)
        pcms.append(pcm)
        formats.add((rate, channels, width))
    if len(formats) != 1:
        raise _bad()
    rate, channels, width = formats.pop()
    pcm = b"".join(pcms)
    return _wav_header(len(pcm), rate, channels, width) + pcm, "wav", len(pcm) / (rate * channels * width)
