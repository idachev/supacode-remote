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
# със старите.
#
# Dropbox на macOS е File Provider (~/Library/CloudStorage). Понякога не качва файл, копиран от
# терминала, докато Finder не отвори папката. Команда за „качи сега“ няма (fileproviderctl вече
# няма такава), затова скриптът чака качването по `isUploaded` от `fileproviderctl evaluate`.
# Ако до UPLOAD_WAIT_S секунди не е качено, отваря папката във Finder минимизирана в Dock-а,
# без да вади Finder отпред, и чака още толкова.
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

UPLOAD_WAIT_S="${UPLOAD_WAIT_S:-60}"

is_uploaded() {
  # Първо целия изход: с pipefail `| grep -q` би дал грешка, когато grep спре рано.
  local state
  state="$(fileproviderctl evaluate "$1" 2>/dev/null || true)"
  [[ "$state" == *"isUploaded = 1;"* ]]
}

# Чака до $2 секунди файла $1 да се качи.
wait_uploaded() {
  local deadline=$((SECONDS + $2))
  while [ $SECONDS -lt "$deadline" ]; do
    is_uploaded "$1" && return 0
    sleep 3
  done
  return 1
}

# Прозорец на Finder към папката, свит в Dock-а. Без `activate` Finder не излиза отпред.
open_finder_minimized() {
  osascript - "$1" <<'APPLESCRIPT' >/dev/null
on run argv
  tell application "Finder"
    set w to make new Finder window to (POSIX file (item 1 of argv) as alias)
    set collapsed of w to true
  end tell
end run
APPLESCRIPT
}

if [[ "$(cd "$DEST" && pwd -P)" != "$HOME/Library/CloudStorage/"* ]]; then
  # Не е File Provider папка: няма какво да се чака.
  exit 0
fi
if wait_uploaded "$DEST/$NAME" "$UPLOAD_WAIT_S"; then
  echo "Качено в Dropbox."
  exit 0
fi
echo "Не е качено след ${UPLOAD_WAIT_S} s; отварям папката във Finder (в Dock-а)."
open_finder_minimized "$DEST" || open -g "$DEST"
if wait_uploaded "$DEST/$NAME" "$UPLOAD_WAIT_S"; then
  echo "Качено в Dropbox."
else
  echo "ВНИМАНИЕ: още не е качено. Виж Dropbox." >&2
  exit 2
fi
