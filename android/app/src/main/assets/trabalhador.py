"""Processo separado que analisa um link ou faz um download.

Recebe um pedido em JSON pela entrada padrão e responde uma linha de JSON por evento.
Rodar em processo próprio permite cancelar tudo (inclusive o ffmpeg) de uma vez.
"""
import base64
import json
import os
import re
import signal
import sys
import threading
import time

SAIDA = None
LIMITE_LISTA = 1000


def emitir(tipo, **dados):
    SAIDA.write(json.dumps({"tipo": tipo, **dados}, ensure_ascii=True) + "\n")
    SAIDA.flush()


class Registro:
    """Recebe as mensagens do yt-dlp e guarda os erros."""

    def __init__(self):
        self.erros = []

    def debug(self, msg):
        pass

    info = debug

    def warning(self, msg):
        print("aviso:", msg, file=sys.stderr)

    def error(self, msg):
        self.erros.append(re.sub(r"\x1b\[[0-9;]*m", "", str(msg)))


def opcoes_base(pedido, registro):
    o = {
        "quiet": True,
        "noprogress": True,
        "logger": registro,
        "socket_timeout": 30,
        "retries": 10,
        "fragment_retries": 10,
        "noplaylist": True,
        "cachedir": False,
    }
    if os.environ.get("BT_FFMPEG"):
        o["ffmpeg_location"] = os.environ["BT_FFMPEG"]
        # Os trechos ignoram a opção acima e só olham esta variável.
        from yt_dlp.postprocessor.ffmpeg import FFmpegPostProcessor

        FFmpegPostProcessor._ffmpeg_location.set(os.environ["BT_FFMPEG"])
    if os.environ.get("BT_QJS"):  # o YouTube exige um motor de JavaScript
        o["js_runtimes"] = {"quickjs": {"path": os.environ["BT_QJS"]}}
    if pedido.get("cookies"):
        o["cookiefile"] = pedido["cookies"]
    return o


ERROS = (
    (r"not a bot", "O YouTube desconfiou da sua conexão. Troque entre Wi-Fi e dados móveis, ou espere um pouco, e tente de novo."),
    (r"\[instagram.*(login|log in|rate-limit|empty media|cookies|not available)",
     "O Instagram pediu login para esse post. Toque em Ajustes e entre na sua conta."),
    (r"confirm your age|age-restricted", "Vídeo com restrição de idade. O app não consegue baixar esse."),
    (r"private video|video is private", "Esse vídeo é privado."),
    (r"login required|log in|use --cookies|members-only|join this channel", "Esse conteúdo é fechado: só abre para quem tem acesso no site."),
    (r"\bDRM\b", "Esse vídeo tem proteção contra cópia (DRM) e não dá para baixar."),
    (r"not available in your country|geo.?restrict", "Esse vídeo é bloqueado no seu país."),
    (r"no video|there is no video", "Esse post não tem vídeo. O app não baixa fotos."),
    (r"unsupported url", "Não reconheci esse link. Use o botão Compartilhar do vídeo e copie de lá."),
    (r"no space left", "Acabou o espaço no celular."),
    (r"HTTP Error 429", "O site pediu uma pausa por excesso de downloads. Espere um pouco e tente de novo."),
    (r"HTTP Error 403", "O site recusou o download. Toque em Ajustes, depois em Atualizar, e tente de novo."),
    (r"timed out|getaddrinfo|name resolution|connection|unable to connect|unreachable|no address",
     "Sem conexão com o site. Confira a internet e tente de novo."),
    (r"unavailable|has been removed|HTTP Error 404", "Esse vídeo não existe mais ou está indisponível."),
)


def traduzir(msg):
    for padrao, texto in ERROS:
        if re.search(padrao, msg, re.I):
            return texto
    return "Não deu certo. Toque em Ajustes, depois em Atualizar, e tente de novo."


# ---------- Análise ----------

def capa_embutida(ydl, url):
    """Baixa a capa aqui, porque o Instagram não deixa outra página exibi-la."""
    try:
        r = ydl.urlopen(url)
        dados = r.read(3_000_000)
        tipo = (r.headers.get("Content-Type") or "image/jpeg").split(";")[0]
        if tipo.startswith("image/"):
            return f"data:{tipo};base64," + base64.b64encode(dados).decode()
    except Exception as e:
        print("aviso: sem capa:", e, file=sys.stderr)
    return None


