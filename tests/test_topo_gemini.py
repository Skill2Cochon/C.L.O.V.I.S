"""Topo autonome § 19.3 et 19.6 : moteur Gemini avec un FAUX transport (aucun réseau, aucune clé réelle)."""
from __future__ import annotations

import base64
import hashlib
import json
import logging
import os
import traceback
from datetime import date, datetime

import pytest

from clovis import topo_audio, topo_cost, topo_gemini
from clovis.topo_cost import CostBook
from clovis.topo_engine import EngineError, Line
from clovis.topo_gemini import GeminiEngine
from tests.test_topo_audio import mp3_frame, wav

KEY = "FAUSSE-CLE-SECRETE-0123456789"
CONFIG = {"keys": {"gemini": KEY}}
D2026, D2027 = date(2026, 12, 1), date(2027, 1, 4)

class Fake:
    """Transport scripté : chaque réponse est (statut, octets) ou une exception à lever."""

    def __init__(self, *replies) -> None:
        self.replies, self.calls = list(replies), []

    def __call__(self, url, headers, body, timeout):
        self.calls.append((url, dict(headers), body, timeout))
        reply = self.replies.pop(0)
        if isinstance(reply, Exception):
            raise reply
        return reply

    def bodies(self):
        return [json.loads(call[2]) for call in self.calls]

def answer(audio: bytes, out_tokens: int | None = 1000, in_tokens: int | None = 600) -> tuple[int, bytes]:
    usage = {}
    if out_tokens is not None:
        usage["total_output_tokens"] = out_tokens
    if in_tokens is not None:
        usage["total_input_tokens"] = in_tokens
    data = {"steps": [{"type": "user_input", "content": [{"type": "text", "text": "x"}]},
                      {"type": "model_output", "content": [{"type": "audio", "data": base64.b64encode(audio).decode()}]}],
            "usage": usage}
    return 200, json.dumps(data).encode()

def mp3(fill: int, frames: int = 40) -> bytes:
    return mp3_frame(fill) * frames

def long_lines(count: int = 2, words: int = 300) -> tuple[Line, ...]:
    return tuple(Line("A" if i % 2 == 0 else "B", ("mot " * words).strip(), "chaleureux") for i in range(count))

class Clock:
    def __init__(self) -> None:
        self.now = datetime(2026, 12, 1, 10, 0).timestamp()

    def __call__(self) -> float:
        return self.now

def make(tmp_path, *replies, book=None):
    transport = Fake(*replies)
    sleeps: list[float] = []
    engine = GeminiEngine(book or CostBook(None, Clock()), transport, sleeps.append)
    return engine, transport, sleeps, tmp_path / "work", tmp_path / "out" / "topo.mp3"

def run(engine, lines, out, work, today=D2026):
    return engine.render(lines, out, CONFIG, work, today)

# -- Corps de requête ------------------------------------------------------------------------------------------------

def test_body_is_exact():
    block = (Line("A", "Salut, ça va ?", "curieux"), Line("B", "Très bien.", "ton-inconnu"), Line("x", "Oups", "neutre"))
    body = json.loads(topo_gemini.build_body(block))
    assert body["model"] == "gemini-3.8-flash-tts" and body["store"] is False
    assert body["generation_config"]["speech_config"]["speakers"] == [
        {"speaker": "A", "voice": "Charon"}, {"speaker": "B", "voice": "Aoede"}]
    assert body["response_format"] == {"type": "audio", "mime_type": "audio/mp3", "sample_rate": 24000}
    assert [c["text"] for c in body["input"][0]["content"]] == ["Salut, ça va ?", "Très bien.", "Oups"]
    notes = [c["annotations"] for c in body["input"][0]["content"]]
    assert notes[0] == [{"type": "speech_metadata", "speaker": "A", "style": topo_gemini.TONS["curieux"]}]
    assert notes[1][0]["style"] == topo_gemini.TONS["neutre"]   # ton inconnu = neutre
    assert notes[2][0]["speaker"] == "A"
    assert set(body) == {"model", "input", "store", "generation_config", "response_format"}

