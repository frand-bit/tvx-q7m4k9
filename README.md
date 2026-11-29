# Canales AR 📺🇦🇷

App para **Android TV / Google TV / Fire TV** (también funciona en celulares) para ver
canales argentinos de TV abierta, públicos y provinciales que emiten gratis por internet (HLS / m3u8).

## Cómo funciona

1. **`scripts/actualizar_canales.py`** baja la lista argentina de
   [iptv-org/iptv](https://github.com/iptv-org/iptv) (la lista pública más mantenida de GitHub),
   descarta canales de cable/pago y retransmisiones desde IPs sueltas, y **prueba cada stream**
   (que la playlist responda y que el primer segmento de video se pueda bajar).
2. El workflow **Verificar canales** corre todos los días y guarda solo los que funcionan en
   [`playlist/canales.m3u`](playlist/canales.m3u), con el detalle en [`playlist/reporte.md`](playlist/reporte.md).
3. La app baja esa lista al abrir (si no hay internet usa la última guardada o la que viene incluida).
   Si un canal tiene varias señales y una falla, salta sola a la siguiente.

## Instalar en la TV

1. Descargá `CanalesAR.apk` desde **Releases** (lo genera el workflow *Compilar APK*).
2. En la TV: instalá **Downloader** (de AFTVnews) desde la tienda, activá
   *Ajustes → Seguridad → Fuentes desconocidas* para Downloader, y poné el link del APK.
   Otra opción: pasalo por pendrive y abrilo con un explorador de archivos.

> Para que la app baje la lista actualizada, el repositorio tiene que ser **público**
> (si es privado usa la lista que viene dentro del APK).

## Pantalla y controles

Lista de canales a la izquierda (con categorías arriba) y **vista previa en vivo** a la derecha:
al pasar por un canal se empieza a ver solo.

| Botón | En la lista | En pantalla completa |
|---|---|---|
| ▲ / ▼ | Mover por la lista | Zapping (canal siguiente / anterior) |
| CH+ / CH- | Zapping | Zapping |
| OK | Pantalla completa (o abrir YouTube) | Mostrar el nombre del canal |
| Mantener OK | Agregar / quitar de ★ Favoritos | — |
| ► | Probar otra señal del mismo canal | Probar otra señal |
| Atrás | Salir | Volver a la lista |

Categorías: ★ Favoritos · Todos · YouTube · Aire · Noticias · Provinciales · Música.
La app recuerda la última categoría y el último canal visto.

## Usar la lista sin la app

`playlist/canales.m3u` sirve en cualquier reproductor IPTV (VLC, Kodi, TiviMate, Smart IPTV…):
`https://raw.githubusercontent.com/frand-bit/prueba/HEAD/playlist/canales.m3u`
