#!/usr/bin/env python3
"""Junta listas de canales argentinos de GitHub, filtra y prueba cada stream.

Genera:
  playlist/canales.m3u   -> solo los streams que respondieron OK
  playlist/reporte.md    -> detalle de que funciono, que no y por que se excluyo

Uso:  python3 scripts/actualizar_canales.py            (descarga + prueba)
      python3 scripts/actualizar_canales.py --sin-probar (solo descarga + filtra)

Criterio: solo TV argentina (nacional, noticias, provincial) que el propio canal
publica gratis. Se excluyen canales de cable/pago, reemisiones desde IPs sueltas,
paneles de IPTV (usuario/clave en la URL), links con token, proxies de terceros,
radios/musica y canales extranjeros. Los canales grandes solo se aceptan desde
servidores oficiales conocidos.
"""
import concurrent.futures as cf
import datetime as dt
import ipaddress
import os
import re
import time
import sys
import urllib.parse
import urllib.request

RAIZ = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SALIDA = os.path.join(RAIZ, "playlist")
GH = "https://raw.githubusercontent.com/"

# (fuente, solo_argentinos): en listas mezcladas con otros paises solo se toman
# las entradas marcadas como argentinas (tvg-id .ar o grupo "Argentina").
FUENTES = [
    (os.path.join(RAIZ, "scripts", "fuentes_oficiales.m3u"), False),  # curada: CDNs oficiales
    (GH + "iptv-org/iptv/master/streams/ar.m3u", False),
    (GH + "Free-TV/IPTV/master/playlists/playlist_argentina.m3u8", False),
    (GH + "frantdse/Lista-M3U-Vitile-Argentina-/main/lista.m3u", False),
    (GH + "Lecofu/tv-abierta-argentina/main/README.m3u", False),
    (GH + "arboldefideos/IPTV_ARGENTINA/main/iptv_produccion.m3u8", False),
    (GH + "ale64734/IPTV-ARGENTINA/main/tvarg.m3u", False),
    (GH + "Thecorrentino/canales-argentina-10-03-2026/main/canales.m3u", False),
    (GH + "valentin71vc-rgb/iptv-argentina/main/" + urllib.parse.quote("Argentina_IPTV_Smarters_2026.m3u (1).m3u8"), False),
    (GH + "sebavmsl/ArgVM/main/tv123.m3u", False),
    (GH + "camammoli/iptv/master/canales.m3u", False),
    (GH + "okmaxx/Argentina-IPTV/main/playlist/argentina_completa.m3u", False),
    (GH + "PabloCarp33/LaMariList/main/LaMariList.m3u", False),
    (GH + "seryou777/IPTV-Argentina-Full/main/LISTA-FINAL-2027.m3u", True),
    (GH + "jorgebcn2023/Iptv-argentina-espana/main/playlist.m3u", True),
    (GH + "computacionfenix-sys/Fenix-iptv/main/Fenix-IPTV-Master.m3u", True),
]

