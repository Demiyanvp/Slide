#!/usr/bin/env bash
# Сборка APK: «Слайд Доска» (SlideBoard.apk) и «Слайд Пульт» (SlideRemote.apk).
# Нужны JDK 17 и Android SDK (переменная ANDROID_HOME). Обычно запускается в GitHub Actions.
# Внешние библиотеки не нужны: используются только инструменты SDK.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
OUT="${OUT:-$ROOT/android/out}"
mkdir -p "$OUT"

# Весь вывод пишем в лог. При ошибке последние строки выводим аннотациями,
# чтобы причину было видно в интерфейсе GitHub Actions.
LOG="$OUT/build.log"
exec > >(tee "$LOG") 2>&1
on_error() {
  local rc=$?
  tail -n 30 "$LOG" | while IFS= read -r line; do echo "::error::${line}"; done
  exit "$rc"
}
trap on_error ERR

SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
echo "SDK: ${SDK:-<не задан>}"
[ -n "$SDK" ] || { echo "Нужна переменная ANDROID_HOME" >&2; exit 1; }
ls "$SDK" || true
ls "$SDK/platforms" || true
ls "$SDK/build-tools" || true

PLATFORM="$(ls -d "$SDK"/platforms/android-* | sort -V | tail -1)"
ANDROID_JAR="$PLATFORM/android.jar"
BT="$(ls -d "$SDK"/build-tools/* | sort -V | tail -1)"
AAPT2="$BT/aapt2"
D8="$BT/d8"
ZIPALIGN="$BT/zipalign"
APKSIGNER="$BT/apksigner"

VERSION_NAME="${VERSION_NAME:-1.2.0}"
VERSION_NAME="${VERSION_NAME#v}"
VERSION_CODE="${VERSION_CODE:-$(git -C "$ROOT" rev-list --count HEAD 2>/dev/null || echo 1)}"
MIN_SDK=26
TARGET_SDK=34

echo "platform: $PLATFORM"
echo "build-tools: $BT"
echo "version: $VERSION_NAME ($VERSION_CODE)"

rm -rf "$OUT"/*
echo "javac: $(javac -version 2>&1)"
echo "aapt2: $("$AAPT2" version 2>&1 | head -1)"
ls "$BT" | head -40

# ---- Ключ подписи ----
# Если в репозитории заданы секреты SLIDE_KEYSTORE_B64 и SLIDE_KEYSTORE_PASS,
# используется постоянный ключ (обновления ставятся поверх). Иначе — временный ключ.
KS="$OUT/sign.p12"
if [ -n "${SLIDE_KEYSTORE_B64:-}" ]; then
  [ -n "${SLIDE_KEYSTORE_PASS:-}" ] || { echo "Задан SLIDE_KEYSTORE_B64, но нет SLIDE_KEYSTORE_PASS" >&2; exit 1; }
  echo "$SLIDE_KEYSTORE_B64" | base64 -d > "$KS"
  KS_PASS="$SLIDE_KEYSTORE_PASS"
else
  echo "ВНИМАНИЕ: секреты подписи не заданы, используется временный ключ." >&2
  echo "ВНИМАНИЕ: обновить приложение поверх старой версии будет нельзя, сначала придётся удалить её." >&2
  KS_PASS="$(openssl rand -hex 16)"
  keytool -genkeypair -keystore "$KS" -storetype PKCS12 -alias slide \
    -keyalg RSA -keysize 2048 -validity 10000 \
    -storepass "$KS_PASS" -keypass "$KS_PASS" -dname "CN=Slide" >/dev/null
fi

build_app() {
  local dir="$1" apk="$2"
  local src="$ROOT/android/$dir"
  local work="$OUT/$dir"
  mkdir -p "$work/compiled" "$work/classes"

  echo "== $apk: ресурсы"
  "$AAPT2" compile --dir "$src/res" -o "$work/compiled/res.zip"
  "$AAPT2" link -o "$work/base.apk" -I "$ANDROID_JAR" \
    --manifest "$src/AndroidManifest.xml" \
    -R "$work/compiled/res.zip" \
    --min-sdk-version "$MIN_SDK" --target-sdk-version "$TARGET_SDK" \
    --version-code "$VERSION_CODE" --version-name "$VERSION_NAME"

  echo "== $apk: компиляция Java"
  find "$src/src" -name '*.java' > "$work/sources.txt"
  javac -source 8 -target 8 -encoding UTF-8 -Xlint:-options \
    -classpath "$ANDROID_JAR" -d "$work/classes" @"$work/sources.txt"
  find "$work/classes" -name '*.class' > "$work/classes.txt"

  echo "== $apk: dex"
  "$D8" --release --min-api "$MIN_SDK" --lib "$ANDROID_JAR" --output "$work" $(cat "$work/classes.txt")
  cp "$work/base.apk" "$work/unsigned.apk"
  (cd "$work" && zip -q unsigned.apk classes.dex)

  echo "== $apk: выравнивание и подпись"
  "$ZIPALIGN" -f -p 4 "$work/unsigned.apk" "$work/aligned.apk"
  "$APKSIGNER" sign --ks "$KS" --ks-key-alias slide \
    --ks-pass "pass:$KS_PASS" --key-pass "pass:$KS_PASS" \
    --out "$OUT/$apk" "$work/aligned.apk"
  "$APKSIGNER" verify --print-certs "$OUT/$apk" >/dev/null
  echo "Готово: $OUT/$apk"
}

build_app board SlideBoard.apk
build_app remote SlideRemote.apk
ls -la "$OUT"/*.apk
