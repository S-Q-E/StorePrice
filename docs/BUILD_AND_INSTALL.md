# Сборка и установка APK

## Требования

- JDK 17
- Android SDK 35
- Gradle Wrapper из проекта (скачает Gradle 8.9 автоматически)

Подготовка окружения: [`SETUP_LINUX_MINT.md`](SETUP_LINUX_MINT.md).

## Параметры Supabase

Для работающего экрана входа нужны публичные параметры в `local.properties` (файл исключён из Git):

```properties
SUPABASE_URL=https://<project-ref>.supabase.co
SUPABASE_ANON_KEY=<publishable-key>
```

`SUPABASE_URL` — базовый адрес без `/rest/v1/`. Используйте только publishable/anon key. `service_role` в Android-модуль, `local.properties` и Git не добавляется. Без параметров APK собирается, но вход показывает сообщение о незавершённой настройке.

## Сборка debug APK

```bash
cd /path/to/StorePrice
source scripts/android-env.sh
./gradlew assembleDebug
```

Результат:

```text
app/build/outputs/apk/debug/app-debug.apk
```

Проверить фактическое наличие файла:

```bash
ls -lh app/build/outputs/apk/debug/app-debug.apk
```

## Тесты и lint

```bash
./gradlew testDebugUnitTest
./gradlew lintDebug
```

Отчёты:

- тесты: `app/build/reports/tests/testDebugUnitTest/index.html`
- lint: `app/build/reports/lint-results-debug.html`

## Установка через USB и ADB

1. Включить на телефоне режим разработчика и «Отладка по USB».
2. Подключить телефон, подтвердить отпечаток ключа.
3. Проверить подключение:

```bash
adb devices -l
```

4. Установить:

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

5. Запустить приложение:

```bash
adb shell am start -n com.storeprice.app/.MainActivity
```

Если установка отклонена из-за подписи, удалить старую debug-версию:

```bash
adb uninstall com.storeprice.app
adb install app/build/outputs/apk/debug/app-debug.apk
```

## Запуск на эмуляторе

В текущем окружении установлены эмулятор 37.2.12 и system image Android 15 `system-images;android-35;default;x86_64`, создан AVD `storeprice_test`.

```bash
source scripts/android-env.sh
"$ANDROID_HOME/emulator/emulator" -avd storeprice_test -no-audio -gpu swiftshader_indirect &
adb wait-for-device
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell am start -n com.storeprice.app/.MainActivity
```

Для сервера без экрана добавьте `-no-window`. Эмулятор использует программную графику и работает медленнее телефона. Для проверки экрана сканера и разрешений можно добавить виртуальную камеру:

```bash
"$ANDROID_HOME/emulator/emulator" -avd storeprice_test \
  -no-window -no-audio -gpu swiftshader_indirect \
  -camera-back virtualscene -camera-front none &
```

Виртуальная сцена позволяет проверить предпросмотр и освобождение камеры, но не заменяет проверку реального распознавания штрихкодов, автофокуса и качества камеры телефона.

## Установка без ADB

1. Скопировать `app-debug.apk` на телефон (USB-хранилище, облако, мессенджер).
2. Открыть файл через файловый менеджер.
3. Разрешить установку из неизвестных источников для выбранного приложения.
4. Подтвердить установку.

APK подписан debug-ключом и предназначен только для тестирования, не для публикации.

Текущий APK `0.7.0` содержит встроенную модель ML Kit для офлайн-распознавания штрихкодов, сетевые библиотеки Supabase и Firebase Messaging, поэтому его размер ≈ 36,5 МиБ. SHA-256 текущей сборки указан в `CURRENT_STATUS.md` и `FINAL_REPORT.md`.

### Firebase и push

`app/google-services.json` не хранится в Git. Без него APK собирается и работает как раньше: `BuildConfig.FIREBASE_CONFIGURED = false`, FCM-токен не запрашивается, push не приходит. Для этапа 6:

1. Создать Firebase-проект и Android-приложение `com.storeprice.app`.
2. Положить `google-services.json` в `app/google-services.json`.
3. Пересобрать APK и проверить:

```bash
./gradlew :app:assembleDebug
grep FIREBASE_CONFIGURED app/build/generated/source/buildConfig/debug/com/storeprice/app/BuildConfig.java
```

Ожидается `FIREBASE_CONFIGURED = true`. Полная настройка worker, миграции `005`, секретов и планировщика — в [`PUSH_NOTIFICATIONS.md`](PUSH_NOTIFICATIONS.md).

## Ограничение текущего окружения

На машине разработчика при последней сборке `adb devices` не показывал подключённых устройств. APK `0.7.0` с инкрементальной синхронизацией, Realtime, индикатором сети, FCM-клиентом, CSV и администрированием сотрудников на эмулятор не устанавливался. Ранее на эмуляторе Android 15 (AVD `storeprice_test`) проверялись экран входа, локальная валидация и ответ Supabase `phone_provider_disabled` до настройки живого проекта. Пользователь установил APK на физические телефоны и подтвердил основные сценарии этапов 3, 4, 6 и 7: вход, общий каталог, запись через RPC, офлайн-режим, push на второе устройство, CSV, сотрудников и аудит. Оставшиеся живые проверки этапа 5 (Realtime на двух устройствах, роль `employee`, индикатор сети и перезапуск без сети) перечислены в `FINAL_REPORT.md`. Миграции `001`–`006` применены к живому проекту, Edge Functions `send-price-notifications` и `admin-manage-employee` задеплоены, cron работает; для push нужен локальный `app/google-services.json`.

## Release-сборка

Пока не настроена: нет keystore, подписи и правил minify. `assembleRelease` создаст непубликуемый артефакт. Настройка release — отдельная задача перед распространением.
