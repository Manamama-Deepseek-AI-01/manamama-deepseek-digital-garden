#!/data/data/com.termux/files/usr/bin/bash
# Build DaFitRemap.apk — an LSPosed module for com.crrepa.band.dafit.
#
# Requires (Termux): openjdk, dx, aapt2, apksigner, zipalign
#   pkg install openjdk-21 dx aapt apksigner zipalign
#
# android.jar for javac: $PREFIX/share/java/android.jar      (has .class files)
# android.jar for aapt2: $PREFIX/share/aapt/android.jar      (has resources.arsc)
#
# The Xposed API stubs in src/de/ are compiled to a SEPARATE directory and are
# deliberately NOT dexed into the APK: LSPosed refuses modules that ship the API
# classes, and supplies the real (relocated) ones at load time.
#
# Package layout matters: XC_LoadPackage lives in de.robv.android.xposed.callbacks.
# Put it in ...xposed instead and the module loads but throws AbstractMethodError.

set -e
cd "$(dirname "$0")"

PREFIX=${PREFIX:-/data/data/com.termux/files/usr}
rm -rf out out_stubs classes.dex base.apk aligned.apk DaFitRemap.apk
mkdir -p out out_stubs

javac -source 8 -target 8 -nowarn -classpath "$PREFIX/share/java/android.jar" \
      -d out_stubs $(find src/de -name '*.java')
javac -source 8 -target 8 -nowarn -classpath "$PREFIX/share/java/android.jar:out_stubs" \
      -d out $(find src/ai -name '*.java')

dx --dex --min-sdk-version=19 --output=classes.dex out/
aapt2 link -o base.apk -I "$PREFIX/share/aapt/android.jar" \
      --manifest AndroidManifest.xml --min-sdk-version 19 --target-sdk-version 30
zip -q -j base.apk classes.dex
zip -q base.apk assets/xposed_init
zipalign -f 4 base.apk aligned.apk

[ -f debug.keystore ] || keytool -genkeypair -keystore debug.keystore -alias k \
      -keyalg RSA -keysize 2048 -validity 10000 -storepass android -keypass android \
      -dname "CN=DaFitRemap"

apksigner sign --ks debug.keystore --ks-pass pass:android --key-pass pass:android \
      --out DaFitRemap.apk aligned.apk

echo "built: $(ls -l DaFitRemap.apk | awk '{print $5}') bytes"
sudo pm install -r "$PWD/DaFitRemap.apk"

gcc -O2 -o dafitd dafitd.c
echo "built dafitd"
