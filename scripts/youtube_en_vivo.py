#!/usr/bin/env python3
"""Verifica los canales oficiales de YouTube de la TV argentina y si estan en vivo.

Genera playlist/youtube.json, que la app usa para la seccion "YouTube en vivo".
Para cada canal se prueban varios @handle posibles y se queda con el primero que existe.
"""
import base64
import json
import os
import re
import urllib.error
import urllib.parse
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
    video = video_por_entity_key(html)
    for patron in ([] if video else PATRONES):
        m = re.search(patron, html)
        if m:
            video = m.group(1)
            break
    en_vivo = bool(video) and ('"isLiveNow":true' in html or '"isLive":true' in html)
    if video and not en_vivo:
        en_vivo = False
    if os.environ.get("YT_DEBUG"):
        print(f"   -> video={video} en_vivo={en_vivo}")
    return en_vivo, video


def video_por_entity_key(html):
    """En la pagina /live el contador de "personas mirando ahora" trae el ID del video
    codificado en base64 dentro de entityKey (bytes 2..13)."""
    m = re.search(r'"videoViewCountRenderer":\{.{0,800}?"isLive":true.{0,300}?"entityKey":"([A-Za-z0-9_\-+/=%]+)"', html, re.S)
    if not m:
        return None
    try:
        clave = urllib.parse.unquote(m.group(1))
        datos = base64.urlsafe_b64decode(clave.replace("+", "-").replace("/", "_") + "=" * (-len(clave) % 4))
        vid = datos[2:13].decode("ascii")
        return vid if re.fullmatch(r"[\w-]{11}", vid) else None
    except Exception:  # noqa: BLE001
        return None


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
        h, en_vivo, video = encontrado
        salida.append({"nombre": nombre, "handle": h, "en_vivo": en_vivo, "video": video})
        filas.append(f"| {nombre} | @{h} | {'EN VIVO' if en_vivo else 'existe, sin vivo ahora'} |")

    os.makedirs(os.path.join(RAIZ, "playlist"), exist_ok=True)
    with open(os.path.join(RAIZ, "playlist", "youtube.json"), "w", encoding="utf-8") as fh:
        json.dump(salida, fh, ensure_ascii=False, indent=1)
    with open(os.path.join(RAIZ, "playlist", "reporte.md"), "a", encoding="utf-8") as fh:
        fh.write("\n## YouTube en vivo\n\n| Canal | Handle | Estado |\n|---|---|---|\n")
        fh.write("\n".join(filas) + "\n")
    print("\n".join(filas))


if __name__ == "__main__":
    main()
