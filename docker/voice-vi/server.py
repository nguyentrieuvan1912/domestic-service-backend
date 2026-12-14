import json
import logging
import subprocess
import tempfile
import threading
from http import HTTPStatus
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

import numpy as np
import sherpa_onnx

RATE = 16000
MAX_BYTES = 2 * 1024 * 1024
WINDOW = 512
busy = threading.Lock()

recognizer = sherpa_onnx.OfflineRecognizer.from_transducer(
    encoder="/models/encoder.int8.onnx",
    decoder="/models/decoder.int8.onnx",
    joiner="/models/joiner.int8.onnx",
    tokens="/models/tokens.txt",
    num_threads=4,
    sample_rate=RATE,
    feature_dim=80,
    decoding_method="greedy_search",
)
vad_config = sherpa_onnx.VadModelConfig()
vad_config.sample_rate = RATE
vad_config.silero_vad.model = "/models/silero_vad.onnx"
vad_config.silero_vad.threshold = 0.45
vad_config.silero_vad.min_speech_duration = 0.12
vad_config.silero_vad.window_size = WINDOW
vad = sherpa_onnx.VoiceActivityDetector(vad_config, buffer_size_in_seconds=31)


def decode_audio(audio):
    # A seekable input is needed for M4A files with metadata at the end.
    with tempfile.NamedTemporaryFile() as recording:
        recording.write(audio)
        recording.flush()
        result = subprocess.run(
            ["ffmpeg", "-nostdin", "-loglevel", "error", "-protocol_whitelist", "file,pipe",
             "-format_whitelist", "wav,mov,mp4,m4a,3gp,3g2,mj2,matroska,webm,ogg",
             "-threads", "1", "-i", recording.name, "-map", "0:a:0", "-vn", "-t", "30",
             "-ac", "1", "-ar", str(RATE), "-f", "s16le", "pipe:1"],
            stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, timeout=5, check=True,
        )
    return np.frombuffer(result.stdout, dtype="<i2").astype(np.float32) / 32768


def has_speech(samples):
    vad.reset()
    for offset in range(0, len(samples), WINDOW):
        vad.accept_waveform(samples[offset:offset + WINDOW])
        if not vad.empty():
            return True
    # Give the detector time to close a segment when the user stops mid-breath.
    vad.accept_waveform(np.zeros(RATE, dtype=np.float32))
    vad.flush()
    return not vad.empty()


def transcribe(samples):
    if not has_speech(samples):
        return ""
    # Use VAD only as a gate. Decode the original utterance with all its quiet syllables.
    stream = recognizer.create_stream()
    stream.accept_waveform(RATE, samples)
    recognizer.decode_stream(stream)
    text = " ".join(stream.result.text.split())
    return text.capitalize() if text.isupper() else text


class Handler(BaseHTTPRequestHandler):
    timeout = 4

    def do_GET(self):
        if self.path == "/health":
            self.reply(HTTPStatus.OK, {"status": "ok"})
        else:
            self.reply(HTTPStatus.NOT_FOUND)

    def do_POST(self):
        if self.path != "/transcribe":
            self.reply(HTTPStatus.NOT_FOUND)
            return
        length = self.headers.get("Content-Length", "")
        if not length.isascii() or not length.isdecimal() or len(length) > 8 or int(length) < 1:
            self.reply(HTTPStatus.BAD_REQUEST)
            return
        size = int(length)
        if size > MAX_BYTES:
            self.reply(HTTPStatus.REQUEST_ENTITY_TOO_LARGE)
            return
        if not busy.acquire(blocking=False):
            self.reply(HTTPStatus.SERVICE_UNAVAILABLE)
            return
        try:
            audio = self.rfile.read(size)
            if len(audio) != size:
                self.reply(HTTPStatus.BAD_REQUEST)
                return
            text = transcribe(decode_audio(audio))
        except TimeoutError:
            return
        except (subprocess.CalledProcessError, subprocess.TimeoutExpired):
            self.reply(HTTPStatus.UNPROCESSABLE_ENTITY)
            return
        except Exception:
            logging.exception("Voice inference failed")
            self.reply(HTTPStatus.SERVICE_UNAVAILABLE)
            return
        finally:
            busy.release()
        if text:
            self.reply(HTTPStatus.OK, {"text": text})
        else:
            self.reply(HTTPStatus.UNPROCESSABLE_ENTITY)

    def reply(self, status, result=None):
        body = json.dumps(result or {}, ensure_ascii=False).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def log_message(self, format, *args):
        # The worker handles recordings in memory and tmpfs, with no request logs.
        pass


if __name__ == "__main__":
    ThreadingHTTPServer(("0.0.0.0", 8080), Handler).serve_forever()