def test_body_wav_has_no_mime_type_and_is_stable():
    block = (Line("A", "Un"),)
    wav_body = json.loads(topo_gemini.build_body(block, "wav"))
    assert "mime_type" not in wav_body["response_format"] and "bit_rate" not in wav_body["response_format"]
    assert topo_gemini.build_body(block) == topo_gemini.build_body(block)

def test_tons_are_ten_french_instructions():
    expected = "neutre chaleureux curieux pensif amuse surpris sceptique enthousiaste rassurant serieux".split()
    assert sorted(topo_gemini.TONS) == sorted(expected)
    assert all(len(text) > 10 and chr(0x2014) not in text and "<" not in text for text in topo_gemini.TONS.values())

# -- Blocs -------------------------------------------------------------------------------------------------------------

def test_blocks_split_between_lines_and_never_empty():
    lines = long_lines(5, 150)   # 55,6 s chacune : trois par bloc (166 s), la quatrième dépasse 210 s
    parts = topo_gemini.blocks(lines)
    assert [len(p) for p in parts] == [3, 2]
    assert [line for p in parts for line in p] == list(lines)
    assert topo_gemini.blocks(()) == [] and topo_gemini.blocks((Line("A", "  "),)) == []
    assert all(parts)

def test_single_long_line_forms_its_own_block():
    big = Line("A", "mot " * 1000)   # 370 s
    parts = topo_gemini.blocks((Line("A", "court"), big, Line("B", "fin")))
    assert [len(p) for p in parts] == [1, 1, 1] and parts[1] == (big,)

# -- Fabrication -------------------------------------------------------------------------------------------------------

def test_render_two_blocks_mp3(tmp_path):
    engine, transport, sleeps, work, out = make(tmp_path, answer(mp3(1)), answer(mp3(2, 20)))
    result = run(engine, long_lines(), out, work)
    assert result.kind == "mp3" and result.blocs == 2 and sleeps == []
    assert out.read_bytes() == mp3(1) + mp3(2, 20)
    assert result.octets == len(out.read_bytes()) and result.seconds == round(60 * 576 / 24000)
    assert result.jetons == 2000 and result.dollars == pytest.approx(2 * 9300 / 1e6)
    url, headers, _, timeout = transport.calls[0]
    assert url == "https://generativelanguage.googleapis.com/v1beta/interactions" and timeout == 240
    assert headers["x-goog-api-key"] == KEY and headers["User-Agent"] == "Mozilla/5.0"
    assert all(b["response_format"]["mime_type"] == "audio/mp3" for b in transport.bodies())
    assert not list(work.glob("*.bin"))                      # cache effacé après succès
    spent = engine.cost.spent()[0]
    assert spent == 2 * 9300                                  # réservé puis corrigé sur usage
    if os.name != "nt":
        assert out.stat().st_mode & 0o777 == 0o600

def test_render_replaces_existing_out_atomically(tmp_path):
    engine, _, _, work, out = make(tmp_path, answer(mp3(1)))
    out.parent.mkdir()
    out.write_bytes(b"ancien")
    run(engine, long_lines(1), out, work)
    assert out.read_bytes() == mp3(1) and not list(out.parent.glob("*.tmp"))

def test_cost_falls_back_on_real_duration_without_usage(tmp_path):
    engine, _, _, work, out = make(tmp_path, answer(mp3(1, 100), None, None))
    result = run(engine, long_lines(1), out, work)
    seconds = 100 * 576 / 24000
    assert result.jetons == round(seconds * 25)
    expected = topo_cost.tokens_cost(round(seconds * 25), 600, D2026)
    assert engine.cost.spent()[0] == expected and result.dollars == pytest.approx(expected / 1e6)

def test_wav_fallback_on_400_of_first_block_only(tmp_path):
    pcm1, pcm2 = b"\1\0" * 2400, b"\2\0" * 1200
    engine, transport, _, work, out = make(tmp_path, (400, b"{}"), answer(wav(pcm1)), answer(wav(pcm2)))
    result = run(engine, long_lines(), out, work)
    assert result.kind == "wav" and len(transport.calls) == 3
    bodies = transport.bodies()
    assert "mime_type" in bodies[0]["response_format"]
    assert "mime_type" not in bodies[1]["response_format"] and "mime_type" not in bodies[2]["response_format"]
    data = out.read_bytes()
    assert len(data) == 44 + len(pcm1) + len(pcm2) and topo_audio.kind_of(data) == "wav"
    assert result.seconds == 0   # 0,15 s

