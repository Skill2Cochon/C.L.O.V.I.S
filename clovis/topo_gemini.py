"""Topo autonome § 19.3 et 19.6 : moteur de voix Gemini (API Interactions, deux voix, blocs de 210 s au plus).

Une requête = un bloc de répliques (coupé entre deux répliques). Corps : `store` faux, une réplique = un `content` avec
l'annotation `speech_metadata` {speaker, style}, voix A = Charon, B = Aoede. Le style vient de TONS (le modèle d'écriture
n'écrit jamais une consigne de voix). Sortie demandée : MP3 24 kHz (débit non imposé : refusé le 01/12) ; un 400 sur le PREMIER bloc seulement redemande
ce bloc en WAV (jamais si un bloc MP3 a déjà été obtenu). Un seul réessai par requête (429, 5xx, coupure ; pause 5 s) ; chaque
requête partie réserve son coût avant (`topo_cost`), corrigé sur `usage`, à défaut sur la durée réelle de l'audio. Un bloc rendu
est gardé en 0600 sous l'empreinte de sa requête : une reprise ne le repaie pas ; effacé après l'assemblage réussi.
La clé n'apparaît que dans l'en-tête de la requête : jamais dans une exception (le message EST un code), un fichier ou le
journal, qui ne reçoit que des nombres et des codes.
"""
from __future__ import annotations

import base64
import hashlib
import json
import logging
import os
import re
import time
import urllib.error
import urllib.request
from datetime import date
from pathlib import Path
from typing import Callable

from . import privacy, providers, topo_audio, topo_cost
from .i18n import lang_of
from .topo_engine import AudioResult, EngineError, Estimate, Line
from .topo_rules import OCTETS_MAX

log = logging.getLogger("clovis.topo")

URL = "https://generativelanguage.googleapis.com/v1beta/interactions"
PROVIDER = "gemini"   # fournisseur de `providers` dont la clé sert
MODEL = "gemini-3.8-flash-tts"
VOICES = {"A": "Charon", "B": "Aoede"}
TIMEOUT_S = 240
READ_MAX = 30 * 1024 * 1024
WORDS_PER_SECOND = 2.7
BLOCK_SECONDS = 210
RETRY_PAUSE_S = 5
USER_AGENT = "Mozilla/5.0"
FORMATS = {
    "mp3": {"type": "audio", "mime_type": "audio/mp3", "sample_rate": 24000},
    "wav": {"type": "audio"},   # forme du guide officiel : WAV 24 kHz mono 16 bits (essayée au PC le 01/12)
}
_CACHE_RE = re.compile(r"^[0-9a-f]{24}\.bin$")
_BAD_KEY = (b"API_KEY_INVALID", b"API key not valid")   # Google répond 400, pas 401, à une clé fausse
_FREE = (400, 401, 403, 404, 429)   # refusé avant tout son : rien de facturé, la réservation est rendue
_OUT_TOKENS = ("total_output_tokens", "output_tokens", "candidates_token_count")
_IN_TOKENS = ("total_input_tokens", "input_tokens", "prompt_token_count")

# Les 10 tons fermés (§ 19.2) -> consigne de style FIXE, en français.
TONS = {
    "neutre": "Parle d'un ton naturel, vif et direct, comme dans une vraie discussion autour d'un café.",
    "chaleureux": "Parle avec une complicité chaleureuse, simple et vivante, avec le sourire dans la voix.",
    "curieux": "Parle avec une curiosité spontanée et vive, comme quelqu'un qui relance une idée sur le vif.",
    "pensif": "Parle d'un ton posé mais vif et naturel, comme en réfléchissant tout haut avec un ami.",
    "amuse": "Parle d'un ton pince-sans-rire et taquin, avec une pointe d'ironie légère et le sourire en coin.",
    "surpris": "Parle avec une surprise franche et spontanée, un rythme plus vif et une intonation qui monte.",
    "sceptique": "Parle d'un ton dubitatif, malicieux et un peu piquant, en jouant le contradicteur sans lourdeur.",
    "enthousiaste": "Parle avec de l'allant, du relief et une énergie naturelle de conversation, sans crier.",
    "rassurant": "Parle d'un ton calme, simple et rassurant, sans faire de discours.",
    "serieux": "Parle d'un ton net, franc et direct, en allant droit au fait sans lourdeur.",
}

