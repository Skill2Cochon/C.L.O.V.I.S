"""2.8 : synthèse vocale studio Google Cloud Text-to-Speech — Chirp 3: HD (`Charon` FR / EN-GB).

Utilise la clé Google / Gemini déjà enregistrée (Cloud Text-to-Speech API).
Plafond mensuel strict à `MONTHLY_CAP_CHARS` (900 000 caractères/mois) sous le palier gratuit officiel de
1 000 000 caractères/mois pour garantir un coût nul (0 $), avec cache LRU en mémoire et repli instantané sur la voix
locale Android en cas d'absence de clé, de quota atteint ou de panne réseau.
Aucun texte ni aucune clé dans les journaux : uniquement des nombres et des codes courts.
"""
from __future__ import annotations

import base64
import json
import logging
import re
import threading
import time
import urllib.error
import urllib.request
from collections import OrderedDict
from datetime import datetime
from pathlib import Path
from typing import Callable

from . import policy, privacy, providers

log = logging.getLogger("clovis.voice")

URL = "https://texttospeech.googleapis.com/v1/text:synthesize"
PROVIDER = "gemini"
SETTING_KEY = "voice_cloud_tts"
MODE_CHIRP3 = "chirp3"
MONTHLY_CAP_CHARS = 900_000
MAX_TEXT_CHARS = 1200
TIMEOUT_S = 4.0
READ_MAX = 4 * 1024 * 1024
CACHE_MAX = 48
CACHE_TEXT_MAX = 180
FILE_NAME = "cloud-tts-usage.json"

VOICES = {
    "fr": ("fr-FR", "fr-FR-Chirp3-HD-Charon"),
    "en": ("en-GB", "en-GB-Chirp3-HD-Charon"),
}

_FR_ACCENTS = re.compile(r"[àâäçéèêëîïôöùûüÿœæÀÂÄÇÉÈÊËÎÏÔÖÙÛÜŸŒÆ]")
_EN_WORDS = frozenset({
    "the", "you", "your", "shall", "would", "could", "should", "with", "this", "that", "have", "from",
    "morning", "evening", "please", "message", "sent", "calling", "appointment", "calendar", "weather",
    "sir", "madam", "very", "well", "indeed", "certainly", "schedule",
})
_FR_WORDS = frozenset({
    "le", "la", "les", "un", "une", "des", "vous", "tu", "ton", "ta", "tes", "votre", "bonjour", "bonsoir",
    "merci", "avec", "pour", "dans", "sur", "message", "envoye", "demain", "aujourd", "monsieur", "madame",
})
_FREE_CODES = (400, 401, 403, 404, 429)
Transport = Callable[[str, dict, bytes, float], "tuple[int, bytes]"]


def pick_lang(text: str, hint: str = "fr") -> str:
    """Choisit `fr` ou `en` selon `hint` et les indices lexicaux du texte."""
    words = set(re.findall(r"[a-z]{2,}", text.lower()))
    has_fr_accent = bool(_FR_ACCENTS.search(text))
    en_hits = len(words & _EN_WORDS)
    fr_hits = len(words & _FR_WORDS)
    if str(hint or "").lower().startswith("en"):
        if (has_fr_accent or fr_hits >= 3) and en_hits == 0:
            return "fr"
        return "en"
    if not has_fr_accent and en_hits >= 2 and en_hits > fr_hits:
        return "en"
    return "fr"


def urllib_transport(url: str, headers: dict, body: bytes, timeout: float) -> tuple[int, bytes]:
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


class UsageBook:
    """Compteur mensuel atomique en 0600 : bloque avant de dépasser `MONTHLY_CAP_CHARS`."""

    def __init__(self, path: Path | None, cap: int = MONTHLY_CAP_CHARS,
                 clock: Callable[[], float] = time.time) -> None:
        self._path = path
        self._cap = max(0, int(cap))
        self._clock = clock
        self._lock = threading.Lock()
        self._mem: dict | None = None

    def _month(self) -> str:
        return datetime.fromtimestamp(self._clock()).strftime("%Y-%m")

    def _read(self) -> dict:
        month = self._month()
        if self._path is None:
            raw = dict(self._mem) if self._mem else {}
        else:
            try:
                raw = json.loads(self._path.read_text(encoding="utf-8"))
            except (FileNotFoundError, OSError, ValueError):
                raw = {}
        if not isinstance(raw, dict) or raw.get("month") != month:
            return {"month": month, "chars": 0}
        chars = raw.get("chars")
        return {"month": month, "chars": chars if type(chars) is int and chars >= 0 else 0}

    def _write(self, data: dict) -> bool:
        if self._path is None:
            self._mem = dict(data)
            return True
        try:
            privacy.write_atomic(self._path, json.dumps(data))
            return True
        except OSError:
            return False

    def reserve(self, chars: int) -> bool:
        n = max(0, int(chars))
        with self._lock:
            state = self._read()
            if state["chars"] + n > self._cap:
                return False
            state["chars"] += n
            return self._write(state)

    def refund(self, chars: int) -> None:
        n = max(0, int(chars))
        if n <= 0:
            return
        with self._lock:
            state = self._read()
            state["chars"] = max(0, state["chars"] - n)
            self._write(state)

    def status(self) -> dict:
        with self._lock:
            state = self._read()
            return {"month": state["month"], "used_chars": state["chars"], "cap_chars": self._cap}


