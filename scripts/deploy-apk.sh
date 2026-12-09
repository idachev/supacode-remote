#!/bin/bash
# Копира последния release APK в папка, която стига до телефона (напр. папка в Dropbox).
# Пуска се от корена на repo-то след ./build-project.sh.
#
# Папката е APK_DIR — от средата или от scripts/deploy-apk.local (локален файл извън git,
# защото пътят е личен), например:
#   APK_DIR="$HOME/Dropbox/mobile/<user>/supacode-remote"
#
# Името носи часа на билда (UTC) и SHA-то, точно както ги показва „Настройка“:
#   supacode-remote-<ГГГГММДД>-<ЧЧММ>Z-<sha>.apk
# Така още преди инсталиране се вижда дали това APK вече е на телефона.
#
# В папката остава точно едно APK, за да не се инсталира по грешка старо. Предишните
# отиват в old/ преди копирането, така че и при грешка по средата новото не е смесено
# със старите. Накрая папката се отваря във Finder, защото иначе Dropbox понякога не
# качва файла веднага.
set -euo pipefail

SRC="app/build/outputs/apk/release/app-release.apk"
BUILD_INFO="app/build/outputs/apk/release/build-info.env"
LOCAL_CONFIG="scripts/deploy-apk.local"

if [ -z "${APK_DIR:-}" ] && [ -f "$LOCAL_CONFIG" ]; then
  # shellcheck source=/dev/null
  source "$LOCAL_CONFIG"
fi
if [ -z "${APK_DIR:-}" ]; then
  echo "Няма APK_DIR. Задай го в средата или в $LOCAL_CONFIG, например:" >&2
  echo "  APK_DIR=\"\$HOME/Dropbox/mobile/<user>/supacode-remote\"" >&2
  exit 1
fi
DEST="$APK_DIR"

if [ ! -f "$SRC" ] || [ ! -f "$BUILD_INFO" ]; then
  echo "Няма $SRC или $BUILD_INFO — първо пусни ./build-project.sh" >&2
  exit 1
fi
if [ "$BUILD_INFO" -ot "$SRC" ]; then
  # APK-то е от билд извън build-project.sh: часът и SHA-то в името биха били чужди.
  echo "$SRC е по-ново от $BUILD_INFO — пусни ./build-project.sh" >&2
  exit 1
fi

BUILD_TIME_UTC="$(sed -n 's/^BUILD_TIME_UTC=//p' "$BUILD_INFO")"
GIT_SHORT_SHA="$(sed -n 's/^GIT_SHORT_SHA=//p' "$BUILD_INFO")"
# 2026-12-09T10:28:05Z → 20261209-1028Z
STAMP="$(echo "$BUILD_TIME_UTC" | sed -E 's/^([0-9]{4})-([0-9]{2})-([0-9]{2})T([0-9]{2}):([0-9]{2}).*/\1\2\3-\4\5Z/')"
NAME="supacode-remote-${STAMP}-${GIT_SHORT_SHA}.apk"

mkdir -p "$DEST/old"
find "$DEST" -maxdepth 1 -name '*.apk' -exec mv {} "$DEST/old/" \;
cp "$SRC" "$DEST/$NAME"

echo "APK: $DEST/$NAME"
open "$DEST"