def capa_de(item):
    if item.get("thumbnail"):
        return item["thumbnail"]
    capas = [c for c in item.get("thumbnails") or [] if c.get("url")]
    return capas[-1]["url"] if capas else None


def qualidades(info):
    lados = set()
    for f in info.get("formats") or []:
        if f.get("vcodec") == "none" or not f.get("height"):
            continue
        lados.add(min(f["height"], f.get("width") or f["height"]))
    return sorted((x for x in lados if x >= 144), reverse=True)


def resumo(info, url, indice=None):
    return {
        "url": url,
        "indice": indice,
        "id": info.get("id"),
        "titulo": info.get("title") or info.get("id") or url,
        "autor": info.get("uploader") or info.get("channel"),
        "duracao": info.get("duration"),
        "capa": capa_de(info),
        "site": info.get("extractor_key") or info.get("ie_key"),
    }


def analisar(pedido):
    import yt_dlp

    url, registro = pedido["url"], Registro()
    o = opcoes_base(pedido, registro)
    o.update(extract_flat="in_playlist", playlistend=LIMITE_LISTA, ignore_no_formats_error=False)
    if pedido.get("lista_inteira"):
        o["noplaylist"] = False
    with yt_dlp.YoutubeDL(o) as ydl:
        info = ydl.extract_info(url, download=False)
        if not info:
            raise RuntimeError("Nada encontrado nesse link.")
        if info.get("_type") in ("playlist", "multi_video"):
            itens = []

            def juntar(lista, origem, nivel=0):
                for n, e in enumerate(lista.get("entries") or [], 1):
                    if not e or len(itens) >= LIMITE_LISTA:
                        continue
                    # Um canal vem dividido em abas (vídeos, shorts...): abre cada uma.
                    if e.get("ie_key") == "YoutubeTab" and nivel < 2:
                        juntar(ydl.extract_info(e["url"], download=False) or {}, e["url"], nivel + 1)
                    elif e.get("entries"):
                        juntar(e, origem, nivel + 1)
                    elif e.get("_type") in ("url", "url_transparent"):
                        itens.append(resumo(e, e["url"]))
                    else:
                        # Post com vários vídeos: todos têm o mesmo link, muda a posição.
                        itens.append(resumo(e, origem, n))

            juntar(info, url)
            if not itens:
                raise RuntimeError("Não há vídeos nesse link.")
            emitir("analise", lista=True, titulo=info.get("title") or "Lista", itens=itens,
                   cortada=len(itens) >= LIMITE_LISTA)
            return
        r = resumo(info, info.get("webpage_url") or url)
        r["capa"] = capa_embutida(ydl, r["capa"]) if r["capa"] else None
        r["qualidades"] = qualidades(info)
        r["ao_vivo"] = bool(info.get("is_live"))
        r["capitulos"] = [
            {"titulo": c.get("title") or "Capítulo", "inicio": c["start_time"], "fim": c["end_time"]}
            for c in info.get("chapters") or [] if c.get("end_time")
        ]
        emitir("analise", lista=False, titulo=r["titulo"], itens=[r])


# ---------- Download ----------

