#!/usr/bin/env python3
"""Descarga la lista de canales argentinos de iptv-org, filtra y prueba cada stream.

Genera:
  playlist/canales.m3u   -> solo los streams que respondieron OK
  playlist/reporte.md    -> detalle de que funciono y que no

Uso:  python3 scripts/actualizar_canales.py            (descarga + prueba)
      python3 scripts/actualizar_canales.py --sin-probar (solo descarga + filtra)
"""
import concurrent.futures as cf
import datetime as dt
import ipaddress
import os
import re
import sys
import urllib.parse
import urllib.request

FUENTES = [
    # iptv-org: la lista publica mas mantenida de GitHub (solo streams de acceso libre).
    "https://raw.githubusercontent.com/iptv-org/iptv/master/streams/ar.m3u",
    # Free-TV/IPTV: lista curada que solo acepta canales gratuitos y oficiales.
    "https://raw.githubusercontent.com/Free-TV/IPTV/master/playlists/playlist_argentina.m3u8",
    # La Lindilla (frantdse): lista comunitaria argentina; se filtra igual que las demas.
    "https://raw.githubusercontent.com/frantdse/Lista-M3U-Vitile-Argentina-/main/lista.m3u",
]

# Canales de cable / pago: se excluyen para quedarnos con TV abierta,
# publica, provincial y canales que emiten gratis por internet.
PAGO = re.compile(
    r"disney|espn|fox ?sports|tnt|sony|space|film ?& ?arts|europa europa|el gourmet|"
    r"tyc|warner|hbo|cartoon|discovery|nat ?geo|history|a&e|cinecanal|star |universal|"
    r"paramount|amc|dsports|directv|allegro|tlc|animal planet|nickelodeon|max\b",
    re.I,
)

UA_DEF = "Mozilla/5.0 (Linux; Android 12; Android TV) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Safari/537.36"
RAIZ = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SALIDA = os.path.join(RAIZ, "playlist")


def parsear(texto):
    entradas, cur, extra = [], None, []
    for linea in texto.splitlines():
        linea = linea.strip()
        if linea.startswith("#EXTINF"):
            cur = {"extinf": linea, "nombre": linea.split(",", 1)[-1].strip(), "ua": None, "ref": None}
            extra = []
        elif cur and linea.startswith("#EXTVLCOPT:"):
            extra.append(linea)
            k, _, v = linea[len("#EXTVLCOPT:"):].partition("=")
            if k == "http-user-agent":
                cur["ua"] = v
            elif k == "http-referrer":
                cur["ref"] = v
        elif cur and linea and not linea.startswith("#"):
            cur["url"], cur["extra"] = linea, extra
            entradas.append(cur)
            cur = None
    return entradas


def es_proxy(url):
    """Proxies de terceros (Cloudflare Workers) que reenvian senales ajenas."""
    return (urllib.parse.urlparse(url).hostname or "").endswith(".workers.dev")


def es_ip(url):
    host = urllib.parse.urlparse(url).hostname or ""
    try:
        ipaddress.ip_address(host)
        return True
    except ValueError:
        return False


def bajar(url, e, limite=200_000):
    h = {"User-Agent": e["ua"] or UA_DEF}
    if e["ref"]:
        h["Referer"] = e["ref"]
    with urllib.request.urlopen(urllib.request.Request(url, headers=h), timeout=15) as r:
        return r.geturl(), r.read(limite).decode("utf-8", "ignore")


def probar(e):
    """OK si la playlist HLS (y su primera variante) tiene segmentos reales."""
    try:
        final, cuerpo = bajar(e["url"], e)
        if "#EXTM3U" not in cuerpo:
            return e, False, "no es HLS"
        for _ in range(3):  # master -> variante -> ...
            lineas = [l.strip() for l in cuerpo.splitlines()]
            uris = [l for l in lineas if l and not l.startswith("#")]
            if not uris:
                return e, False, "playlist vacia"
            if any(l.startswith("#EXTINF") for l in lineas):
                bajar(urllib.parse.urljoin(final, uris[0]), e, limite=2048)  # el segmento responde
                return e, True, "OK"
            final, cuerpo = bajar(urllib.parse.urljoin(final, uris[0]), e)
        return e, False, "sin segmentos"
    except Exception as ex:  # noqa: BLE001
        return e, False, str(ex)[:80]


def main():
    sin_probar = "--sin-probar" in sys.argv
    entradas, vistos = [], set()
    for f in FUENTES:
        with urllib.request.urlopen(f, timeout=30) as r:
            for e in parsear(r.read().decode("utf-8", "ignore")):
                if e["url"] not in vistos:
                    vistos.add(e["url"])
                    entradas.append(e)

    # Los links de YouTube los maneja scripts/youtube_en_vivo.py
    entradas = [e for e in entradas if "youtube.com" not in e["url"]]
    for e in entradas:  # Free-TV marca con simbolos (Ⓨ Ⓖ) que no queremos en el nombre
        e["nombre"] = re.sub(r"\s*[\u24b6-\u24e9]", "", e["nombre"]).strip()
        e["extinf"] = e["extinf"].rsplit(",", 1)[0] + "," + e["nombre"]
    excluidas = [e for e in entradas if es_ip(e["url"]) or es_proxy(e["url"]) or PAGO.search(e["nombre"])]
    candidatas = [e for e in entradas if e not in excluidas]

    if sin_probar:
        resultados = [(e, True, "sin probar") for e in candidatas]
    else:
        with cf.ThreadPoolExecutor(32) as ex:
            resultados = list(ex.map(probar, candidatas))

    ok = sorted([r for r in resultados if r[1]], key=lambda r: r[0]["nombre"].lower())
    mal = sorted([r for r in resultados if not r[1]], key=lambda r: r[0]["nombre"].lower())
    os.makedirs(SALIDA, exist_ok=True)
    with open(os.path.join(SALIDA, "canales.m3u"), "w", encoding="utf-8") as fh:
        fh.write("#EXTM3U\n")
        for e, _, _ in ok:
            fh.write(e["extinf"] + "\n")
            for x in e["extra"]:
                fh.write(x + "\n")
            fh.write(e["url"] + "\n")

    ahora = dt.datetime.now(dt.timezone.utc).strftime("%Y-%m-%d %H:%M UTC")
    with open(os.path.join(SALIDA, "reporte.md"), "w", encoding="utf-8") as fh:
        fh.write(f"# Reporte de canales ({ahora})\n\n")
        fh.write(f"- Streams en las fuentes: {len(entradas)}\n")
        fh.write(f"- Excluidos (cable/pago, retransmisiones desde IP o proxies): {len(excluidas)}\n")
        fh.write(f"- **Funcionando: {len(ok)}**\n- Caidos: {len(mal)}\n\n")
        fh.write("## Funcionando\n\n| Canal | URL |\n|---|---|\n")
        for e, _, _ in ok:
            fh.write(f"| {e['nombre']} | `{e['url']}` |\n")
        fh.write("\n## Caidos\n\n| Canal | Motivo |\n|---|---|\n")
        for e, _, motivo in mal:
            fh.write(f"| {e['nombre']} | {motivo.replace('|', '/')} |\n")
    print(f"{len(entradas)} streams, {len(excluidas)} excluidos, {len(ok)} OK, {len(mal)} caidos")


if __name__ == "__main__":
    main()