PAGO = re.compile(
    r"disney|espn|fox ?sports|tnt|sony|space|film ?& ?arts|europa europa|el gourmet|"
    r"tyc|warner|hbo|cartoon|discovery|nat ?geo|history|historia|a&e|cinecanal|star ?channel|universal|"
    r"paramount|amc|dsports|directv|allegro|tlc|animal planet|nickelodeon|nick ?jr|\bmax\b|lifetime|"
    r"mtv|e!|axn|\bfx\b|tudn|win sports|crunchyroll|naruto|dragon ?ball|chavo|locomotion|magic kids|"
    r"volver|quiero|fifa|real madrid|red bull|love nature|tastemade|euronews|las estrellas|f[uú]tbol",
    re.I,
)
MUSICA = re.compile(
    r"radio|\bfm\b|music|m[uú]sica|\bmix\b|la 100|beats|cumbia|cadena ?103|kpop|power ?hd|rock|vorterix|"
    r"aspen|m[aá]xima|the cabbin|urban|folclore|folcloreando|chamame|garage",
    re.I,
)
EXTRANJ = re.compile(
    r"\b(dw|tve|rtve|televisi[oó]n espa[nñ]ola|cnn|telesur|ntn24|caracol|telemundo|univision|latina tv|"
    r"ctv internacional|ent channel|tremenda|atv|link tv|tele 6|internacional|france ?24|rt en espa[nñ]ol|"
    r"rt\b|telesur|hispan ?tv|viajar tv)\b",
    re.I,
)
# Canales grandes: solo desde servidores oficiales (las demas copias son reemisiones).
GRANDES = re.compile(
    r"telefe|el nueve|^canal 9$|c5n|^tn\b|todo noticias|ln\+|la naci[oó]n|cr[oó]nica|tv p[uú]blica|"
    r"televisi[oó]n p[uú]blica|^canal 7$|canal siete|^am[eé]rica|el trece|^canal 13$|^a24|canal 26|"
    r"encuentro|pakapaka|deportv|ip noticias|net tv|ciudad magazine|cine\.?ar|aunar|cont\.?ar",
    re.I,
)
OFICIAL = re.compile(
    r"(\.edge-access\.net|\.vodgc\.net|\.qaotic\.net|mdstrm\.com|\.dps\.live|\.telecentro\.net\.ar|"
    r"telefeviacom1\.akamaized\.net|d1nmqgphjn0y4\.cloudfront\.net|5fb24b460df87\.streamlock\.net|538d0bde28ccf\.streamlock\.net|"
    r"\.clarotelevision\.com\.ar|\.clarotv\.com\.ar|^telefe\.com|\.cespi\.unlp\.edu\.ar)$"
)
# Paneles de IPTV pirata (Xtream Codes y similares): /live/usuario/clave/123.ts, get.php, etc.
PANEL = re.compile(r"/live/[^/]+/[^/]+/\d+(\.ts|\.m3u8)?$|/(get|player_api|xmltv)\.php|[?&](username|password)=", re.I)
TOKEN = re.compile(r"[?&~](token|hdntl|hdnts|exp|expires|signature|sig|auth)=", re.I)
HOSTS_BLOQ = re.compile(
    r"(son1kids\.online|avefenixtv\.com|ftlly\.com|iptvperu\.tv|onnethn\.com|intersurtv\.cl|tlink\.cl|"
    r"libertadtv\.lat|anym3u8player\.com|radiosargentina\.com\.ar|iptvcat\.com|jmp2\.uk|tvzamora\.com|"
    r"bitred\.cl|kick\.com|twitch\.tv|youtube\.com|youtu\.be|ksdjugfsddeports\.com)$",
    re.I,
)
ARG_GRUPO = re.compile(r"argent|\barg\b|nacional|provincia|aire|abierta", re.I)

# Solo lo que sirve desde La Plata: nacionales, noticias, locales de La Plata/CABA
# y las repetidoras de Telefe del interior (pasan la programacion de Telefe).
GRUPOS = [
    ("Noticias", re.compile(r"^(tn|c5n|a24|canal 26|cr[oó]nica( tv)?|ln\+|ip noticias|\+perfil)$", re.I)),
    ("Aire", re.compile(r"^(telefe|el trece|am[eé]rica( tv)?|tv p[uú]blica|el nueve|net tv|telemax|tierram[ií]a( tv)?)$", re.I)),
    ("Deportes", re.compile(r"^(deportv)$", re.I)),
    ("Radios", re.compile(r"^(red 92|radio disney|radio mitre|la 100|los 40|aspen|metro|rock & pop|radio 10|mega)$", re.I)),
    ("Música", re.compile(r"^(music ?top|radio latina( tv)?)$", re.I)),
]
# Telefe Buenos Aires no tiene senal publica oficial: estas pasan la misma programacion nacional.
REPETIDORAS_TELEFE = [
    (r"^telefe tucum[aá]n", "Telefe (señal Tucumán)"),
    (r"^canal 9 tele ?vida", "Telefe (señal Mendoza)"),
]


