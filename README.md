# vlessok — Android VPN Client (VLESS / Reality / XHTTP / Hysteria 2)

Техническая документация и рабочая база Android-клиента **`vlessok`** (`com.vlessok.app`, текущая версия **`v1.3.1`**, `versionCode = 6`).

> **Для AI-агентов и разработчиков:** перед любыми правками обязательно ознакомьтесь с нормативными правилами в [`AGENTS.md`](./AGENTS.md).

---

## Ключевые характеристики

- **Платформа:** Android (`minSdk = 24`, `targetSdk = 36`, `compileSdk = 36`), Kotlin + Jetpack Compose (Material Design 3, адаптивный layout `NavigationBar` / `NavigationRail`).
- **Двухъядерный стек:**
  - **Xray-core `v26.11.9`** (`libxray.so`) — `VLESS` (TCP / XHTTP / gRPC / WebSocket, Reality, TLS, Vision, `encryption`, `pqv`).
  - **sing-box `v1.14.8`** (`libsingbox.so`) — `Hysteria 2` (`hysteria2://`, `hy2://`, QUIC, Salamander obfs, `mport`).
  - **hev-socks5-tunnel** (`libhev_socks5_tunnel.so`) — высокопроизводительный TUN ↔ SOCKS5 мост.
- **Маршрутизация:** чистый **Per-App VPN** (`RULE` через `VpnService.Builder.addAllowedApplication`) с умными пресетами (включая `Gemini` с companion-пакетами) и глобальный режим (`GLOBAL`).
- **Хранение данных:** Room SQLite (`version = 7`, детерминированные миграции `v1 -> v7`, `fallbackToDestructiveMigration(false)`), AES-GCM шифрование секретов через Android Keystore (`VlessVpnKeyAlias`), Preferences DataStore (`vless_settings`).
- **Бесшовные обновления:** неизменный `applicationId` и ключ подписи (`debug.keystore.base64`), автопроверка свежих релизов из GitHub Releases (`AppUpdateChecker`), автовосстановление туннеля после установки поверх (`BootReceiver` на `ACTION_MY_PACKAGE_REPLACED`).
- **Диагностика и телеметрия:** Yandex AppMetrica (`io.appmetrica.analytics:analytics:8.6.0`, `AppTelemetry`) с автоматическим редактированием всех секретов/IP + локальный журнал `VpnLogger` и экспорт `.txt` отчёта.

---

## Структура проекта

```text
.
├── AGENTS.md                           # Нормативные правила для AI-агентов и разработчиков
├── README.md                           # Обзор проекта, сборка, переменные окружения
├── .env.example                        # Шаблон переменных окружения (Secrets Gradle Plugin)
├── debug.keystore.base64               # Канонический ключ подписи APK (НЕ ИЗМЕНЯТЬ!)
├── .github/workflows/
│   ├── ci.yml                          # PR/push проверки, unit+Robolectric тесты, guard-проверки
│   └── release.yml                     # Релизная сборка по тегу v*, проверка SHA-256 сертификата, GitHub Release
├── docs/
│   ├── architecture.md                 # Архитектура слоёв, БД, DataStore, UI и VPN-жизненного цикла
│   ├── cores-and-configs.md            # Двухъядерный движок Xray/sing-box, конфиги и Per-App маршрутизация
│   ├── seamless-updates-and-releases.md# Бесшовные обновления, подпись, Room-миграции, GitHub Releases
│   ├── telemetry-and-debugging.md      # Yandex AppMetrica, каталог событий, редакция секретов, диагностика
│   └── changelog.md                    # Полная история версий и versionCode
└── app/
    ├── build.gradle.kts                # Версии, Secrets Gradle Plugin, signingConfigs, зависимости
    └── src/
        ├── main/java/com/example/
        │   ├── VlessokApp.kt           # Инициализация AppMetrica и глобального crash-handler
        │   ├── MainActivity.kt         # Adaptive Compose Shell, deep links, Intent.ACTION_VIEW
        │   ├── data/                   # Room (v7), DAO, репозитории, CryptoHelper, DataStore, RulePresetEngine
        │   ├── vpn/                    # VlessVpnService, BootReceiver, QuickTileService, NativeCoreManager, генераторы конфигов
        │   ├── network/                # AppUpdateChecker, SubscriptionFetcher, LatencyChecker, MtuDetector
        │   ├── parser/                 # VlessUrlParser (vless://, hysteria2://, hy2://)
        │   ├── telemetry/              # AppTelemetry (AppMetrica + фильтр шума + батчинг логов)
        │   ├── log/                    # VpnLogger, DiagnosticReportBuilder
        │   └── ui/                     # Airy Pastel тема, VpnViewModel, 4 экрана (Dashboard/Profiles/Rules/Settings)
        └── test/java/com/example/      # Pure JVM + Robolectric тесты (миграции, парсеры, UI, телеметрия, апдейтер)
```

