---
name: compose-check-without-avd
description: Как се проверява Compose екран, WebView-независимо View или ImageDecoder без emulator (AVD няма) — Robolectric във временно копие.
paths:
  - "app/src/main/kotlin/**/ui/**"
  - "app/src/main/kotlin/**/images/**"
---

# Проверка на Android екран без emulator

AVD няма (решение на собственика) и `androidTest` няма къде да върви. Robolectric с истинския Skia
стига за вида, докосванията, clipboard-а, `InputConnection` и `ImageDecoder`. Не стига за WebView-то с
xterm.js, Gboard и галерията: те са за телефона (`docs/plans/TODO.md`, раздел 2).

- Прави се във **временно копие** (`rsync` без `build`, `.gradle`, `tmp`, `node_modules`), не в repo-то:
  зависимостта не е нужна на билда. В `app/build.gradle.kts` на копието: `testImplementation`
  `org.robolectric:robolectric:4.16`, `composeBom`, `ui-test-junit4`; `unitTests.isIncludeAndroidResources
  = true`; system property `robolectric.graphicsMode=NATIVE`.
- `@Config(sdk = [34], application = android.app.Application::class)`: sdk 36 иска Java 21, а проектът е
  на 17.
- Снимка: `decorView.draw(Canvas(bitmap))`. `captureToImage()` виси до таймаут.
- Чакане на работа от друга нишка: цикъл с `shadowOf(Looper.getMainLooper()).idle()`; `rule.waitUntil` не
  движи главния looper и пада.
- Картинка зад `content://`: `shadowOf(contentResolver).registerInputStreamSupplier(uri) { … }`.