def clasificar(nombre):
    """(grupo, nombre_final) o None si el canal no es de la zona."""
    base = re.sub(r"\s*[\(\[].*?[\)\]]", "", nombre).strip()
    for patron, final in REPETIDORAS_TELEFE:
        if re.search(patron, base, re.I):
            return "Aire", final
    for grupo, patron in GRUPOS:
        if patron.search(base):
            return grupo, nombre
    return None


UA_DEF = "Mozilla/5.0 (Linux; Android 12; Android TV) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Safari/537.36"


def parsear(texto):
    entradas, cur, extra = [], None, []
    for linea in texto.splitlines():
        linea = linea.strip()
        if linea.startswith("#EXTINF"):
            # el nombre va despues de la primera coma que no este dentro de un atributo key="..."
            sin_attrs = re.sub(r'[\w-]+="[^"]*"', "", linea)
            cur = {"extinf": linea, "nombre": sin_attrs.split(",", 1)[-1].strip(), "ua": None, "ref": None}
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


def limpiar_nombre(n):
    n = re.sub(r"\s*[Ⓐ-ⓩ]", "", n)                     # simbolos de Free-TV
    n = re.sub(r"^\(.*?\)\s*-\s*", "", n)                       # "(ONLINE) - "
    n = re.sub(r"^[A-Z]{2,4}\s*[|:]\s*|^ARGENTINA:\s*", "", n)  # "ARG| ", "ARGENTINA:"
    n = re.sub(r"\s*\|.*$", "", n)                              # " | AR", " | HD"
    n = re.sub(r"\s+\d{1,2}\.\d\b.*$", "", n)                   # numero TDA "24.2"
    n = re.sub(r"^\d{1,3}-", "", n)                             # "21-NET TV"
    n = re.sub(r"\s*\((opt|opcion|opci[oó]n)[^)]*\)", "", n, flags=re.I)  # "(Opcion 1)"
    n = re.sub(r"^(.*\d)\s+[23]$", r"\1", n)                   # "Canal 26 2" -> "Canal 26"
    n = re.sub(r"^(el trece)\s+2$", r"\1", n, flags=re.I)
    return re.sub(r"\s+", " ", n).strip()


def host(url):
    return (urllib.parse.urlparse(url).hostname or "").lower()


def es_ip(url):
    try:
        ipaddress.ip_address(host(url))
        return True
    except ValueError:
        return False


def es_proxy(url):
    """Proxies de terceros (Cloudflare Workers) que reenvian senales ajenas."""
    return host(url).endswith(".workers.dev")


def es_argentino(e):
    tid = re.search(r'tvg-id="([^"]*)"', e["extinf"])
    grupo = re.search(r'group-title="([^"]*)"', e["extinf"])
    return bool((tid and tid.group(1).lower().split("@")[0].endswith(".ar"))
                or (grupo and ARG_GRUPO.search(grupo.group(1))))


def motivo_exclusion(e):
    url, nombre, h = e["url"], e["nombre"], host(e["url"])
    if not url.lower().startswith("http"):
        return "no es http"
    if es_ip(url):
        return "IP suelta"
    if es_proxy(url) or HOSTS_BLOQ.search(h):
        return "proxy / reventa"
    if PANEL.search(url):
        return "panel IPTV"
    if TOKEN.search(url):
        return "token"
    if PAGO.search(nombre) and not (e.get("oficial") and e.get("grupo") == "Radios"):
        return "cable/pago"
    if EXTRANJ.search(nombre) and not e.get("oficial"):
        return "extranjero"
    if MUSICA.search(nombre) and not e.get("oficial"):
        return "radio/musica"
    if GRANDES.search(nombre) and not OFICIAL.search(h):
        return "canal grande fuera de servidor oficial"
    return None


