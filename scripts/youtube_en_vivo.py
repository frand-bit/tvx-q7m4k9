#!/usr/bin/env python3
"""Verifica los canales oficiales de YouTube de la TV argentina y si estan en vivo.

Genera playlist/youtube.json, que la app usa para la seccion "YouTube en vivo".
Para cada canal se prueban varios @handle posibles y se queda con el primero que existe.
"""
import json
import os
import re
import urllib.error
import urllib.request

CANALES = [
    ("Telefe", ["telefe"]),
    ("El Trece", ["eltrece", "eltrecetv"]),
    ("TN - Todo Noticias", ["todonoticias", "TN"]),
    ("C5N", ["c5n", "C5Ntv"]),
    ("LN+", ["LaNacionMas", "LNmas", "lanacion"]),
    ("A24", ["A24com", "a24"]),
    ("TV Pública", ["TVPublicaArgentina", "TelevisionPublica"]),
    ("El Nueve", ["ElNueveOficial", "elnueve", "CanalNueve"]),
    ("Canal 26", ["canal26", "Canal26noticias"]),
    ("Crónica TV", ["cronicatv", "CronicaTVOficial"]),
    ("América TV", ["americatv", "AmericaTVoficial"]),
    ("Argentina 12 / IP", ["IPNoticiasEnVivo", "IPnoticias"]),
    ("El Destape", ["eldestapetv"]),
    ("Encuentro", ["canalencuentro", "encuentro", "CanalEncuentroArg"]),
    ("Pakapaka", ["pakapaka", "CanalPakapaka"]),
    ("DeporTV", ["deportv", "DeporTVArgentina", "DeporTVoficial", "canaldeportv"]),
    ("Net TV", ["NetTVArgentina", "nettv", "NetTVar", "NETTVoficial"]),
]

UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Safari/537.36"
HDR = {"User-Agent": UA, "Accept-Language": "es-AR,es;q=0.9", "Cookie": "SOCS=CAI; CONSENT=YES+1"}
# Formas en que la pagina /live trae el ID del video en vivo (YouTube cambia el formato).
PATRONES = [
    r'<link rel="canonical" href="https://www\.youtube\.com/watch\?v=([\w-]{11})"',
    r'<meta property="og:url" content="https://www\.youtube\.com/watch\?v=([\w-]{11})"',
    r'"videoDetails":\{"videoId":"([\w-]{11})"',
    r'"currentVideoEndpoint":\{[^{]*?"watchEndpoint":\{"videoId":"([\w-]{11})"',
]
RAIZ = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))


def pagina(url):
    with urllib.request.urlopen(urllib.request.Request(url, headers=HDR), timeout=20) as r:
        return r.read().decode("utf-8", "ignore")


def revisar(handle):
    """None si el handle no existe; si existe, (en_vivo, video_id)."""
    try:
        html = pagina(f"https://www.youtube.com/@{handle}/live")
    except urllib.error.HTTPError as e:
        if e.code == 404:
            return None
        raise
    if os.environ.get("YT_DEBUG"):
        marcas = ["canonical", "watch?v=", "isLiveNow", "isLive\":true", "confirm you", "consent", "hqdefault_live", '"videoId"']
        print(f"DEBUG @{handle}: {len(html)} bytes", {m: html.count(m) for m in marcas})
        m = re.search(r'<link rel="canonical"[^>]*>', html)
        print("   canonical:", m.group(0) if m else None)
        i = html.find('"isLive":true')
        if i >= 0:
            print("   cerca de isLive:", html[max(0, i - 700):i + 100].replace("\n", " "))
    video = None
    for patron in PATRONES:
        m = re.search(patron, html)
        if m:
            video = m.group(1)
            break
    en_vivo = bool(video) and ('"isLiveNow":true' in html or '"isLive":true' in html)
    hls = probar_hls(video) if video else False
    if os.environ.get("YT_DEBUG"):
        print(f"   -> video={video} en_vivo={en_vivo} hls={hls}")
    return en_vivo, video, hls


def probar_hls(video):
    """La pagina del vivo trae una playlist HLS: la app la reproduce adentro (sin abrir YouTube)."""
    try:
        html = pagina(f"https://www.youtube.com/watch?v={video}")
        m = re.search(r'"hlsManifestUrl":"([^"]+)"', html)
        if not m:
            return False
        url = m.group(1).replace("\\u0026", "&").replace("\\/", "/")
        return "#EXTM3U" in pagina(url)[:2000]
    except Exception as ex:  # noqa: BLE001
        if os.environ.get("YT_DEBUG"):
            print("   hls error:", ex)
        return False


def main():
    salida, filas = [], []
    for nombre, handles in CANALES:
        encontrado = None
        for h in handles:
            try:
                r = revisar(h)
            except Exception as ex:  # noqa: BLE001
                filas.append(f"| {nombre} | @{h} | error: {str(ex)[:60]} |")
                continue
            if r is not None:
                encontrado = (h, *r)
                break
        if not encontrado:
            filas.append(f"| {nombre} | — | no se encontro el canal |")
            continue
        h, en_vivo, video, hls = encontrado
        salida.append({"nombre": nombre, "handle": h, "en_vivo": en_vivo, "video": video, "hls": hls})
        estado = "EN VIVO" if en_vivo else "existe, sin vivo ahora"
        filas.append(f"| {nombre} | @{h} | {estado}{' · HLS OK' if hls else ''} |")

    os.makedirs(os.path.join(RAIZ, "playlist"), exist_ok=True)
    with open(os.path.join(RAIZ, "playlist", "youtube.json"), "w", encoding="utf-8") as fh:
        json.dump(salida, fh, ensure_ascii=False, indent=1)
    with open(os.path.join(RAIZ, "playlist", "reporte.md"), "a", encoding="utf-8") as fh:
        fh.write("\n## YouTube en vivo\n\n| Canal | Handle | Estado |\n|---|---|---|\n")
        fh.write("\n".join(filas) + "\n")
    print("\n".join(filas))


if __name__ == "__main__":
    main()