class CloudTts:
    """Client Google Cloud TTS Chirp 3: HD avec cache mémoire et plafond mensuel gratuit."""

    def __init__(self, usage: UsageBook | None = None, transport: Transport | None = None) -> None:
        self.usage = usage or UsageBook(None)
        self.transport = transport or urllib_transport
        self._cache: OrderedDict[tuple[str, float, str], bytes] = OrderedDict()
        self._cache_lock = threading.Lock()

    def status(self, config: dict) -> dict:
        out = self.usage.status()
        out["mode"] = policy.setting(config, SETTING_KEY)
        out["has_key"] = bool(providers.key_for(config, PROVIDER))
        out["voices"] = {k: v[1] for k, v in VOICES.items()}
        return out

    def _from_cache(self, key: tuple[str, float, str]) -> bytes | None:
        with self._cache_lock:
            hit = self._cache.get(key)
            if hit is not None:
                self._cache.move_to_end(key)
            return hit

    def _put_cache(self, key: tuple[str, float, str], data: bytes) -> None:
        with self._cache_lock:
            self._cache[key] = data
            self._cache.move_to_end(key)
            while len(self._cache) > CACHE_MAX:
                self._cache.popitem(last=False)

    def synthesize(self, text: object, config: dict, lang_hint: str = "fr",
                   rate: float = 1.0) -> tuple[bytes | None, str]:
        """(octets MP3, raison). Raison vaut `ok`/`cache` si audio prêt, sinon motif court du repli."""
        if policy.setting(config, SETTING_KEY) != MODE_CHIRP3:
            return None, "off"
        key = providers.key_for(config, PROVIDER)
        if not key:
            return None, "no_key"
        clean = " ".join(str(text or "").split())[:MAX_TEXT_CHARS].strip()
        if not clean:
            return None, "empty"
        lang = pick_lang(clean, lang_hint)
        lang_code, voice_name = VOICES[lang]
        try:
            speed = round(max(0.6, min(1.6, float(rate))), 2)
        except (TypeError, ValueError):
            speed = 1.0
        cache_key = (voice_name, speed, clean)
        cached = self._from_cache(cache_key)
        if cached is not None:
            return cached, "cache"
        chars = len(clean)
        if not self.usage.reserve(chars):
            log.info("cloud tts : plafond mensuel atteint")
            return None, "cap"
        payload = {
            "input": {"text": clean},
            "voice": {"languageCode": lang_code, "name": voice_name},
            "audioConfig": {"audioEncoding": "MP3", "speakingRate": speed},
        }
        body = json.dumps(payload, ensure_ascii=False).encode("utf-8")
        headers = {"Content-Type": "application/json", "X-Goog-Api-Key": key}
        try:
            status, raw = self.transport(URL, headers, body, TIMEOUT_S)
        except Exception:
            status, raw = 0, b""
        if status != 200 or not raw or len(raw) > READ_MAX:
            if status in _FREE_CODES or status == 0 or status >= 500 or not raw:
                self.usage.refund(chars)
            code = "api_disabled" if status == 403 else ("bad_key" if status in (400, 401)
                                                       else ("quota" if status == 429 else "network"))
            log.info("cloud tts : repli (%s, http %d)", code, status)
            return None, code
        try:
            doc = json.loads(raw)
            encoded = doc.get("audioContent") if isinstance(doc, dict) else None
            if not isinstance(encoded, str) or not encoded:
                self.usage.refund(chars)
                return None, "empty"
            audio = base64.b64decode(encoded, validate=False)
        except (ValueError, TypeError):
            self.usage.refund(chars)
            return None, "format"
        if not audio:
            self.usage.refund(chars)
            return None, "empty"
        if chars <= CACHE_TEXT_MAX:
            self._put_cache(cache_key, audio)
        log.info("cloud tts : ok (%s, %d car., %d octets)", lang_code, chars, len(audio))
        return audio, "ok"
