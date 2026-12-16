# vlessok

Нативный Android VPN-клиент для протоколов **VLESS** и **Hysteria 2** на базе **Kotlin** и **Jetpack Compose (Material 3)** с двухъядерной архитектурой (**sing-box** + **Xray-core** + **hevtunnel**).

> Текущая версия: **v1.1.0** (`versionCode = 2`)

## Основные возможности

- **Два актуальных ядра в одном приложении**:
  - **Xray-core** (`v26.11.9`) — используется для VLESS-транспортов **XHTTP / SplitHTTP** (`mode`: `auto`, `packet-up`, `stream-up`, `stream-one`, включая `extra` и `spiderX`), а также постквантовых профилей VLESS (`pqv` / `mldsa65Verify`, VLESS `encryption`).
  - **sing-box** (`v1.14.8`) — используется для **Hysteria 2** (QUIC, Port Hopping `mport`/`server_ports`, обфускация `salamander`, лимиты `up_mbps`/`down_mbps`) и VLESS-транспортов `TCP` (включая `xtls-rprx-vision`), `WebSocket`, `gRPC` и `HTTPUpgrade`.
- **Подписки и Deep-link импорт**:
  - Полноценное управление подписками: сохранение в Room (`subscriptions`), парсинг заголовков `subscription-userinfo` (шкала использованного/общего трафика и дата истечения) и `profile-title` (включая `base64:`), обновление по одной или кнопкой «Обновить все» с сохранением ручных профилей и активного сервера.
  - Системный перехват ссылок **`vless://`**, **`hysteria2://`** и **`hy2://`** (deep-link в `MainActivity`) с диалогом предпросмотра и подтверждения импорта.
  - Пакетный импорт смешанных списков и Base64-подписок (VLESS + Hysteria 2).
- **Системная интеграция Android**:
  - Добавление плитки **Quick Settings** (`VlessTileService`) в шторку быстрых настроек в один тап через `StatusBarManager.requestAddTileService` (Android 13+) или с пошаговой инструкцией на Android 8–12.
  - Опциональный **автозапуск VPN после перезагрузки** (`BootReceiver`, `RECEIVE_BOOT_COMPLETED`) с безопасным фоллбэком на уведомление быстрого подключения на Android 14/15.
  - Быстрый переход в системный **Always-on VPN** (`Settings.ACTION_VPN_SETTINGS`).
- **Безопасность и защита от утечек**:
  - Поддержка **XTLS Reality** (`pbk`, `sid`, `sni`, `fp`, `spx`, `pqv` / `mldsa65Verify`), постквантового шифрования VLESS (`encryption`), классического **TLS** (`alpn`, `allowInsecure`) и **Hysteria 2 QUIC TLS**.
  - Шифрование чувствительных полей (`uuid`/пароль, `pbk`, `obfsPassword`) локально через **Android Keystore (AES-GCM)**.
  - **DNS Leak Protection**: маршрутизация DNS проксируемого трафика через DoH (`https://1.1.1.1/dns-query`, `https://8.8.8.8/dns-query`) с верхнеуровневым тегом `dns.tag = "dns-remote"` в Xray и привязкой `hosts-dns` в `sing-box`.
  - **IPv6 Leak Guard**: перехват и блокировка IPv6 (`::/0`) внутри TUN-интерфейса и ядра.
- **Гибкое разделение трафика (Split Tunneling), диагностика и адаптивный MTU**:
  - Режимы **RULE** (всё напрямую по умолчанию — через VPN идут только отмеченные пресеты, домены, IP/CIDR, Geo и выбранные приложения; опциональная блокировка рекламы/трекеров) и **GLOBAL** (весь трафик). Выделенный пресет **Gemini / Google AI** и автоматическое подключение зависимых пакетов Google/Play Сервисов (`AppDependencyResolver`) при выборе Gemini в Per-App VPN.
  - **Автоопределение MTU** (`MtuDetector`) по активной сети (Wi-Fi / 4G/5G / Ethernet / вложенный VPN) и ручной выбор (`1280` / `1380` / `1420` / `1500`).
  - Живая телеметрия скорости/трафика, сквозной пинг и Exit IP через `probe-in` (`127.0.0.1:20809`), детектор сбоев рукопожатия (`TunnelHealthMonitor`) с предупреждением на главном экране и экспорт JSON-диагностики.