---

## Переменные окружения и секреты

Проект использует **Secrets Gradle Plugin** (`.env` / AI Studio Secrets / GitHub Secrets). Файл `local.properties` **не используется**.

| Переменная | Обязательность | Где задаётся | Назначение |
|---|---|---|---|
| `APPMETRICA_API_KEY` | Опционально (для прод-аналитики) | AI Studio Secrets / GitHub Secret `APPMETRICA_API_KEY` | Ключ Yandex AppMetrica. Если не задан или содержит `DEFAULT_VALUE`, SDK безопасно пропускает инициализацию. |
| `GITHUB_REPO` | Автоматически в CI | GitHub Actions инжектирует `${{ github.repository }}` (или AI Studio Secrets `owner/repo`) | Репозиторий GitHub для проверки свежих релизов в `AppUpdateChecker`. |
| `RELEASE_KEYSTORE_BASE64` (+ `RELEASE_KEYSTORE_PASSWORD`, `RELEASE_KEY_ALIAS`, `RELEASE_KEY_PASSWORD`) | Не используется по умолчанию | GitHub Secrets | Только если когда-либо потребуется отдельный прод-ключ. **Внимание:** текущие устройства подписаны `debug.keystore.base64` — смена ключа сломает установку поверх! |

> **Важно:** в `.env.example` значения **обязаны** быть непустыми (`*_DEFAULT_VALUE`), иначе Secrets Gradle Plugin сгенерирует невалидный `BuildConfig.java`.

---

## Сборка и тестирование

```bash
# 1. Прогон всех unit и Robolectric тестов (JVM, без эмулятора)
./gradlew :app:testDebugUnitTest

# 2. Сборка debug APK
./gradlew :app:assembleDebug

# 3. Сборка release APK (подписывается debug.keystore при отсутствии custom keystore)
./gradlew :app:assembleRelease
```

---

## Навигация по документации

1. **[`AGENTS.md`](./AGENTS.md)** — жёсткие правила, инварианты бесшовного обновления, Play Policy, дизайн-токены и чек-лист релиза.
2. **[`docs/architecture.md`](./docs/architecture.md)** — детальная архитектура модулей, схема БД Room v7, DataStore, шифрование и жизненный цикл `VlessVpnService`.
3. **[`docs/cores-and-configs.md`](./docs/cores-and-configs.md)** — Xray-core vs sing-box, генерация JSON-конфигов, Per-App VPN и DNS/IPv6/MTU защита.
4. **[`docs/seamless-updates-and-releases.md`](./docs/seamless-updates-and-releases.md)** — как гарантируется установка поверх без потери данных, CI/CD проверки подписи, Room-миграции и GitHub Auto-Update.
5. **[`docs/telemetry-and-debugging.md`](./docs/telemetry-and-debugging.md)** — Yandex AppMetrica, каталог событий, фильтрация шума, редакция ключей и разбор диагностических отчётов.
6. **[`docs/changelog.md`](./docs/changelog.md)** — история релизов (`versionCode` 1..6).
