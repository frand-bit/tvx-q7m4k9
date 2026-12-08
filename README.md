# Canales AR 📺🇦🇷

App para **Android TV / Google TV / Fire TV** (también funciona en celulares) para ver
canales de TV argentinos (nacionales, de noticias y provinciales) que emiten gratis por internet (HLS / m3u8).
Todo se reproduce dentro de la app; no hay links a YouTube.

## Cómo funciona

1. **`scripts/actualizar_canales.py`** junta 16 listas: una propia con señales de servidores oficiales
   ([`scripts/fuentes_oficiales.m3u`](scripts/fuentes_oficiales.m3u)),
   [iptv-org](https://github.com/iptv-org/iptv), [Free-TV](https://github.com/Free-TV/IPTV),
   La Lindilla y otros repos argentinos de IPTV.
2. Filtra y deja solo TV argentina que el propio canal publica gratis. Descarta cable/pago,
   reemisiones desde IPs sueltas, paneles de IPTV (usuario/clave en la URL), links con token,
   proxies, radios/música y canales extranjeros. Los canales grandes (Telefe, TN, TV Pública…)
   solo se aceptan desde sus servidores oficiales.
3. **Prueba cada stream** (que la playlist responda y que el primer segmento de video se pueda bajar).
4. El workflow **Verificar canales** corre todos los días y guarda solo los que funcionan en
   [`playlist/canales.m3u`](playlist/canales.m3u), con el detalle en [`playlist/reporte.md`](playlist/reporte.md).
5. La app baja esa lista al abrir (si no hay internet usa la última guardada o la que viene incluida).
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
| OK | Pantalla completa | Mostrar el nombre del canal |
| Mantener OK | Agregar / quitar de ★ Favoritos | — |
| ► | Probar otra señal del mismo canal | Probar otra señal |
| ◄ | — | Calidad: máxima ↔ automática |
| Atrás | Salir | Volver a la lista |

Al abrir la app pide el PIN (1234); se puede escribir con las flechas y OK o con los números del control.

Categorías: ★ Favoritos · Todos · Aire · Noticias · Mis canales · ⚙ Admin.

**Modo admin:** en la pestaña ⚙ Admin, con la contraseña 321, se pueden agregar canales (nombre + link + categoría), borrar canales y restaurar los borrados. Los canales agregados a mano quedan en esa tele. Para que los mismos canales aparezcan en todas las teles, en "Lista compartida" se pone el mismo link a un archivo .m3u (por ejemplo un Gist de GitHub) en cada tele: al editar ese archivo, todas se actualizan la próxima vez que se abre la app.

La lista tiene solo los canales principales de aire y de noticias. Para cada canal la primera señal es la que respondió más rápido en la verificación, y si una señal tarda más de 9 segundos la app pasa sola a la siguiente. Las señales oficiales que no responden fuera de Argentina (la verificación corre en EE.UU.) se incluyen igual y la app pasa a otra si no anda.
La app recuerda la última categoría y el último canal visto.

## Usar la lista sin la app

`playlist/canales.m3u` sirve en cualquier reproductor IPTV (VLC, Kodi, TiviMate, Smart IPTV…):
`https://raw.githubusercontent.com/frand-bit/prueba/HEAD/playlist/canales.m3u`

## Teles conectadas entre sí

La primera vez que se abre, la app pide un nombre para el dispositivo (ej. "Living", "Pieza"). Si las teles están conectadas al mismo servidor:

- Los canales que el admin agrega o borra en una tele aparecen o desaparecen en todas (se sincroniza cada 20 segundos).
- En **⚙ Admin → 📺 Dispositivos** se ven todas las teles: si están en línea, qué canal están mirando, y se pueden **bloquear**, **desbloquear**, **renombrar** o **quitar** (vuelve a pedir el nombre).

### Crear el servidor (gratis, una sola vez)

1. Entrar a https://console.firebase.google.com con una cuenta de Google → **Crear proyecto** (sin Analytics).
2. En el menú **Compilación → Realtime Database → Crear base de datos** → elegir ubicación → **Modo bloqueado**.
3. En la pestaña **Reglas**, pegar el contenido de [`firebase-reglas.json`](firebase-reglas.json), reemplazando `PEGAR-ACA-EL-VALOR-DE-RAIZ_TELES` por la carpeta secreta, y **Publicar**.
4. Copiar el link de la base que aparece arriba (ej. `https://mi-proyecto-default-rtdb.firebaseio.com`).
5. En GitHub, **Settings → Secrets and variables → Actions**, crear los secrets `SERVIDOR_TELES` (el link), `RAIZ_TELES` (la carpeta secreta) y `FIRMA_CLAVE` (contraseña de `app/firma.p12`). Así esos datos no quedan en el código.

## Actualizaciones

Cada APK lleva un número de versión. Al poner el PIN, la app consulta `version.json` del release y, si hay una más nueva, ofrece **Actualizar**: la baja y abre el instalador (un toque). También desde **⚙ Admin → ⬆ Buscar actualización**.