def test_no_wav_fallback_once_an_mp3_block_was_obtained(tmp_path):
    engine, transport, _, work, out = make(tmp_path, answer(mp3(1)), (400, b"{}"))
    with pytest.raises(EngineError) as info:
        run(engine, long_lines(), out, work)
    assert info.value.code == "refus" and len(transport.calls) == 2
    assert all("mime_type" in b["response_format"] for b in transport.bodies())
    assert not out.exists()

def test_mixed_formats_refused(tmp_path):
    engine, _, _, work, out = make(tmp_path, answer(mp3(1)), answer(wav(b"\0\0" * 100)))
    with pytest.raises(EngineError) as info:
        run(engine, long_lines(), out, work)
    assert info.value.code == "format" and not out.exists()

def test_unreadable_audio_is_format(tmp_path):
    engine, _, _, work, out = make(tmp_path, answer(b"pas de l'audio"))
    with pytest.raises(EngineError) as info:
        run(engine, long_lines(1), out, work)
    assert info.value.code == "format"

# -- Réessai, codes d'erreur --------------------------------------------------------------------------------------------

def test_single_retry_on_429_then_ok(tmp_path):
    engine, transport, sleeps, work, out = make(tmp_path, (429, b""), answer(mp3(1)))
    result = run(engine, long_lines(1), out, work)
    assert len(transport.calls) == 2 and sleeps == [5] and result.blocs == 1

@pytest.mark.parametrize("replies, code", [
    ([(429, b""), (429, b"")], "quota"),
    ([(503, b""), (500, b"")], "reseau"),
    ([RuntimeError("coupure"), RuntimeError("coupure")], "reseau"),
    ([(0, b""), (0, b"")], "reseau"),
    ([(401, b"")], "cle_refusee"),
    ([(403, b"")], "cle_refusee"),
    ([(404, b"")], "refus"),
    ([(302, b"")], "refus"),
])
def test_error_codes_and_one_retry_at_most(tmp_path, replies, code):
    engine, transport, sleeps, work, out = make(tmp_path, *replies)
    with pytest.raises(EngineError) as info:
        run(engine, long_lines(1), out, work)
    assert info.value.code == code and len(transport.calls) == len(replies)
    assert len(sleeps) == (1 if len(replies) == 2 else 0)
    charged = sum(1 for reply in replies if isinstance(reply, Exception) or reply[0] not in (400, 401, 403, 404, 429))
    assert engine.cost.spent()[0] == charged * topo_cost.padded(  # chaque requête partie reste comptée
        engine.cost.estimate(300, 300 / 2.7, D2026))

def test_empty_answer_is_vide(tmp_path):
    for reply in ((200, b"{}"), (200, b"pas du json"), (200, json.dumps({"steps": [{"type": "model_output", "content": []}]}).encode()),
                  answer(b"")):
        engine, _, _, work, out = make(tmp_path, reply)
        with pytest.raises(EngineError) as info:
            run(engine, long_lines(1), out, work)
        assert info.value.code == "vide"

def test_too_big_is_taille(tmp_path, monkeypatch):
    monkeypatch.setattr(topo_gemini, "OCTETS_MAX", 1000)
    engine, _, _, work, out = make(tmp_path, answer(mp3(1, 20)))
    with pytest.raises(EngineError) as info:
        run(engine, long_lines(1), out, work)
    assert info.value.code == "taille"
    monkeypatch.setattr(topo_gemini, "OCTETS_MAX", 10**8)
    monkeypatch.setattr(topo_gemini, "READ_MAX", 100)
    engine, _, _, work, out = make(tmp_path, answer(mp3(1, 20)))
    with pytest.raises(EngineError) as info:
        run(engine, long_lines(1), out, work)
    assert info.value.code == "taille"

