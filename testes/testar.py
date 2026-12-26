"""Testa o motor de download com um vídeo gerado aqui, sem internet.

Precisa de ffmpeg no computador e de: pip install "yt-dlp[default]"
"""
import functools
import http.server
import json
import os
import re
import shutil
import signal
import subprocess
import sys
import tempfile
import threading
import time
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

MOTOR = Path(__file__).resolve().parent.parent / "android/app/src/main/assets/trabalhador.py"
tmp = Path(tempfile.mkdtemp())
(tmp / "web").mkdir()
subprocess.run(["ffmpeg", "-loglevel", "error", "-f", "lavfi", "-i", "testsrc2=s=1280x720:r=30:d=60", "-f", "lavfi",
                "-i", "sine=f=440:d=60", "-c:v", "libx264", "-preset", "ultrafast", "-g", "300", "-c:a", "aac",
                "-movflags", "+faststart", str(tmp / "web/filme.mp4")], check=True)


class Mudo(http.server.SimpleHTTPRequestHandler):
    def log_message(self, *a):
        pass


class Site(http.server.ThreadingHTTPServer):
    def handle_error(self, *a):
        pass


site = Site(("127.0.0.1", 0), functools.partial(Mudo, directory=str(tmp / "web")))
threading.Thread(target=site.serve_forever, daemon=True).start()
URL = f"http://127.0.0.1:{site.server_address[1]}/filme.mp4"
os.environ["no_proxy"] = "127.0.0.1"
# Como no Android: o ffmpeg tem outro nome e não está no PATH.
(tmp / "libs").mkdir()
for prog in ("ffmpeg", "ffprobe"):
    (tmp / "libs" / f"lib{prog}.so").symlink_to(shutil.which(prog))
AMBIENTE = {**os.environ, "PATH": "/nada", "BT_FFMPEG": str(tmp / "libs/libffmpeg.so")}


def abrir(pedido):
    p = subprocess.Popen([sys.executable, str(MOTOR)], stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                         stderr=subprocess.DEVNULL, encoding="utf-8", env=AMBIENTE)
    p.stdin.write(json.dumps(pedido) + "\n")
    p.stdin.close()
    return p


def baixar(nome, duracao, **k):
    pasta = tmp / nome
    p = abrir({"acao": "baixar", "url": URL, "pasta": str(pasta), "temp": str(pasta / "temp"), **k})
    ev = [json.loads(x) for x in p.stdout]
    assert ev[-1]["tipo"] == "pronto", (nome, ev[-1])
    pct = [e["pct"] for e in ev if e["tipo"] == "progresso"]
    assert pct == sorted(pct), (nome, "a barra voltou para trás")
    arqs = ev[-1]["arquivos"]
    assert len(arqs) == len(duracao), arqs
    for a, d in zip(arqs, duracao):
        t = subprocess.run(["ffmpeg", "-i", a], capture_output=True, text=True, errors="ignore").stderr
        h, m, s = re.search(r"Duration: (\d+):(\d+):([\d.]+)", t).groups()
        real = int(h) * 3600 + int(m) * 60 + float(s)
        assert abs(real - d) < 0.3, (nome, real, d)
        assert "Audio:" in t and (k["modo"] == "audio" or "Video:" in t), t
        assert k["formato"] == "original" or a.endswith("." + k["formato"]), a
    return f"ok {nome} ({len(set(pct))} passos na barra)"


def cancelar():
    p = abrir({"acao": "baixar", "url": URL, "pasta": str(tmp / "c"), "temp": str(tmp / "c/temp"), "modo": "video",
               "formato": "webm", "trechos": [{"inicio": 0, "fim": 59}]})
    for linha in p.stdout:
        if "trecho" in linha:
            break
    p.send_signal(signal.SIGTERM)
    p.wait(5)
    time.sleep(0.3)
    vivos = subprocess.run(["pgrep", "-f", str(tmp / "c")], capture_output=True, text=True).stdout
    assert not vivos, "sobrou ffmpeg rodando"
    return "ok cancelar derruba o ffmpeg"


ev = [json.loads(x) for x in abrir({"acao": "analisar", "url": URL}).stdout]
assert ev[-1]["tipo"] == "analise", ev
ev = [json.loads(x) for x in abrir({"acao": "analisar", "url": URL + "x"}).stdout]
assert ev[-1]["tipo"] == "erro" and ev[-1]["erro"], ev
print("ok análise e erro")
T = [{"inicio": 7, "fim": 12}]
casos = [functools.partial(baixar, f"video-{f}", [5], modo="video", formato=f, trechos=T) for f in ("mp4", "mkv", "webm", "mov")]
casos += [functools.partial(baixar, f"audio-{f}", [5], modo="audio", formato=f, trechos=T)
          for f in ("mp3", "m4a", "opus", "flac", "wav", "original")]
casos += [functools.partial(baixar, "dois-trechos", [20, 19.5], modo="video", formato="mp4",
                            trechos=[{"inicio": 0, "fim": 20}, {"inicio": 30.5, "fim": 50}]),
          functools.partial(baixar, "inteiro-mp4", [60], modo="video", formato="mp4", qualidade=720),
          functools.partial(baixar, "inteiro-mp3", [60], modo="audio", formato="mp3", bitrate=192), cancelar]
with ThreadPoolExecutor(2) as ex:
    for f in [ex.submit(c) for c in casos]:
        print(f.result())
print("TUDO CERTO")