def montar_opcoes(pedido, registro, arq_progresso):
    from yt_dlp.utils import download_range_func

    o = opcoes_base(pedido, registro)
    trechos = pedido.get("trechos") or []
    audio = pedido["modo"] == "audio"
    fmt = pedido["formato"]
    pps = []

    if audio:
        o["format"] = "ba/b"
        if fmt == "m4a":
            o["format_sort"] = ["acodec:aac"]
        pps.append({"key": "FFmpegExtractAudio", "preferredcodec": "best" if fmt == "original" else fmt,
                    "preferredquality": str(pedido.get("bitrate") or 0)})
    else:
        # "res" olha o menor lado, então 1080 também vale para vídeo em pé.
        q = pedido.get("qualidade")
        res = f"res:{q}" if q else "res"
        o["format"] = "bv*+ba/b/bv*"
        if fmt == "mp4":
            o["format_sort"] = [res, "fps", "vcodec:h264", "acodec:aac"]
        elif fmt == "webm":
            o["format"] = "bv[ext=webm]+ba[ext=webm]/bv*+ba/b/bv*"
            o["format_sort"] = [res, "fps"]
        elif fmt == "mov":
            o["format_sort"] = ["vcodec:h264", res, "fps", "acodec:aac"]
        else:
            o["format_sort"] = [res, "fps"]
        o["merge_output_format"] = {"mov": "mp4/mkv", "webm": "webm/mkv"}.get(fmt, fmt)
        if fmt == "webm":
            pps.append({"key": "FFmpegVideoConvertor", "preferedformat": "webm"})
        else:
            pps.append({"key": "FFmpegVideoRemuxer", "preferedformat": fmt})
        leg = pedido.get("legenda")
        if leg and not trechos and fmt != "mov":
            o.update(writesubtitles=True, writeautomaticsub=True, ignoreerrors=True,
                     subtitleslangs={"pt": ["pt", "pt-BR", "pt-orig"], "en": ["en", "en-orig"],
                                     "es": ["es", "es-orig"]}[leg])
            pps.append({"key": "FFmpegEmbedSubtitle"})

    pps.append({"key": "FFmpegMetadata", "add_metadata": True, "add_chapters": not trechos})
    if audio and fmt in ("mp3", "m4a", "opus", "flac"):
        o["writethumbnail"] = True
        pps.append({"key": "EmbedThumbnail"})

    nome = "%(title).140B [%(id)s]"
    if not audio:
        nome += "%(height& {}p|)s"
    if trechos:
        nome += " (%(section_start>%H.%M.%S)s a %(section_end>%H.%M.%S)s)"
        o["download_ranges"] = download_range_func(None, [(t["inicio"], t["fim"]) for t in trechos])
        saida = ["-progress", arq_progresso, "-b:a", "256k"]
        o["force_keyframes_at_cuts"] = audio or pedido.get("corte_exato", True)
        if not audio and o["force_keyframes_at_cuts"]:
            saida += (["-deadline", "realtime", "-cpu-used", "5", "-crf", "32", "-b:v", "0"] if fmt == "webm"
                      else ["-preset", "veryfast", "-crf", "20", "-pix_fmt", "yuv420p"])
        o["external_downloader_args"] = {"ffmpeg_o": saida}

    if pedido.get("indice"):
        o.update(noplaylist=False, playlist_items=str(pedido["indice"]))
    o.update(
        outtmpl={"default": nome + ".%(ext)s"},
        paths={"home": pedido["pasta"], "temp": pedido["temp"]},
        postprocessors=pps,
        overwrites=True,
        concurrent_fragment_downloads=4,
        windowsfilenames=True,
    )
    return o


