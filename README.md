# Галерея (io.personal.gallery)

Личная локальная галерея фото и видео для Android 11+ (minSdk 30, targetSdk 36).
Графитовая тема, четыре вкладки: «Фото», «Папки», «Избранное», «Корзина».
Без интернета, аккаунтов, рекламы и телеметрии.

Требования: [`docs/spec/GALLERY_PROJECT_SPEC.md`](docs/spec/GALLERY_PROJECT_SPEC.md) (главный источник),
дизайн — [`docs/spec/DESIGN_GUIDE.md`](docs/spec/DESIGN_GUIDE.md), приёмка — [`docs/spec/ACCEPTANCE_AND_TESTS.md`](docs/spec/ACCEPTANCE_AND_TESTS.md).
Текущее состояние — [`PROJECT_STATUS.md`](PROJECT_STATUS.md), история — [`CHANGELOG.md`](CHANGELOG.md).

## Структура

| Модуль / пакет | Назначение |
|---|---|
| `core` | Чистая Kotlin-логика без Android: выделение протягиванием, автопрокрутка, группировка по месяцам, папки, форматирование. JVM unit-тесты. |
| `app/data/media` | MediaStore: чтение метаданных, отслеживание изменений, миниатюры из системного кэша |
| `app/data` | Избранное (SQLite), настройки, разрешения |
| `app/selection` | Жест сетки: тап, удержание + протягивание + автопрокрутка, щипок |
| `app/ui/gallery`, `ui/folders`, `ui/viewer`, `ui/settings` | Экраны |
| `app/ui/editor` | Общее для редакторов: каркас, панель инструментов, слой надписей и их отрисовка (`TextRenderer`), размытый фон |
| `app/ui/editor/photo`, `ui/editor/video` | Фото- и видеоредактор; `VideoComposer` — GL-эффект Media3 для холста, надписей и мозаики в экспорте |
| `app/data/inpaint` | Умный ластик: LaMa через ONNX Runtime, чтение фрагмента фото без загрузки всего снимка; необязательный облачный FLUX Erase |

## Сборка

```
./gradlew :core:test :app:assembleRelease
```

APK собирается в GitHub Actions (`.github/workflows/ci.yml`) и прикладывается к запуску как артефакт;
при теге `v*` публикуется как pre-release.

## Сторонние компоненты в APK

- Модель Big-LaMa (Apache-2.0) — умный ластик, см. [`tools/models/README.md`](tools/models/README.md).
  Скачивается при сборке с проверкой SHA-256; без неё APK собирается, но инструмент «Убрать» сообщает, что недоступен.
- ONNX Runtime Android (MIT). Release-APK содержит нативный код только для arm64-v8a.

## Подпись

Обычный CI использует **тестовый** ключ `signing/test-signing.jks` (пароль `gallery-test`); он не секретен.
Debug-сборка для эмулятора имеет отдельный пакет `io.personal.gallery.debug`.

Владелец устанавливает только артефакты `gallery-personal-N` из ручного workflow `personal-apk.yml` на `main`.
Постоянный личный ключ уже настроен в окружении GitHub `personal-signing`; workflow проверяет отпечаток
сертификата и не подставляет тестовый ключ. Личный APK обновляется поверх прежнего личного APK без удаления
приложения и переноса данных. [Политика подписи и справка о первоначальной настройке](signing/PERSONAL_SIGNING.md).
