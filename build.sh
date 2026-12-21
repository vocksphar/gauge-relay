#!/bin/bash
# Checks the code, then builds Gauge-Relay.apk. Needs only the Android SDK and a JDK.
set -euo pipefail
cd "$(dirname "$0")"
SDK="$(cygpath -m "$LOCALAPPDATA")/Android/Sdk"; BT="$SDK/build-tools/35.0.0"; JAR="$SDK/platforms/android-35/android.jar"
export JAVA_HOME="$HOME/.jdks/temurin-21.0.12.1"; export PATH="$JAVA_HOME/bin:$PATH"
rm -rf build; mkdir -p build/{check,gen,classes,dex}
javac -d build/check src/relay/flashpro/{Hd,Log,Web}.java test/relay/flashpro/Check.java
java -cp build/check relay.flashpro.Check
"$BT/aapt2.exe" compile --dir res -o build/res.zip
"$BT/aapt2.exe" link -o build/app.apk -I "$JAR" --manifest AndroidManifest.xml -A assets --java build/gen build/res.zip
javac -nowarn -Xlint:-options -source 8 -target 8 -bootclasspath "$JAR;$BT/core-lambda-stubs.jar" -d build/classes src/relay/flashpro/*.java $(find build/gen -name '*.java')
java -cp "$BT/lib/d8.jar" com.android.tools.r8.D8 --release --min-api 21 --lib "$JAR" --output build/dex $(find build/classes -name '*.class')
(cd build/dex && jar uf ../app.apk classes.dex)
"$BT/zipalign.exe" -f 4 build/app.apk build/aligned.apk
# Keep signing.jks: an update only installs over the old app if it is signed with the same key.
[ -f signing.jks ] || keytool -genkeypair -keystore signing.jks -storepass flashpro -keypass flashpro -alias relay -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=FlashPro Relay" 2>/dev/null
java -jar "$BT/lib/apksigner.jar" sign --ks signing.jks --ks-pass pass:flashpro --out Gauge-Relay.apk build/aligned.apk
java -jar "$BT/lib/apksigner.jar" verify --min-sdk-version 21 Gauge-Relay.apk && ls -la Gauge-Relay.apk
