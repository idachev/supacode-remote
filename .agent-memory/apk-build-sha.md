---
name: apk-build-sha
description: Read when the owner reports an APK version from „Настройка“ or a fix "does not work" on the phone — the shown SHA can be older than the code.
---

# SHA-то на APK-то в „Настройка“

- `build-project.sh` подава на Gradle `GIT_SHORT_SHA` = HEAD **по време на build-а**. Build с още
  непуснати промени показва стария commit: APK-то има новия код, а SHA-то е на предишния commit.
  Маркер `dirty` (както `server.started` в уеб app-а) телефонът няма.
- Затова SHA-то в „Настройка“ сочи commit-а, който е бил HEAD при build-а, а не последния. Ако
  собственикът каже „поправката не работи“ и даде SHA, първо сравни кой APK е с този HEAD.
  На 2026-12-09 така изглеждаше, че поправката на фокуса не работи. Всъщност на телефона беше
  по-старо APK.
- Проверка кой SHA е вътре в APK:
  `unzip -p <apk> 'classes*.dex' | strings | grep -E '^[0-9a-f]{7}$'`.
- От 2026-12-09 името на файла в `APK_DIR` носи същия час (UTC) и SHA
  (`supacode-remote-<ГГГГММДД>-<ЧЧММ>Z-<sha>.apk`, от `build-info.env` на билда). Затова и то сочи HEAD
  при build-а, не непуснатите промени. APK-то, което Иван има, се познава по името.