class Progresso:
    """Junta vídeo, áudio e trechos numa única barra que só anda para a frente."""

    def __init__(self, trechos, arquivo):
        self.duracoes = [t["fim"] - t["inicio"] for t in trechos]
        self.arquivo, self.feito, self.pct, self.fim = arquivo, 0, 0.0, False
        self.ultimo, self.teve_video = 0, False
        if trechos:
            threading.Thread(target=self.vigiar, daemon=True).start()

    def enviar(self, pct, etapa, **extra):
        if pct is not None:
            self.pct = max(self.pct, min(pct, 98))
        emitir("progresso", pct=round(self.pct, 1), etapa=etapa, **extra)

    def vigiar(self):
        """Com trechos quem baixa é o ffmpeg, que anota o andamento num arquivo."""
        total = sum(self.duracoes) or 1
        while not self.fim:
            time.sleep(0.4)
            try:
                with open(self.arquivo, encoding="utf-8", errors="ignore") as f:
                    texto = f.read()
            except OSError:
                continue
            tempos = re.findall(r"out_time_us=(\d+)", texto)
            if not tempos or self.feito >= len(self.duracoes):
                continue
            agora = min(int(tempos[-1]) / 1e6, self.duracoes[self.feito])
            vel = re.findall(r"speed=\s*([\d.]+)x", texto)
            falta = total - sum(self.duracoes[:self.feito]) - agora
            v = float(vel[-1]) if vel else 0
            n = len(self.duracoes)
            self.enviar(98 * (total - falta) / total,
                        f"Baixando trecho {self.feito + 1} de {n}" if n > 1 else "Baixando o trecho",
                        restante=falta / v if v else None)

    def baixando(self, d):
        if self.duracoes:
            if d["status"] == "finished":
                self.feito += 1
            return
        if d["status"] != "downloading" or time.time() - self.ultimo < 0.25:
            return
        self.ultimo = time.time()
        info = d.get("info_dict") or {}
        total = d.get("total_bytes") or d.get("total_bytes_estimate")
        parte = d.get("downloaded_bytes", 0) / total if total else None
        so_video, so_audio = info.get("acodec") == "none", info.get("vcodec") == "none"
        # Vídeo e áudio separados: 0 a 88% e 88 a 98%. Arquivo único: 0 a 98%.
        if so_video:
            self.teve_video, ini, tam = True, 0, 88
        else:
            ini, tam = (88, 10) if self.teve_video else (0, 98)
        self.enviar(ini + tam * parte if parte is not None else None,
                    "Baixando o vídeo" if so_video else "Baixando o áudio" if so_audio else "Baixando",
                    baixado=d.get("downloaded_bytes"), total=total,
                    velocidade=d.get("speed"), restante=d.get("eta"))

    def convertendo(self, d):
        if d["status"] != "started":
            return
        nomes = {"Merger": "Juntando vídeo e áudio", "ExtractAudio": "Convertendo o áudio",
                 "VideoConvertor": "Convertendo o vídeo", "VideoRemuxer": "Ajustando o formato",
                 "EmbedSubtitle": "Colocando a legenda", "EmbedThumbnail": "Colocando a capa"}
        etapa = nomes.get(d.get("postprocessor"))
        if etapa:
            self.enviar(None if self.duracoes else 98, etapa, convertendo=True)


def baixar(pedido):
    import yt_dlp

    os.makedirs(pedido["temp"], exist_ok=True)
    arq = os.path.join(pedido["temp"], "progresso.txt")
    registro = Registro()
    prog = Progresso(pedido.get("trechos") or [], arq)
    o = montar_opcoes(pedido, registro, arq)
    o["progress_hooks"], o["postprocessor_hooks"] = [prog.baixando], [prog.convertendo]
    emitir("progresso", pct=0, etapa="Preparando")
    try:
        with yt_dlp.YoutubeDL(o) as ydl:
            info = ydl.extract_info(pedido["url"], download=True)
    finally:
        prog.fim = True
    if info and info.get("entries"):
        info = next((e for e in info["entries"] if e), None)
    feitos = [d["filepath"] for d in (info or {}).get("requested_downloads") or []
              if d.get("filepath") and os.path.exists(d["filepath"])]
    esperados = max(1, len(pedido.get("trechos") or []))
    if len(feitos) < esperados:
        raise RuntimeError(registro.erros[-1] if registro.erros else "O arquivo final não foi criado.")
    emitir("pronto", arquivos=feitos, tamanho=sum(os.path.getsize(f) for f in feitos))


def versao(pedido):
    import yt_dlp
    from yt_dlp.version import __version__

    with yt_dlp.YoutubeDL({"quiet": True}):
        emitir("versao", versao=__version__)


def morrer(*_):
    os.killpg(0, signal.SIGKILL)  # leva junto o ffmpeg


def principal():
    global SAIDA
    if os.getpgrp() != os.getpid():
        os.setpgrp()
    signal.signal(signal.SIGTERM, morrer)
    # Reserva a saída padrão só para os eventos; o resto vai para a saída de erros.
    SAIDA = os.fdopen(os.dup(1), "w", encoding="utf-8")
    os.dup2(2, 1)
    pedido = json.loads(sys.stdin.buffer.readline())
    try:
        {"analisar": analisar, "baixar": baixar, "versao": versao}[pedido["acao"]](pedido)
    except Exception as e:
        msg = re.sub(r"\x1b\[[0-9;]*m", "", str(e))
        emitir("erro", erro=traduzir(msg), detalhe=msg)


if __name__ == "__main__":
    principal()
