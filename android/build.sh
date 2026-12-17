#!/bin/sh
# Compila e instala EasyClipboard sin Gradle. Requiere: JDK, build-tools y platform de Android.
# Firma con la keystore de /home/GavalosAPK/keystores/easyclipboard.jks (o KEYSTORE=…); si se pierde,
# hay que desinstalar la app y reinstalarla.
set -e
SDK=${ANDROID_HOME:-/opt/android-sdk}
BT=$(ls -d $SDK/build-tools/* | sort -V | tail -1)
JAR=$(ls -d $SDK/platforms/android-*/android.jar | sort -V | tail -1)
# Dispositivo ADB (IP:puerto): variable SERIAL o, si no, el archivo local .serial (no se versiona).
SERIAL=${SERIAL:-$(cat "$(dirname "$0")/.serial" 2>/dev/null)}
[ -n "$SERIAL" ] || { echo "Falta el dispositivo: export SERIAL=IP:5555 o crea .serial"; exit 1; }
KS=${KEYSTORE:-/home/GavalosAPK/keystores/easyclipboard.jks}
cd "$(dirname "$0")"; rm -rf out; mkdir -p out/classes
javac --release 11 -cp "$JAR" -d out/classes $(find src -name '*.java')
"$BT/d8" --min-api 30 --lib "$JAR" --output out $(find out/classes -name '*.class')
"$BT/aapt2" compile --dir res -o out/res.zip
"$BT/aapt2" link -I "$JAR" --manifest AndroidManifest.xml -o out/unsigned.apk out/res.zip
(cd out && zip -q unsigned.apk classes.dex)
"$BT/zipalign" -f 4 out/unsigned.apk out/aligned.apk
[ -f "$KS" ] || keytool -genkeypair -keystore "$KS" -storepass easyclipboard \
  -keypass easyclipboard -alias key -keyalg RSA -keysize 2048 -validity 10000 -dname CN=easyclipboard
"$BT/apksigner" sign --ks "$KS" --ks-pass pass:easyclipboard --out out/easyclipboard.apk out/aligned.apk
[ "$1" = "--install" ] || { echo "APK: $PWD/out/easyclipboard.apk"; exit 0; }
adb -s "$SERIAL" install -r out/easyclipboard.apk
P=com.example.easyclipboard
adb -s "$SERIAL" shell pm grant $P android.permission.POST_NOTIFICATIONS || true
adb -s "$SERIAL" shell pm grant $P android.permission.READ_MEDIA_IMAGES || true  # capturas de pantalla → PC
adb -s "$SERIAL" shell dumpsys deviceidle whitelist +$P
adb -s "$SERIAL" shell cmd appops set $P RUN_ANY_IN_BACKGROUND allow || true
adb -s "$SERIAL" shell pkill -f easyclipboard-watcher || true  # que el vigilante use el APK nuevo
adb -s "$SERIAL" shell am stopservice -n $P/.SyncService >/dev/null 2>&1 || true  # que arranque ya con los permisos
adb -s "$SERIAL" shell am start -n $P/.MainActivity
SERIAL="$SERIAL" ./watcher.sh || true
echo "Instalado."
