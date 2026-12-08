# Tuner Pro для Windows

Настольная версия Android-приложения Tuner Pro (Compose Multiplatform Desktop), пакет для
Microsoft Store. Исходный Android-проект сохранён в `_android_backup/`. Папку `key` настольная
сборка не использует: пакет подписывает сам Store.

## Команды (PowerShell, из корня проекта)

```powershell
$env:JAVA_HOME="$env:USERPROFILE\.gradle\jdks\eclipse_adoptium-21-amd64-windows.2"
```

```powershell
.\gradlew.bat :app:run
```

```powershell
.\gradlew.bat :app:createDistributable
```

```powershell
.\gradlew.bat :app:packageMsix
```

- `:app:packageMsix -PmsixDev` — проверочный пакет без подписи, пока нет данных из Partner Center.
- `:app:storeScreens` — снимки окна для Store, рисуются вне экрана, в `packaging/store-listing/screens/<язык>`
  (1920×1200, окно 1200×750 dp при масштабе 160 %; снимок «Наши приложения» берёт список из сети).
- `:app:refreshMoreApps` — обновить вложенный список «Наши приложения».
- `packaging\make-icons.ps1` — значки из значка Google Play (`_android_backup`).

## Состояние

- Версия 1.0.0 / пакет 1.0.0.0. Новая версия: `appVersion` в `app/build.gradle.kts` и `version`
  в `msix-identity.json` (+1 к третьему числу, последнее всегда 0).
- Цена (решение владельца): **2,99 USD**.
- Имя в Partner Center ещё не зарезервировано: `identityName` = `__FILL_ME__`, Store ID пуст.
  После резервирования вписать Store ID в `msix-identity.json`, `SELF_PRODUCT_ID` в `MoreApps.kt`
  и `ownProductId` в задаче `refreshMoreApps`.
- Тексты карточки: `packaging/store-listing/listing-en.md`, `listing-ru.md`; политика
  конфиденциальности: `tunerpro-privacy.html` (публикует владелец).

## Лицензия TarsosDSP

`app/libs/TarsosDSP-2.4.jar` распространяется по **GPL-3.0**, поэтому код всего приложения открыт
под той же лицензией (файл `LICENSE`). Решение владельца: TarsosDSP оставить, код выложить на GitHub.

- Репозиторий: https://github.com/bogdanbobok333/TunerPro-Windows (публичный, создан 7 декабря 2026).
  Адрес вписан в `SOURCE_CODE_URL` (`DesktopStrings.kt`); строка «Исходный код · GPL-3.0» — внизу настроек.
- Раскладка репозитория: в корне — эта Windows-версия, в папке `android/` — Android-версия из
  `C:\1Projects $$$\1Google Play\TunerPro` (там свой `.gitignore`: без `key`, `.apk`/`.aab`, `release`,
  `local.properties` и `TarsosDSP-master`).
- `.gitignore` не пускает в репозиторий `key`, сертификаты, сборку, `_android_backup` и папки картинок.
- В репозитории должен лежать код той же версии, что продаётся в Store.

## Отличия от Android

| Android | Windows |
| --- | --- |
| Разрешение на микрофон в диалоге | Микрофон открывается сразу; если Windows его запрещает — плашка с кнопкой «Параметры» |
| AudioTrack у метронома | Java Sound (SourceDataLine) |
| Эмодзи-флаги | Флаги рисуются сами (Windows показывает эмодзи-флаги буквами) |
| Настройки не сохранялись | Сохраняются в `settings.json` |
| Список приложений из Google Play | Из Microsoft Store |
| Кнопка «Назад» | Esc, крестик диалога, стрелка «назад» |

## Данные пользователя

`%LOCALAPPDATA%\TunerPro\config` — `settings.json`, `window.json`, журнал ошибок `error.log`,
кэш списка «Наши приложения»; `cache` — иконки этого списка.
