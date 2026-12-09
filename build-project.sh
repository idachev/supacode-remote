#!/bin/bash
# Пълен билд: unit тестове + подписан release APK.
# Логът отива в ./tmp/claude-logs/ с дата и час в името.
set -o pipefail

export ANDROID_HOME="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Library/Android/sdk}}"
export ANDROID_SDK_ROOT="$ANDROID_HOME"

# Ключът за release е извън git, а паролата е в macOS Keychain (не се печата никъде).
# Така е и в itdrivesme. Един и същ ключ при всяко APK, за да минава update върху старото.
export SUPACODE_REMOTE_KEYSTORE="${SUPACODE_REMOTE_KEYSTORE:-$HOME/.android/keystores/supacode-remote-release.jks}"
if [ -z "${SUPACODE_REMOTE_KEYSTORE_PASSWORD:-}" ]; then
  SUPACODE_REMOTE_KEYSTORE_PASSWORD="$(security find-generic-password -a supacode-remote -s supacode-remote-android-keystore -w 2>/dev/null)"
  export SUPACODE_REMOTE_KEYSTORE_PASSWORD
fi
if [ ! -f "$SUPACODE_REMOTE_KEYSTORE" ]; then
  # Не спира тук: тестовете минават, а assembleRelease спира с ясно съобщение.
  echo "ВНИМАНИЕ: няма ключ за release: $SUPACODE_REMOTE_KEYSTORE (README.md, „Подпис“)" >&2
  unset SUPACODE_REMOTE_KEYSTORE
fi
if [ -z "$SUPACODE_REMOTE_KEYSTORE_PASSWORD" ]; then
  echo "ВНИМАНИЕ: няма парола в Keychain: account supacode-remote, service supacode-remote-android-keystore" >&2
  unset SUPACODE_REMOTE_KEYSTORE_PASSWORD
fi

mkdir -p ./tmp/claude-logs
LOG="./tmp/claude-logs/build-project-$(date +%Y%m%d-%H%M%S).log"

echo "Логът е в: $LOG"
BUILD_TIME_UTC="$(date -u +%Y-%m-%dT%H:%M:%SZ)"
# Преди първия commit HEAD няма. Тогава SHA-то е "none", а не грешка в билда.
GIT_SHORT_SHA="$(git rev-parse --short HEAD 2>/dev/null || echo none)"
APK_OUT="app/build/outputs/apk/release"
BUILD_INFO="$APK_OUT/build-info.env"
# Старият файл не бива да описва ново APK, ако билдът падне по средата.
rm -f "$BUILD_INFO"
./gradlew \
  -PsupacodeRemoteBuildTimeUtc="$BUILD_TIME_UTC" \
  -PsupacodeRemoteGitShortSha="$GIT_SHORT_SHA" \
  :app:testDebugUnitTest :app:assembleRelease "$@" > "$LOG" 2>&1
RC=$?

tail -n 40 "$LOG"
if [ $RC -eq 0 ]; then
  # scripts/deploy-apk.sh слага тези стойности в името на файла. Те са същите, които
  # „Настройка“ показва, а не HEAD и часът при копирането.
  printf 'BUILD_TIME_UTC=%s\nGIT_SHORT_SHA=%s\n' "$BUILD_TIME_UTC" "$GIT_SHORT_SHA" > "$BUILD_INFO"
  echo
  echo "APK: $(ls -1 "$APK_OUT"/*.apk 2>/dev/null)"
fi
echo "exit=$RC  log=$LOG"
exit $RC
