#!/usr/bin/env bash
# 用法: bash release.sh <versionName> <versionCode>
# 例:   bash release.sh 1.1 2
# 会：①改 AndroidManifest 的 versionName/versionCode ②重打包 ③输出 dist/CommentCleaner-v<ver>.apk
set -e
BASE="/c/Users/Zsc/WorkBuddy/2026-12-23-13-25-51"
PROJ="$BASE/douyin-cleaner"
VER="$1"; CODE="$2"
if [ -z "$VER" ] || [ -z "$CODE" ]; then
  echo "用法: bash release.sh <versionName> <versionCode>   例: bash release.sh 1.1 2"
  exit 1
fi
python - "$VER" "$CODE" <<'PY'
import sys, re
ver, code = sys.argv[1], sys.argv[2]
p = r"C:/Users/Zsc/WorkBuddy/2026-12-23-13-25-51/douyin-cleaner/app/src/main/AndroidManifest.xml"
s = open(p, encoding="utf-8").read()
s = re.sub(r'android:versionCode="[^"]*"', 'android:versionCode="%s"' % code, s)
s = re.sub(r'android:versionName="[^"]*"', 'android:versionName="%s"' % ver, s)
open(p, "w", encoding="utf-8", newline="\n").write(s)
print("manifest version ->", code, ver)
PY
bash "$PROJ/build-apk.sh"
mkdir -p "$PROJ/dist"
OUT="$PROJ/dist/CommentCleaner-v${VER}.apk"
cp "$PROJ/app-debug.apk" "$OUT"
echo "OK -> $OUT"
echo "下一步：GitHub 发 Release，tag 用 ${CODE}-${VER}，附件上传 $OUT"
