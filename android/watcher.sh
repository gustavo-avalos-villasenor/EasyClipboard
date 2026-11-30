#!/bin/sh
# Arranca en el Pixel el vigilante del portapapeles (Watcher) si no está en marcha.
# Corre como usuario shell de ADB, que puede leer el portapapeles en segundo plano.
# Tras reiniciar el teléfono hace falta ADB (Wi-Fi) para volver a lanzarlo; lo hace easyclipboard-watcher.timer.
# Dispositivo ADB (IP:puerto): variable SERIAL o, si no, el archivo local .serial (no se versiona).
SERIAL=${SERIAL:-$(cat "$(dirname "$0")/.serial" 2>/dev/null)}
[ -n "$SERIAL" ] || { echo "Falta el dispositivo: export SERIAL=IP:5555 o crea .serial"; exit 1; }
A="adb -s $SERIAL"
[ "$($A get-state 2>/dev/null)" = device ] || { echo "Pixel sin ADB; nada que hacer"; exit 0; }
# Borrado automático del portapapeles de Android 13+ desactivado a petición del usuario (29-nov-2026).
# Google puede reactivarlo al sincronizar device_config; aquí se vuelve a apagar.
if [ "$($A shell device_config get clipboard auto_clear_enabled 2>/dev/null | tr -d '\r')" != false ]; then
    $A shell device_config put clipboard auto_clear_enabled false && echo "Borrado automático del portapapeles reactivado por el sistema; desactivado de nuevo"
fi
if $A shell pidof easyclipboard-watcher >/dev/null 2>&1; then exit 0; fi
APK=$($A shell pm path com.example.easyclipboard 2>/dev/null | tr -d '\r' | sed -n 's/^package://p' | head -1)
[ -n "$APK" ] || { echo "EasyClipboard no está instalada"; exit 0; }
$A shell "CLASSPATH=$APK setsid app_process /system/bin --nice-name=easyclipboard-watcher com.example.easyclipboard.Watcher </dev/null >/data/local/tmp/easyclipboard-watcher.log 2>&1 &"
sleep 2
if $A shell pidof easyclipboard-watcher >/dev/null 2>&1; then echo "Vigilante arrancado"; else echo "El vigilante no arrancó:"; $A shell cat /data/local/tmp/easyclipboard-watcher.log; exit 1; fi