def test_assembled_result_above_max_is_taille(tmp_path, monkeypatch):
    monkeypatch.setattr(topo_gemini, "OCTETS_MAX", 5000)
    engine, _, _, work, out = make(tmp_path, answer(mp3(1, 20)), answer(mp3(2, 20)))   # 3 840 octets chacun
    with pytest.raises(EngineError) as info:
        run(engine, long_lines(), out, work)
    assert info.value.code == "taille" and not out.exists()

# -- Plafond, reprise, coût -------------------------------------------------------------------------------------------

def test_day_cap_stops_before_any_request(tmp_path):
    book = CostBook(None, Clock())
    assert book.reserve(590_000)
    engine, transport, _, work, out = make(tmp_path, book=book)
    with pytest.raises(EngineError) as info:
        run(engine, long_lines(), out, work)
    assert info.value.code == "plafond" and transport.calls == []

def test_resume_does_not_repay_finished_blocks(tmp_path):
    book = CostBook(None, Clock())
    engine, transport, _, work, out = make(tmp_path, answer(mp3(1)), (401, b""), book=book)
    with pytest.raises(EngineError):
        run(engine, long_lines(), out, work)
    caches = list(work.glob("*.bin"))
    assert len(caches) == 1 and caches[0].read_bytes() == mp3(1)
    first = topo_gemini.build_body(topo_gemini.blocks(long_lines())[0])
    assert caches[0].name == hashlib.sha256(first).hexdigest()[:24] + ".bin"
    if os.name != "nt":
        assert caches[0].stat().st_mode & 0o777 == 0o600
    spent_before = book.spent()[0]
    engine2 = GeminiEngine(book, Fake(answer(mp3(2, 20))), lambda s: None)
    result = engine2.render(long_lines(), out, CONFIG, work, D2026)
    assert len(engine2.transport.calls) == 1                # seul le bloc manquant est redemandé
    assert result.dollars == pytest.approx(9300 / 1e6) and result.jetons == 1000
    assert book.spent()[0] == spent_before + 9300   # la réservation du bloc manquant est réglée, rien d'autre ne bouge
    assert out.read_bytes() == mp3(1) + mp3(2, 20) and not list(work.glob("*.bin"))

def test_full_cache_means_no_request_and_zero_cost(tmp_path):
    book = CostBook(None, Clock())
    engine, _, _, work, out = make(tmp_path, answer(mp3(1)), (500, b""), (500, b""), book=book)
    with pytest.raises(EngineError):
        run(engine, long_lines(), out, work)
    # le 2e bloc est en cache aussi : on l'écrit à la main sous son empreinte
    second = topo_gemini.build_body(topo_gemini.blocks(long_lines())[1])
    (work / (hashlib.sha256(second).hexdigest()[:24] + ".bin")).write_bytes(mp3(2, 20))
    spent = book.spent()
    engine2 = GeminiEngine(book, Fake(), lambda s: None)
    result = engine2.render(long_lines(), out, CONFIG, work, D2026)
    assert engine2.transport.calls == [] and result.dollars == 0 and result.jetons == 0
    assert book.spent() == spent

def test_cost_2026_and_2027_for_807_seconds():
    engine = GeminiEngine(CostBook(None), Fake())
    lines = tuple(Line("A", ("mot " * 218).strip()) for _ in range(10))   # 2 180 mots = 807 s
    old, new = engine.estimate(lines, D2026), engine.estimate(lines, D2027)
    assert old.seconds == pytest.approx(807, abs=1) and old.dollars == pytest.approx(0.18, abs=0.01)
    assert new.dollars == pytest.approx(0.36, abs=0.01) and new.dollars > 1.9 * old.dollars

def test_ready_needs_the_gemini_key():
    engine = GeminiEngine(CostBook(None), Fake())
    assert engine.ready({}) == "pas_de_cle" and engine.ready({"keys": {"gemini": ""}}) == "pas_de_cle"
    assert engine.ready(CONFIG) == ""
    with pytest.raises(EngineError) as info:
        engine.render(long_lines(1), None, {}, None, D2026)   # type: ignore[arg-type]
    assert info.value.code == "pas_de_cle"

