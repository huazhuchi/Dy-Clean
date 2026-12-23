#!/usr/bin/env bash
# 手动构建：javac(JDK17) -> d8 -> aapt2 -> jar -> zipalign -> apksigner
set -e
BASE="/c/Users/Zsc/WorkBuddy/2026-12-23-13-25-51"
SDK="$BASE/.android-build/sdk"; BT="$SDK/build-tools/34.0.0"
OUT="$BASE/.android-build/out"; PROJ="$BASE/douyin-cleaner"
JDKDIR=$(ls -d "$BASE/.android-build/jdk17"/*/ | head -1)
export JAVA_HOME=$(cygpath -w "$JDKDIR"); export PATH="$JDKDIR/bin:$PATH"
PLAT_W=$(cygpath -w "$SDK/platforms/android-34/android.jar")
LIBX_W=$(cygpath -w "$BASE/.android-build/libxposed/classes")
OUT_W=$(cygpath -w "$OUT"); PROJ_W=$(cygpath -w "$PROJ")

rm -rf "$OUT/classes" "$OUT/dex" "$OUT/classes.jar" "$OUT/flat" "$OUT/gen" "$OUT/base.apk" "$OUT/staging"
mkdir -p "$OUT/classes" "$OUT/dex" "$OUT/flat" "$OUT/gen" "$OUT/staging/META-INF/xposed"

"$BT/aapt2.exe" compile --dir "$PROJ/app/src/main/res" -o "$OUT/flat/res.zip"
"$BT/aapt2.exe" link -o "$OUT/base.apk" -I "$PLAT_W" --manifest "$PROJ/app/src/main/AndroidManifest.xml" --java "$OUT/gen" "$OUT/flat/res.zip" --auto-add-overlay

javac -source 17 -target 17 -encoding UTF-8 -nowarn -cp "$PLAT_W;$LIBX_W" -d "$OUT_W/classes" \
  $(find "$PROJ/app/src/main/java" "$OUT/gen" -name "*.java")
(cd "$OUT/classes" && jar cf "$OUT_W/classes.jar" .)
"$BT/d8.bat" --min-api 26 --lib "$PLAT_W" --output "$OUT_W/dex" "$OUT_W/classes.jar" > "$OUT/d8.log" 2>&1 || { tail -5 "$OUT/d8.log"; exit 1; }

cp "$PROJ/app/src/main/resources/META-INF/xposed/"* "$OUT/staging/META-INF/xposed/"
cp "$OUT/base.apk" "$OUT/unsigned.apk"
(cd "$OUT" && jar uf unsigned.apk -C dex classes.dex -C staging META-INF)
"$BT/zipalign.exe" -f 4 "$OUT_W/unsigned.apk" "$OUT_W/aligned.apk"
"$BT/apksigner.bat" sign --ks "$OUT_W/debug.jks" --ks-pass pass:android --key-pass pass:android --ks-key-alias androiddebugkey --out "$PROJ_W/app-debug.apk" "$OUT_W/aligned.apk"
ls -l "$PROJ/app-debug.apk"
