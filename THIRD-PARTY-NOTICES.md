# Third-party notices

Full license texts are in [`licenses/`](licenses/). Versions and SHA-256: [`android/libs/SOURCES.txt`](android/libs/SOURCES.txt). The components below are **not stored in this repository**; they end up in the APK when you build it. This list is not legal advice.

| Component | Used for | License | Text |
|---|---|---|---|
| ONNX Runtime Android 1.31.1 | Wake word models | MIT | `licenses/onnxruntime-LICENSE.txt`, `licenses/onnxruntime-ThirdPartyNotices.txt` |
| sherpa-onnx 2.0.1 (with its own ONNX Runtime, MIT) | Dictation, speaker check | Apache-2.0 | `licenses/sherpa-onnx-LICENSE.txt`, `licenses/onnxruntime-LICENSE.txt` |
| Vosk 0.3.75 and `vosk-model-small-fr-0.22` | Wake check, dictation | Apache-2.0 | `licenses/vosk-COPYING.txt` |
| JNA 5.19.1 | Native calls | Apache-2.0 OR LGPL-2.1-or-later (used under Apache-2.0) | `licenses/jna-LICENSE.txt` |
| openWakeWord v0.5.1, `embedding_model.onnx` | Wake word | Google's original model is Apache-2.0; openWakeWord states CC BY-NC-SA 4.0 for every model it ships, so treat it as non-commercial | `licenses/openwakeword-LICENSE.txt`, `licenses/CC-BY-NC-SA-4.0.txt` |
| `hey_jarvis_v0.1.onnx` | Wake word | CC BY-NC-SA 4.0 (non-commercial) | `licenses/CC-BY-NC-SA-4.0.txt` |
| WeSpeaker CAM++ (VoxCeleb), modified | Speaker check | CC BY 4.0 | `licenses/wespeaker-campplus-NOTICE.txt`, `licenses/CC-BY-4.0.txt` |
| NVIDIA Parakeet TDT 0.6b v3 (optional, outside the APK) | Dictation | CC BY 4.0 | `licenses/CC-BY-4.0.txt` |
| CPython 3.14.10 for Android | Embedded server | PSF-2.0 | `licenses/cpython-3.14-LICENSE.txt` |
| OpenSSL 3.5.9 | HTTPS | Apache-2.0 | `licenses/openssl-LICENSE.txt` |

Online data: weather by [Open-Meteo](https://open-meteo.com/) (CC BY 4.0). `melspectrogram.onnx` (license unknown) is only a bench reference on a PC: it is neither in the APK nor here.

The embedded Python ships without its decimal, ctypes, bz2, lzma, zstd, sqlite3 and XML modules, so mpdecimal, libffi, bzip2, xz, zstd, SQLite and expat are not part of the APK.
