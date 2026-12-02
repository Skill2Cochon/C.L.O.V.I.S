"""Topo autonome § 19.3 : audio pur (MP3 synthétique MPEG2 couche III 24 kHz 64 kbit/s = 192 octets, 576 échantillons)."""
from __future__ import annotations

import struct

import pytest

from jarvis import topo_audio

FRAME_LEN = 192


def mp3_frame(fill: int = 0x55, *, rate_index: int = 1, stereo: bool = False, bitrate_index: int = 8,
              padding: int = 0, version_bits: int = 2) -> bytes:
    """Une trame couche III (MPEG2 par défaut : 24 kHz, 64 kbit/s, mono)."""
    b2 = 0xE0 | (version_bits << 3) | (1 << 1) | 1
    b3 = (bitrate_index << 4) | (rate_index << 2) | (padding << 1)
    head = bytes([0xFF, b2, b3, 0x04 if stereo else 0xC4])
    length = 72 * 64000 // 24000 if (bitrate_index, rate_index, version_bits) == (8, 1, 2) else FRAME_LEN
    return head + bytes([fill]) * (length + padding - 4)


def xing_frame() -> bytes:
    frame = bytearray(mp3_frame(0))
    frame[13:17] = b"Info"   # 4 + 9 octets d'information de côté (MPEG2 mono)
    return bytes(frame)


def id3v2(size: int) -> bytes:
    syncsafe = bytes([(size >> 21) & 127, (size >> 14) & 127, (size >> 7) & 127, size & 127])
    return b"ID3\x03\x00\x00" + syncsafe + b"\x07" * size


