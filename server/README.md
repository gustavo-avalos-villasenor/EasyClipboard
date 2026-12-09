# ClipboardSecretServer

Servidor de secretos de la suite EasyClipboard: guarda solo datos cifrados de extremo a extremo (fijados y lo último copiado) para la app de Windows (raíz del repo) y la app Android (`../android/`).

En producción en JJVM: `clipboard-secret-server.service`, escucha en `127.0.0.1:18767`, publicado por Tailscale Serve en `https://jjvm-1.taild0e693.ts.net:1445` (solo tailnet).

| Qué | Dónde (fuera del repo) |
|---|---|
| Base SQLite | `/var/lib/easyclipboard/store.sqlite3` (`CLIPBOARD_DB`) |
| Secretos del host: clave E2EE `clipboard.key`, token `claude-host.token` | `/etc/easyclipboard/` (700, archivos 600, solo root; `EASYCLIPBOARD_SECRETS`) |

No imprimir ni compartir tokens por chat. Pruebas: `python3 server/test_server.py`.

**Quién está conectado:** `journalctl -u clipboard-secret-server | grep eventos` muestra `eventos: conectado <dispositivo>` y `desconectado <dispositivo>` (solo el nombre del token). Dispositivos dados de alta: `claude-host` (comando `clipboard` de este host), `pixel` y `windows-1` (PC).

Historia: hasta el 2026-12-09 vivió sin git en `/home/SecretServer/clipboard-secret-server/` (datos en `data/`, secretos en `secrets/`). Respaldo de la migración: `/var/backups/easyclipboard-migracion-20261209.tar.gz`.

## Instalación en el host

Ejecutar como root en una terminal del host, después de comprobar que no hay una configuración Serve en el puerto 1445:

```bash
cd /home/EasyClipboard/server
install -d -m 700 /var/lib/easyclipboard /etc/easyclipboard
tailscale serve status
ss -ltn | grep -E ':1445([[:space:]]|$)' || true
install -m 644 clipboard-secret-server.service /etc/systemd/system/clipboard-secret-server.service
ln -sf /home/EasyClipboard/server/clipboard /usr/local/bin/clipboard
systemctl daemon-reload
systemctl enable --now clipboard-secret-server
systemctl is-active clipboard-secret-server
curl -fsS http://127.0.0.1:18767/health
tailscale serve --bg --https=1445 http://127.0.0.1:18767
tailscale serve status
```

No ejecutar `tailscale serve reset`: afectaría a otros servicios. No reemplazar una configuración ya existente en 1445 sin verificarla. Probar el endpoint `/health`, autenticación, SSE y carga de 5 MiB a través de Tailscale Serve desde un cliente en la tailnet antes de producción. Los tests locales usan un socket simulado, no prueban la red o el proxy.

## Tokens

Usar `CLIPBOARD_DB=/var/lib/easyclipboard/store.sqlite3 /home/EasyClipboard/server/clipboard-secret-server token create --name <nombre>` en un terminal privado; imprime el token una sola vez. `token list` y `token revoke <nombre>`. La base almacena solo SHA-256. Transferir el token por canal seguro, sin imprimirlo en conversaciones ni logs, y borrar el archivo cuando haya sido entregado. Revocar se aplica a nuevas solicitudes inmediatamente y a SSE en el siguiente evento o latido (máximo unos 25 s si no hay eventos).

## Persistencia

Se guardan el estado actual y diez revisiones anteriores. Para copias coherentes de SQLite, usar la API online backup de SQLite; también respaldar de forma segura las credenciales de dispositivos y la clave E2EE, esta última fuera del servidor. Restaurar y probar en una instancia aislada. No se ha configurado respaldo externo.

## Lo último copiado (2026-11-24)

Además del blob de fijados, hay un segundo hueco `/v1/clipboard/live` (tabla `live`, una sola fila, sin historial): `GET` con `ETag`/`304`, `PUT` sin precondición (gana el último; `If-Match` opcional). Cada `PUT` emite `event: live` en `/v1/clipboard/events`; el cliente Windows antiguo lo ignora. Lo usan la app Android (`android/`) y EasyClipboard para Windows desde el commit «Compartir lo último copiado…».

Tokens: `pixel` (móvil, ya configurado; el archivo con el token se borró el 25-nov).

## Comando `clipboard` (acceso desde el host, 2026-11-25)

`/usr/local/bin/clipboard` → `/home/EasyClipboard/server/clipboard`. Requiere root.

```bash
clipboard leer               # stdout: lo último copiado en el PC o el móvil; stderr: origen, hora y longitud
clipboard copiar "texto"     # lo pone en el portapapeles del PC y del móvil (sin argumento: lee stdin)
clipboard estado             # origen y hora, sin mostrar el contenido
```

- Token `claude-host` (`/etc/easyclipboard/claude-host.token`) y clave E2EE en `/etc/easyclipboard/clipboard.key` (solo root, 600). Con la clave en el host, **root puede descifrar los fijados** además de lo último copiado; el usuario lo aceptó el 25-nov. Para volver al modelo sin clave en el servidor: `shred -u /etc/easyclipboard/clipboard.key` y `token revoke claude-host`.
- El comando solo usa `/v1/clipboard/live`. A propósito no expone los fijados, porque contienen contraseñas.
- Lo que se copia aparece en el PC como «Copiado desde claude-host» y en el móvil igual en la notificación. Cada equipo lo mete en su historial normal (Gboard en el móvil).
- No usar sin que el usuario lo pida: `copiar` sobrescribe el portapapeles de sus equipos.

## Imágenes en lo último copiado (2026-11-26)

El servidor no cambió (guarda un blob opaco de hasta 5 MiB). El documento cifrado de `/v1/clipboard/live` admite `"kind": "image"` con `"png": <Base64>` (PNG de hasta 2 MB, mismo formato que los fijados de imagen) en lugar de `"text"`.

- `clipboard leer` con una imagen la guarda en `/var/tmp/clipboard/<fecha>-<id>.png` (directorio 700, archivo 600) e imprime la ruta. `clipboard copiar --imagen archivo.png` la envía. `clipboard estado` indica tipo, tamaño y resolución.
- Android 1.2 (`android/`) y EasyClipboard para Windows (sin compilar todavía en el PC) también la manejan.