## Сборка, R8 и мультиархитектурность (Multi-ABI)

Задача `preBuild` в `app/build.gradle.kts` автоматически загружает и распаковывает нативные бинарные файлы ядер в `app/src/main/jniLibs/<abi>/`:

- `arm64-v8a`, `x86_64`: `libsing-box.so` (`v1.14.8`) + `libxray.so` (`v26.11.9`)
- `armeabi-v7a`, `x86`: `libsing-box.so` (`v1.14.8`) (для `Xray-core v26.11.9` в официальных релизах XTLS публикуются `arm64-v8a` и `amd64/x86_64`; целостность и актуальность бинарников проверяется при сборке по SHA-256 и встроенным маркерам версии в `app/.core-versions/`)

В `release`-сборке включены **R8-минификация (`isMinifyEnabled = true`)** и **сжатие ресурсов (`isShrinkResources = true`)** с правилами `app/proguard-rules.pro` для сохранения JNI-моста `hevtunnel`, Room и компонентов манифеста.

### Команды сборки и тестирования

```bash
# Сборка отладочного APK (с автоматической загрузкой ядер при необходимости)
./gradlew assembleDebug

# Запуск JVM unit-тестов и Robolectric + Compose UI тестов
./gradlew :app:testDebugUnitTest

# Проверка R8-минификации релизной сборки
./gradlew :app:minifyReleaseWithR8
```

### Автоматические GitHub Releases (APK)

Универсальный APK (`~168 МБ` с двумя ядрами и geo-базами) превышает лимит обычного `git push` (100 МБ), поэтому публикация готовых APK автоматизирована через **GitHub Actions**:

- **Публикация релиза с APK** (`.github/workflows/release.yml`):
  - **Автоматически** при пуше тега вида `v1.1.0` (`git tag v1.1.0 && git push origin v1.1.0`), либо
  - **В один клик** во вкладке **Actions → Build & Release APK → Run workflow** (создаст релиз `v1.1.0` с прикреплённым `.apk` и `SHA256SUMS.txt`).
  - Без дополнительных секретов собирается универсальный APK с постоянным ключом `debug.keystore.base64` (поддерживает обновление поверх старой версии без переустановки). Если задать секреты репозитория `RELEASE_KEYSTORE_BASE64`, `STORE_PASSWORD` и `KEY_PASSWORD` (`keyAlias = "upload"`), автоматически собирается R8-релизный APK.
- **Сборка на каждый пуш** (`.github/workflows/ci.yml`): прогоняет автотесты и прикладывает свежий APK в **Artifacts** на каждый коммит в `main`.


## Разрешения и соответствие Google Play

- Приложение **не запрашивает** `QUERY_ALL_PACKAGES` — список пользовательских приложений получается через `<queries>` для `ACTION_MAIN` + `CATEGORY_LAUNCHER`, а системные зависимости Gemini (`Google`, `Play Services`, `GSF`, `WebView`) объявлены точечными `<package>`-тегами.
- Для отображения постоянного уведомления VPN-сервиса на Android 13+ (`API 33+`) выполняется стандартный runtime-запрос `POST_NOTIFICATIONS`.
- `RECEIVE_BOOT_COMPLETED` используется только при явном включении тумблера автозапуска в настройках и соблюдает ограничения фонового запуска FGS на Android 14/15.

## Документация проекта

- [Архитектура приложения](docs/architecture.md) — слои MVVM, Room v7, DataStore, Keystore, `TunnelHealthMonitor`, `BootReceiver` и жизненный цикл `VlessVpnService`.
- [Ядра и генерация конфигураций](docs/cores-and-configs.md) — выбор `Xray-core` / `sing-box`, Hysteria 2 + VLESS XHTTP, порты `20808`/`20809`, Per-App VPN и DNS/IPv6-защита.
- [Журнал изменений](docs/changelog.md) — история релизов, исправлений и обновлений.