TONS_EN = {
    "neutre": "Speak in a natural, crisp and conversational British tone, as if chatting over coffee.",
    "chaleureux": "Speak with warm, relaxed camaraderie and a genuine smile in the voice.",
    "curieux": "Speak with sharp, spontaneous curiosity, throwing out an idea on the spot.",
    "pensif": "Speak in a thoughtful yet natural, brisk tone, thinking aloud with a friend.",
    "amuse": "Speak in a dry, deadpan, gently teasing tone with subtle irony and a wry smile.",
    "surpris": "Speak with genuine, spontaneous surprise, quicker pace and rising intonation.",
    "sceptique": "Speak in a doubtful, witty and slightly pointed tone, pushing back casually.",
    "enthousiaste": "Speak with upbeat drive, energy and crisp momentum without sounding rehearsed.",
    "rassurant": "Speak in a calm, simple and reassuring tone without lecturing.",
    "serieux": "Speak in a crisp, candid and direct tone, cutting straight to the point.",
}

Transport = Callable[[str, dict, bytes, float], "tuple[int, bytes]"]


def _words(text: str) -> int:
    return len(text.split())


def blocks(lines, max_s: float = BLOCK_SECONDS) -> list[tuple[Line, ...]]:
    """Coupe entre deux répliques (2,7 mots/s). Aucun bloc vide ; une réplique trop longue forme son bloc."""
    out: list[tuple[Line, ...]] = []
    current: list[Line] = []
    seconds = 0.0
    for line in lines:
        if not line.texte.strip():
            continue
        length = _words(line.texte) / WORDS_PER_SECOND
        if current and seconds + length > max_s:
            out.append(tuple(current))
            current, seconds = [], 0.0
        current.append(line)
        seconds += length
    if current:
        out.append(tuple(current))
    return out


def build_body(block, fmt: str = "mp3", lang: str = "fr") -> bytes:
    """Corps JSON de la requête pour un bloc (octets stables : sert aussi d'empreinte du cache)."""
    tones = TONS_EN if str(lang or "").lower().startswith("en") else TONS
    content = []
    for line in block:
        speaker = "B" if str(line.qui).strip().upper() == "B" else "A"
        style = tones.get(line.ton, tones["neutre"])
        content.append({"type": "text", "text": line.texte,
                        "annotations": [{"type": "speech_metadata", "speaker": speaker, "style": style}]})
    body = {
        "model": MODEL,
        "input": [{"type": "user_input", "content": content}],
        "store": False,
        "generation_config": {"speech_config": {"speakers": [{"speaker": k, "voice": v} for k, v in VOICES.items()]}},
        "response_format": FORMATS[fmt],
    }
    return json.dumps(body, ensure_ascii=False, sort_keys=True, separators=(",", ":")).encode("utf-8")


def urllib_transport(url: str, headers: dict, body: bytes, timeout: float) -> tuple[int, bytes]:
    """Transport réel : aucune redirection suivie, lecture bornée. Toute panne réseau rend le statut 0."""
    request = urllib.request.Request(url, data=body, headers=headers, method="POST")
    try:
        with providers.OPENER.open(request, timeout=timeout) as response:
            return response.status, response.read(READ_MAX + 1)
    except urllib.error.HTTPError as error:
        try:
            return error.code, error.read(4096)
        except Exception:
            return error.code, b""
    except Exception:
        return 0, b""


def write_private(path: Path, data: bytes) -> None:
    """Écrit `data` d'un bloc : fichier temporaire en 0600 puis remplacement. Lève OSError."""
    os.makedirs(path.parent, exist_ok=True)
    temporary = path.with_name(path.name + ".tmp")
    descriptor = os.open(temporary, os.O_WRONLY | os.O_CREAT | os.O_TRUNC | getattr(os, "O_BINARY", 0), 0o600)
    try:
        view = memoryview(data)
        while view:
            view = view[os.write(descriptor, view):]
    except BaseException:
        os.close(descriptor)
        try:
            os.unlink(temporary)
        except OSError:
            pass
        raise
    os.close(descriptor)
    os.replace(temporary, path)