def test_no_lines_is_vide(tmp_path):
    engine, transport, _, work, out = make(tmp_path)
    with pytest.raises(EngineError) as info:
        run(engine, (Line("A", " "),), out, work)
    assert info.value.code == "vide" and transport.calls == []

# -- La clé ne sort jamais ------------------------------------------------------------------------------------------------

def test_key_never_in_errors_logs_or_files(tmp_path, caplog):
    caplog.set_level(logging.DEBUG)
    scenarios = [
        [(401, b"")], [(429, b""), (429, b"")], [RuntimeError("boom " + KEY), RuntimeError("boom " + KEY)],
        [(200, b"x" * 50 + KEY.encode())], [(400, KEY.encode()), (400, KEY.encode())], [answer(mp3(1)), (500, KEY.encode()), (500, b"")],
    ]
    for number, replies in enumerate(scenarios):
        base = tmp_path / str(number)
        engine, _, _, work, out = make(base, *replies)
        try:
            run(engine, long_lines(), out, work)
        except EngineError as error:
            assert KEY not in str(error) and KEY not in repr(error) and KEY not in "".join(
                traceback.format_exception(type(error), error, error.__traceback__))
            assert error.__cause__ is None
    # une réussite : ni le fichier final ni le cache ne contiennent la clé
    engine, _, _, work, out = make(tmp_path / "ok", answer(mp3(1)))
    run(engine, long_lines(1), out, work)
    for path in tmp_path.rglob("*"):
        if path.is_file():
            assert KEY.encode() not in path.read_bytes()
    assert KEY not in caplog.text

def test_log_has_only_codes_and_numbers(tmp_path, caplog):
    caplog.set_level(logging.DEBUG)
    lines = (Line("A", "secret-phrase-privee"), Line("B", "autre confidence"))
    engine, _, _, work, out = make(tmp_path, (404, b"corps-prive"))
    with pytest.raises(EngineError):
        run(engine, lines, out, work)
    assert "secret" not in caplog.text and "confidence" not in caplog.text and "corps-prive" not in caplog.text
    assert "refus" in caplog.text

# -- Transport réel (opener factice) --------------------------------------------------------------------------------------

def test_urllib_transport_bounded_read_and_status(monkeypatch):
    reads: list[int] = []

    class Response:
        status = 200

        def __enter__(self):
            return self

        def __exit__(self, *args):
            return False

        def read(self, n):
            reads.append(n)
            return b"ok"

    class Opener:
        def open(self, request, timeout):
            assert request.get_method() == "POST" and request.full_url == topo_gemini.URL and timeout == 5
            return Response()

    monkeypatch.setattr(topo_gemini.providers, "OPENER", Opener())
    assert topo_gemini.urllib_transport(topo_gemini.URL, {}, b"{}", 5) == (200, b"ok")
    assert reads == [30 * 1024 * 1024 + 1]

    class Broken:
        def open(self, request, timeout):
            raise OSError("réseau")

    monkeypatch.setattr(topo_gemini.providers, "OPENER", Broken())
    assert topo_gemini.urllib_transport(topo_gemini.URL, {}, b"{}", 5) == (0, b"")

def test_transport_uses_no_redirect_opener():
    handlers = [type(h).__name__ for h in topo_gemini.providers.OPENER.handlers]
    assert "_NoRedirect" in handlers


def test_body_follows_the_official_shape_and_the_wav_request_is_bare():
    body = json.loads(topo_gemini.build_body((Line("A", "Bonjour."),), "wav"))
    assert body["input"][0]["type"] == "user_input" and body["response_format"] == {"type": "audio"}


def test_a_wrong_key_answers_400_and_never_falls_back(tmp_path):
    engine, transport, _, work, out = make(tmp_path, (400, b'{"error":{"status":"INVALID_ARGUMENT","details":[{"reason":"API_KEY_INVALID"}]}}'))
    with pytest.raises(EngineError) as error:
        engine.render((Line("A", "Bonjour."),), out, CONFIG, work, date(2026, 12, 2))
    assert error.value.code == "cle_refusee" and engine.cost.spent() == (0, 0)