def wav(pcm: bytes, rate: int = 24000, channels: int = 1, bits: int = 16, data_size: int | None = None,
        extra: bytes = b"") -> bytes:
    size = len(pcm) if data_size is None else data_size
    fmt = struct.pack("<HHIIHH", 1, channels, rate, rate * channels * bits // 8, channels * bits // 8, bits)
    return (b"RIFF" + struct.pack("<I", 4 + 8 + 16 + len(extra) + 8 + len(pcm)) + b"WAVE"
            + b"fmt " + struct.pack("<I", 16) + fmt + extra + b"data" + struct.pack("<I", size) + pcm)


def test_kind_of():
    assert topo_audio.kind_of(wav(b"\0\0" * 10)) == "wav"
    assert topo_audio.kind_of(mp3_frame() * 3) == "mp3"
    assert topo_audio.kind_of(id3v2(20) + mp3_frame()) == "mp3"
    assert topo_audio.kind_of(b"") == ""
    assert topo_audio.kind_of(b"OggS" + b"\0" * 50) == ""
    assert topo_audio.kind_of("RIFF") == ""   # type: ignore[arg-type]


def test_mp3_frames_exact_duration_and_bytes():
    frames = b"".join(mp3_frame(i) for i in range(1, 11))
    body, seconds = topo_audio.mp3_frames(frames)
    assert body == frames
    assert seconds == pytest.approx(10 * 576 / 24000)


def test_mp3_strips_id3v2_id3v1_and_xing():
    frames = b"".join(mp3_frame(i) for i in range(1, 6))
    raw = id3v2(300) + xing_frame() + frames + b"TAG" + b"\0" * 125
    body, seconds = topo_audio.mp3_frames(raw)
    assert body == frames
    assert seconds == pytest.approx(5 * 576 / 24000)
    assert topo_audio.kind_of(raw) == "mp3"


def test_mp3_vbri_frame_removed_and_footer_flag():
    vbri = bytearray(mp3_frame(0))
    vbri[36:40] = b"VBRI"
    tag = bytearray(id3v2(40))
    tag[5] = 0x10   # pied d'étiquette : 10 octets de plus
    raw = bytes(tag) + b"3DI" + b"\0" * 7 + bytes(vbri) + mp3_frame(9) * 2
    body, _ = topo_audio.mp3_frames(raw)
    assert body == mp3_frame(9) * 2


def test_mp3_padding_and_variable_bitrate_tolerated():
    padded = mp3_frame(1, padding=1)
    assert len(padded) == FRAME_LEN + 1
    other = mp3_frame(2, bitrate_index=9)   # 80 kbit/s : 72 * 80000 // 24000 = 240
    other = other[:4] + other[4:4] + bytes([2]) * (240 - 4)
    body, seconds = topo_audio.mp3_frames(padded + other + mp3_frame(3))
    assert seconds == pytest.approx(3 * 576 / 24000)
    assert len(body) == FRAME_LEN + 1 + 240 + FRAME_LEN


def test_mp3_mixed_rate_or_channels_refused():
    with pytest.raises(ValueError, match="format"):
        topo_audio.mp3_frames(mp3_frame() + mp3_frame(rate_index=0)[:4] + b"\0" * 280)   # 22,05 kHz
    with pytest.raises(ValueError, match="format"):
        topo_audio.mp3_frames(mp3_frame() + mp3_frame(stereo=True))


def test_mp3_garbage_and_truncated_tail():
    with pytest.raises(ValueError, match="format"):
        topo_audio.mp3_frames(mp3_frame() + b"garbage" * 40)
    with pytest.raises(ValueError, match="format"):
        topo_audio.mp3_frames(b"hello")
    body, seconds = topo_audio.mp3_frames(mp3_frame() * 2 + mp3_frame()[:100])   # dernière trame coupée
    assert len(body) == 2 * FRAME_LEN and seconds == pytest.approx(2 * 576 / 24000)
    body, _ = topo_audio.mp3_frames(mp3_frame() * 2 + b"\0" * 30)   # zéros de remplissage
    assert len(body) == 2 * FRAME_LEN


def test_mpeg1_frame_length_and_samples():
    # MPEG1 couche III 128 kbit/s 44,1 kHz : 144 * 128000 // 44100 = 417 octets, 1152 échantillons
    head = bytes([0xFF, 0xFB, 0x90, 0x04])   # mode stéréo
    frame = head + b"\1" * (417 - 4)
    body, seconds = topo_audio.mp3_frames(frame * 4)
    assert len(body) == 4 * 417 and seconds == pytest.approx(4 * 1152 / 44100)


def test_parse_wav_normal_and_extra_chunks():
    pcm = bytes(range(200)) * 2
    assert topo_audio.parse_wav(wav(pcm)) == (pcm, 24000, 1, 2)
    assert topo_audio.parse_wav(wav(pcm, extra=b"LIST" + struct.pack("<I", 3) + b"abc\0"))[0] == pcm


def test_parse_wav_unknown_sizes_run_to_end():
    pcm = b"\1\2" * 300
    for size in (0, 0xFFFFFFFF):
        assert topo_audio.parse_wav(wav(pcm, data_size=size))[0] == pcm
    assert topo_audio.parse_wav(wav(pcm, data_size=10**6))[0] == pcm   # taille trop grande : jusqu'à la fin
    assert topo_audio.parse_wav(wav(pcm + b"\x09", data_size=0))[0] == pcm            # demi-échantillon final écarté


def test_parse_wav_refuses_garbage():
    for raw in (b"RIFFxxxxWAVE", wav(b"")[:30], b"nothing", mp3_frame()):
        with pytest.raises(ValueError, match="format"):
            topo_audio.parse_wav(raw)


def test_assemble_wav_has_exact_44_byte_header():
    a, b = b"\1\0" * 1000, b"\2\0" * 500
    raw, kind, seconds = topo_audio.assemble([wav(a), wav(b, data_size=0)])
    assert kind == "wav" and seconds == pytest.approx(1500 / 24000)
    assert len(raw) == 44 + 3000
    assert raw[:4] == b"RIFF" and struct.unpack_from("<I", raw, 4)[0] == 36 + 3000
    assert raw[8:16] == b"WAVEfmt " and struct.unpack_from("<I", raw, 16)[0] == 16
    assert struct.unpack_from("<HHIIHH", raw, 20) == (1, 1, 24000, 48000, 2, 16)
    assert raw[36:40] == b"data" and struct.unpack_from("<I", raw, 40)[0] == 3000
    assert raw[44:] == a + b
    assert topo_audio.parse_wav(raw)[0] == a + b


def test_assemble_mp3_sums_duration():
    one = id3v2(30) + xing_frame() + mp3_frame(1) * 4
    two = mp3_frame(2) * 6
    raw, kind, seconds = topo_audio.assemble([one, two])
    assert kind == "mp3" and raw == mp3_frame(1) * 4 + mp3_frame(2) * 6
    assert seconds == pytest.approx(10 * 576 / 24000)


def test_assemble_refuses_mix_rate_and_unreadable():
    pcm = b"\0\0" * 100
    for blocks in ([wav(pcm), mp3_frame() * 3], [wav(pcm), wav(pcm, rate=16000)], [wav(pcm), wav(pcm, channels=2)],
                   [mp3_frame(), mp3_frame(stereo=True)], [mp3_frame(), b"junk"], [], [b"junk"]):
        with pytest.raises(ValueError, match="format"):
            topo_audio.assemble(blocks)


def test_fast_on_large_audio():
    import time
    pcm = b"\1\2" * 12_000_000   # 24 Mio : 500 s de WAV 24 kHz
    start = time.perf_counter()
    raw, kind, seconds = topo_audio.assemble([wav(pcm), wav(pcm)])
    assert time.perf_counter() - start < 2.0 and seconds == pytest.approx(1000.0) and len(raw) == 44 + 2 * len(pcm)