def _int_of(usage, names) -> int | None:
    if isinstance(usage, dict):
        for name in names:
            value = usage.get(name)
            if type(value) is int and value >= 0:
                return value
    return None


def _audio_of(answer) -> bytes:
    """Dernier `content` de type audio d'un `model_output`, décodé. Aucun = EngineError("vide")."""
    steps = answer.get("steps") if isinstance(answer, dict) else None
    for step in reversed(steps if isinstance(steps, list) else []):
        if not isinstance(step, dict) or step.get("type") != "model_output":
            continue
        items = step.get("content")
        for item in reversed(items if isinstance(items, list) else []):
            if isinstance(item, dict) and item.get("type") == "audio" and isinstance(item.get("data"), str) and item["data"]:
                try:
                    raw = base64.b64decode(item["data"], validate=False)
                except ValueError:
                    raise EngineError("format") from None
                if len(raw) > OCTETS_MAX:
                    raise EngineError("taille")
                if raw:
                    return raw
    raise EngineError("vide")


class GeminiEngine:
    """Moteur Gemini. `transport(url, headers, corps, délai) -> (statut, octets)` est remplaçable (essais sans réseau)."""

    name = "gemini"

    def __init__(self, cost: topo_cost.CostBook, transport: Transport | None = None,
                 sleep: Callable[[float], None] = time.sleep) -> None:
        self.cost, self.transport, self.sleep = cost, transport or urllib_transport, sleep

    def ready(self, config: dict) -> str:
        return "" if providers.key_for(config, PROVIDER) else "pas_de_cle"

    def estimate(self, lines, today: date) -> Estimate:
        words = sum(_words(line.texte) for line in lines)
        seconds = words / WORDS_PER_SECOND
        return Estimate(seconds, self.cost.estimate(words, seconds, today) / 1_000_000)

    # -- Une requête : réservation, un seul réessai ----------------------------------------------------------------

    def _send(self, body: bytes, key: str, amount: int) -> tuple[int, bytes, int]:
        """(statut, octets, montant réservé de la dernière requête). Chaque requête partie réserve avant."""
        headers = {"Content-Type": "application/json", "x-goog-api-key": key, "User-Agent": USER_AGENT}
        for attempt in (0, 1):
            if not self.cost.reserve(amount):
                raise EngineError("plafond")
            try:
                status, payload = self.transport(URL, headers, body, TIMEOUT_S)
            except Exception:
                status, payload = 0, b""
            if (status == 0 or status == 429 or status >= 500) and attempt == 0:
                self.sleep(RETRY_PAUSE_S)
                if status == 429:
                    self.cost.settle(amount, 0)
                continue
            if status in _FREE:
                self.cost.settle(amount, 0)
            return status, payload, amount
        raise EngineError("interne")   # inatteignable

    def _fetch(self, block, fmt: str, key: str, today: date, stats: dict, workdir: Path, fallback: bool, lang: str = "fr"):
        """(audio, genre demandé) d'un bloc : cache d'abord, sinon requête (repli WAV possible si `fallback`)."""
        body = build_body(block, fmt, lang=lang)
        block_file = hashlib.sha256(body).hexdigest()[:24] + ".bin"
        cached = self._cached(workdir / block_file)
        if cached is not None:
            return cached, fmt
        words = sum(_words(line.texte) for line in block)
        amount = topo_cost.padded(self.cost.estimate(words, words / WORDS_PER_SECOND, today))
        status, payload, reserved = self._send(body, key, amount)
        if status == 400 and any(mark in payload for mark in _BAD_KEY):
            raise EngineError("cle_refusee")
        if status == 400 and fallback and fmt == "mp3":
            return self._fetch(block, "wav", key, today, stats, workdir, False, lang=lang)
        if status in (401, 403):
            raise EngineError("cle_refusee")
        if status == 429:
            raise EngineError("quota")
        if status == 0 or status >= 500:
            raise EngineError("reseau")
        if status != 200:
            raise EngineError("refus")
        if len(payload) > READ_MAX:
            raise EngineError("taille")
        try:
            answer = json.loads(payload)
        except ValueError:
            raise EngineError("vide") from None
        audio = _audio_of(answer)
        try:
            seconds = topo_audio.assemble([audio])[2]
        except ValueError:
            raise EngineError("format") from None
        usage = answer.get("usage") if isinstance(answer, dict) else None
        out_tokens = _int_of(usage, _OUT_TOKENS)
        in_tokens = _int_of(usage, _IN_TOKENS)
        out_tokens = round(seconds * topo_cost.TOKENS_PER_SECOND) if out_tokens is None else out_tokens
        in_tokens = words * topo_cost.TOKENS_PER_WORD if in_tokens is None else in_tokens
        real = topo_cost.tokens_cost(out_tokens, in_tokens, today)
        self.cost.settle(reserved, real)
        stats["jetons"] += out_tokens
        stats["micro"] += real
        try:
            write_private(workdir / block_file, audio)
        except OSError:
            pass   # pas de cache : seulement une reprise qui repayerait
        return audio, fmt

    @staticmethod
    def _cached(path: Path) -> bytes | None:
        try:
            data = path.read_bytes()
        except OSError:
            return None
        return data if topo_audio.kind_of(data) else None

    # -- Fabrication complète --------------------------------------------------------------------------------------

    def render(self, lines, out_path: Path, config: dict, workdir: Path, today: date) -> AudioResult:
        key = providers.key_for(config, PROVIDER)
        if not key:
            raise EngineError("pas_de_cle")
        parts = blocks(tuple(lines))
        if not parts:
            raise EngineError("vide")
        lang = lang_of(config)
        done = 0
        try:
            privacy.private_dir(workdir)
            stats = {"jetons": 0, "micro": 0}
            datas: list[bytes] = []
            chunks: list[tuple[int, float]] = []
            fmt = "mp3"
            for index, block in enumerate(parts):
                if index == 0:
                    # Reprise : un bloc déjà gardé en WAV vaut décision de repli (sans nouvelle requête).
                    if self._cached(workdir / (hashlib.sha256(build_body(block, "mp3", lang=lang)).hexdigest()[:24] + ".bin")) is None \
                            and self._cached(workdir / (hashlib.sha256(build_body(block, "wav", lang=lang)).hexdigest()[:24] + ".bin")) is not None:
                        fmt = "wav"
                    audio, asked = self._fetch(block, fmt, key, today, stats, workdir, True, lang=lang)
                    fmt = topo_audio.kind_of(audio) or asked   # le genre réellement reçu commande la suite
                else:
                    audio, _ = self._fetch(block, fmt, key, today, stats, workdir, False, lang=lang)
                datas.append(audio)
                try:
                    chunks.append((len(block), float(topo_audio.assemble([audio])[2])))
                except ValueError:
                    chunks.append((len(block), max(1.0, sum(_words(line.texte) for line in block) / WORDS_PER_SECOND)))
                done = index + 1
            try:
                data, kind, seconds = topo_audio.assemble(datas)
            except ValueError:
                raise EngineError("format") from None
            if len(data) > OCTETS_MAX:
                raise EngineError("taille")
            write_private(out_path, data)
        except EngineError as error:
            log.warning("topo gemini : echec (code %s, blocs faits %d sur %d)", error.code, done, len(parts))
            raise
        except Exception:
            log.warning("topo gemini : echec (code interne, blocs faits %d sur %d)", done, len(parts))
            raise EngineError("interne") from None
        for path in workdir.glob("*.bin"):
            if _CACHE_RE.match(path.name):
                try:
                    path.unlink()
                except OSError:
                    pass
        return AudioResult(out_path, kind, int(round(seconds)), len(data), stats["jetons"], stats["micro"] / 1_000_000,
                           len(parts), tuple(chunks))


_MEMORY_BOOK = topo_cost.CostBook(None)


def default_engine(directory: Path | None = None) -> GeminiEngine:
    """Moteur réel. Sans dossier, les plafonds ne vivent qu'en mémoire (essais)."""
    return GeminiEngine(topo_cost.shared(directory) if directory is not None else _MEMORY_BOOK)