def leer(fuente):
    if fuente.startswith("http"):
        with urllib.request.urlopen(fuente, timeout=30) as r:
            return r.read().decode("utf-8", "ignore")
    with open(fuente, encoding="utf-8") as fh:
        return fh.read()


def bajar(url, e, limite=200_000):
    h = {"User-Agent": e["ua"] or UA_DEF}
    if e["ref"]:
        h["Referer"] = e["ref"]
    with urllib.request.urlopen(urllib.request.Request(url, headers=h), timeout=15) as r:
        return r.geturl(), r.read(limite).decode("utf-8", "ignore")


def es_audio(e):
    h = {"User-Agent": e["ua"] or UA_DEF}
    try:
        with urllib.request.urlopen(urllib.request.Request(e["url"], headers=h), timeout=15) as r:
            if not (r.headers.get("Content-Type") or "").lower().startswith(("audio/", "application/ogg")):
                return False
            return len(r.read(16_384)) >= 4096  # que de verdad este mandando sonido, no solo la cabecera
    except Exception:  # noqa: BLE001
        return False


def probar(e):
    """OK si la playlist HLS (y su primera variante) tiene segmentos que responden."""
    t0 = time.monotonic()
    try:
        if es_audio(e):  # radio en vivo (Icecast/Shoutcast): alcanza con que mande audio
            e["demora"] = time.monotonic() - t0
            return e, True, "OK"
        final, cuerpo = bajar(e["url"], e)
        if "#EXTM3U" not in cuerpo:
            return e, False, "no es HLS: " + re.sub(r"\s+", " ", cuerpo[:60])
        # Resolucion mas alta que ofrece la señal (para poner primero la de mejor calidad)
        altos = [int(m) for m in re.findall(r"RESOLUTION=\d+x(\d+)", cuerpo)]
        e["alto"] = max(altos) if altos else 0
        for _ in range(3):  # master -> variante -> ...
            lineas = [l.strip() for l in cuerpo.splitlines()]
            uris = [l for l in lineas if l and not l.startswith("#")]
            if not uris:
                return e, False, "playlist vacia"
            if any(l.startswith("#EXTINF") for l in lineas):
                bajar(urllib.parse.urljoin(final, uris[0]), e, limite=2048)  # el segmento responde
                e["demora"] = time.monotonic() - t0
                return e, True, "OK"
            final, cuerpo = bajar(urllib.parse.urljoin(final, uris[0]), e)
        return e, False, "sin segmentos"
    except Exception as ex:  # noqa: BLE001
        return e, False, str(ex)[:80]


