#!/data/data/com.termux/files/usr/bin/bash
# Build DaFitRemap.apk — a minimal LSPosed module, no SDK, no Gradle.
#
# Termux packages needed:
#   pkg install openjdk-21 dx aapt apksigner zipalign
#
# Two android.jars are used, and they are NOT interchangeable:
#   $PREFIX/share/java/android.jar   has .class files  -> for javac
#   $PREFIX/share/aapt/android.jar   has resources.arsc -> for aapt2
#
# Usage:  ./build.sh [--no-install]
# Env:    PREFIX (default /data/data/com.termux/files/usr)

set -e
cd "$(dirname "$0")"

PREFIX=${PREFIX:-/data/data/com.termux/files/usr}
JAR_CLASSES=$PREFIX/share/java/android.jar
JAR_RES=$PREFIX/share/aapt/android.jar

rm -rf out out_stubs classes.dex base.apk aligned.apk DaFitRemap.apk
mkdir -p out out_stubs

# The Xposed API stubs are compiled SEPARATELY and never dexed: LSPosed refuses
# any module whose APK contains de/robv/android/xposed/* ("The Xposed API
# classes are compiled into the module's APK") because it injects its own
# relocated copy at load time.
javac -source 8 -target 8 -nowarn -classpath "$JAR_CLASSES" \
      -d out_stubs $(find src/de -name '*.java')

javac -source 8 -target 8 -nowarn -classpath "$JAR_CLASSES:out_stubs" \
      -d out $(find src/ai -name '*.java')

dx --dex --min-sdk-version=19 --output=classes.dex out/

aapt2 link -o base.apk -I "$JAR_RES" \
      --manifest AndroidManifest.xml --min-sdk-version 19 --target-sdk-version 30

zip -q -j base.apk classes.dex
zip -q base.apk assets/xposed_init
zipalign -f 4 base.apk aligned.apk

# The signing key is generated once in this directory and then MUST be kept:
# every later update has to carry the same certificate or the install fails.
if [ ! -f debug.keystore ]; then
  keytool -genkeypair -keystore debug.keystore -alias k \
          -keyalg RSA -keysize 2048 -validity 10000 \
          -storepass android -keypass android -dname "CN=DaFitRemap"
fi

apksigner sign --ks debug.keystore --ks-pass pass:android --key-pass pass:android \
          --out DaFitRemap.apk aligned.apk

echo "built: $(ls -l DaFitRemap.apk | awk '{print $5}') bytes"

if [ "$1" != "--no-install" ]; then
  # installs as a normal user app; LSPosed picks it up from the module DB,
  # see ../../sprouts/lsposed_scope.sh
  pm install -r "$PWD/DaFitRemap.apk" || sudo pm install -r "$PWD/DaFitRemap.apk"
fi
