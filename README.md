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

Владелец устанавливает только **личный APK**, подписанный постоянным ключом (пакет `io.personal.gallery`).
Постоянный личный ключ настроен в окружении GitHub `personal-signing`; workflow проверяет отпечаток
сертификата и не подставляет тестовый ключ. Для обновления поверх предыдущей личной версии
требуются та же подпись и больший versionCode; тестовую версию нельзя считать совместимой.
[Политика подписи и справка о первоначальной настройке](signing/PERSONAL_SIGNING.md).

## Стабильный канал

- [Скачать актуальный стабильный APK (arm64-v8a)](https://github.com/georg1995105-hash/android-gallery/releases/latest/download/gallery-stable.apk).
- [Стабильные релизы](https://github.com/georg1995105-hash/android-gallery/releases/latest) · [OTA-манифест](https://github.com/georg1995105-hash/android-gallery/releases/latest/download/ota.json) · [SHA-256](https://github.com/georg1995105-hash/android-gallery/releases/latest/download/SHA256SUMS.txt).
- Манифест предназначен для внешнего менеджера обновлений, например Phantom Center. Отдельная встроенная OTA-установка в Галерее не подтверждена.

Источник кода — `main`. Ручной workflow `personal-apk.yml` на `main` собирает личный APK
и проверяет модульные тесты и подпись; публикация стабильного Release разрешена только с
`publish_stable=true` после успешной проверки. Обычные CI-артефакты и pre-release с моделями
не являются стабильным каналом. Не заменять байты опубликованного APK и не менять ключ.

На 10.12.2026 последний стабильный выпуск — [0.1.31](https://github.com/georg1995105-hash/android-gallery/releases/tag/personal-v0.1.31):
[проверка и публикация](https://github.com/georg1995105-hash/android-gallery/actions/runs/47798774643) успешны
(модульные тесты, SHA-256, подпись), но этот запуск не проверял обновление владельческого APK
с сохранением данных на реальном устройстве или Android 17. До следующего стабильного выпуска
нужна проверка точного подписанного APK и предыдущей версии на изолированном устройстве.