def main():
    sin_probar = "--sin-probar" in sys.argv
    entradas, vistos, errores = [], set(), []
    for fuente, solo_ar in FUENTES:
        try:
            texto = leer(fuente)
        except Exception as ex:  # noqa: BLE001  (una fuente caida no frena el resto)
            errores.append(f"{fuente}: {ex}")
            continue
        for e in parsear(texto):
            e["oficial"] = not fuente.startswith("http")  # scripts/fuentes_oficiales.m3u
            if solo_ar and not es_argentino(e):
                continue
            e["nombre"] = limpiar_nombre(e["nombre"]) or e["nombre"]
            attrs = " ".join(re.findall(r'(?:tvg-id|tvg-logo|group-title)="[^"]*"', e["extinf"]))
            e["extinf"] = f"#EXTINF:-1 {attrs},{e['nombre']}".replace("-1 ,", "-1,")
            clave = e["url"].split("?")[0].rstrip("/")
            if clave not in vistos:
                vistos.add(clave)
                entradas.append(e)

    for e in entradas:
        c = clasificar(e["nombre"])
        e["grupo"] = c[0] if c else None
        if c:
            e["nombre"] = c[1]
            attrs = re.sub(r'\s*group-title="[^"]*"', "", e["extinf"].rsplit(",", 1)[0])
            e["extinf"] = f'{attrs} group-title="{c[0]}",{c[1]}'

    excluidas = [(e, m) for e in entradas if (m := motivo_exclusion(e) or (None if e["grupo"] else "fuera de zona"))]
    ids_excluidas = {id(e) for e, _ in excluidas}
    candidatas = [e for e in entradas if id(e) not in ids_excluidas]

    if sin_probar:
        resultados = [(e, True, "sin probar") for e in candidatas]
    else:
        with cf.ThreadPoolExecutor(32) as ex:
            resultados = list(ex.map(probar, candidatas))

    # La verificacion corre en EE.UU.: una senal oficial que responde 403/451/timeout
    # suele estar limitada a Argentina, asi que se incluye igual (la app prueba otra si falla).
    def geo(r):
        return r[0].get("oficial") and not r[1] and re.search(r"403|451|timed out|Forbidden", r[2])
    resultados = [(e, True, "oficial, posible bloqueo fuera de Argentina") if geo((e, ok_, m)) else (e, ok_, m)
                  for e, ok_, m in resultados]
    # Por canal, primero la de mayor resolucion y entre iguales la que responde mas rapido (la app arranca por la primera).
    def preferencia_radio(e):
        """En radios va primero el MP3 (el formato que mejor aguanta el reproductor de Android), despues HLS."""
        if e.get("grupo") != "Radios":
            return 0
        u = e["url"].lower().split("?")[0]
        return 0 if u.endswith((".mp3", "/stream")) else 1 if ".m3u8" in u else 2

    ok = sorted([r for r in resultados if r[1]], key=lambda r: (re.sub(r"\s*[\(\[].*", "", r[0]["nombre"]).lower(),
                -r[0].get("alto", 0), preferencia_radio(r[0]), r[0].get("demora", 99)))
    mal = sorted([r for r in resultados if not r[1]], key=lambda r: r[0]["nombre"].lower())
    os.makedirs(SALIDA, exist_ok=True)
    with open(os.path.join(SALIDA, "canales.m3u"), "w", encoding="utf-8") as fh:
        fh.write("#EXTM3U\n")
        for e, _, _ in ok:
            fh.write(e["extinf"] + "\n")
            for x in e["extra"]:
                fh.write(x + "\n")
            fh.write(e["url"] + "\n")

    motivos = {}
    for _, m in excluidas:
        motivos[m] = motivos.get(m, 0) + 1
    ahora = dt.datetime.now(dt.timezone.utc).strftime("%Y-%m-%d %H:%M UTC")
    with open(os.path.join(SALIDA, "reporte.md"), "w", encoding="utf-8") as fh:
        fh.write(f"# Reporte de canales ({ahora})\n\n")
        fh.write(f"- Fuentes: {len(FUENTES)} ({len(errores)} con error)\n")
        fh.write(f"- Streams unicos: {len(entradas)}\n")
        fh.write(f"- Excluidos: {len(excluidas)} — " + ", ".join(f"{k}: {v}" for k, v in sorted(motivos.items())) + "\n")
        fh.write(f"- **Funcionando: {len(ok)}**\n- Caidos: {len(mal)}\n\n")
        fh.write("## Funcionando\n\n| Canal | Grupo | URL | Nota |\n|---|---|---|---|\n")
        for e, _, nota in ok:
            fh.write(f"| {e['nombre']} | {e['grupo']} | `{e['url']}` | {'' if nota == 'OK' else nota} |\n")
        fh.write("\n## Caidos\n\n| Canal | Motivo |\n|---|---|\n")
        for e, _, motivo in mal:
            fh.write(f"| {e['nombre']} | {motivo.replace('|', '/')} |\n")
        if errores:
            fh.write("\n## Fuentes con error\n\n" + "\n".join(f"- {x}" for x in errores) + "\n")
    print(f"{len(entradas)} streams, {len(excluidas)} excluidos {motivos}, {len(ok)} OK, {len(mal)} caidos, {len(errores)} fuentes con error")


if __name__ == "__main__":
    main()
