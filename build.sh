#!/bin/bash
# Build cctv.apk with only a JDK (11 or newer) and the Android SDK command-line tools.
# To sign with your own key, set CCTV_KEYSTORE, CCTV_KEY_ALIAS and CCTV_KEYSTORE_PASS. Otherwise a test key is made.
set -euo pipefail
cd "$(dirname "$0")"
SDK=${ANDROID_HOME:-$HOME/Android/Sdk}
BT=$(ls -d "$SDK"/build-tools/*/ 2>/dev/null | sort -V | tail -1)
JAR=$(ls "$SDK"/platforms/android-[0-9]*/android.jar 2>/dev/null | sort -V | tail -1)
[ -n "$BT" ] && [ -n "$JAR" ] || { echo "Android SDK build-tools or platform not found in $SDK. Set ANDROID_HOME."; exit 1; }
rm -rf build; mkdir -p build/classes
"$BT/aapt2" link -o build/base.apk -I "$JAR" --manifest AndroidManifest.xml
javac -Xlint:-options -nowarn --release 11 -cp "$JAR" -d build/classes src/local/cctv/*.java
"$BT/d8" --min-api 28 --lib "$JAR" --output build $(find build/classes -name '*.class')
(cd build && zip -q base.apk classes.dex)
"$BT/zipalign" -f 4 build/base.apk build/aligned.apk
KEY=${CCTV_KEYSTORE:-test.jks}; export CCTV_KEYSTORE_PASS=${CCTV_KEYSTORE_PASS:-android}
[ -f "$KEY" ] || keytool -genkeypair -keystore "$KEY" -storepass:env CCTV_KEYSTORE_PASS -alias "${CCTV_KEY_ALIAS:-cctv}" \
  -keyalg RSA -keysize 2048 -validity 10000 -dname CN=cctv 2>/dev/null
"$BT/apksigner" sign --ks "$KEY" --ks-key-alias "${CCTV_KEY_ALIAS:-cctv}" --ks-pass env:CCTV_KEYSTORE_PASS --out cctv.apk build/aligned.apk
"$BT/apksigner" verify cctv.apk && ls -l cctv.apk
