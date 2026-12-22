# Архитектура проекта `vlessok` (`v1.3.1`)

`vlessok` (`com.vlessok.app`) построен по паттерну **MVVM + Repository** на базе Jetpack Compose, Kotlin Coroutines/Flow, Room SQLite (схема `v7`) и Preferences DataStore.

---

## 1. Карта слоёв

```text
UI (Jetpack Compose, M3 Airy Pastel, Manrope tnum)
 ├── MainActivity (Adaptive NavigationBar / NavigationRail, Deep Links, Intent.ACTION_VIEW)
 ├── DashboardScreen (Hero stage, Live Telemetry, Update Banner, Server selector, Bottom dock)
 ├── ProfilesScreen (VLESS / HY2 profiles, Subscriptions, Ping all, Fastest server)
 ├── RulesScreen (Вкладка «Приложения»: чистый Per-App VPN + умные пресеты)
 └── SettingsScreen (System integration, GitHub Updates card, Diagnostics & Live Log)
        │
        ▼
State & Orchestration
 └── VpnViewModel (StateFlow / SharedFlow, Coroutines, Update check, Rule presets, Diagnostics)
        │
        ├── Data Layer
        │    ├── AppDatabase (Room v7, ALL_MIGRATIONS 1..7, fallbackToDestructiveMigration(false))
        │    │    ├── ProfileDao (`vless_profiles`)
        │    │    ├── RoutingRuleDao (`routing_rules`)
        │    │    └── SubscriptionDao (`subscriptions`)
        │    ├── CryptoHelper (Android Keystore AES-GCM, alias `VlessVpnKeyAlias`)
        │    ├── VlessPreferencesRepository (DataStore `vless_settings`)
        │    └── InstalledAppsLoader & RulePresetEngine (Per-App + Gemini companions)
        │
        ├── Network Layer
        │    ├── AppUpdateChecker (GitHub Releases API + SemVer + Play-safe ACTION_VIEW)
        │    ├── SubscriptionFetcher (HTTP/SOCKS5 fallback, base64/URI batch, userinfo headers)
        │    ├── LatencyChecker (SOCKS5 tunnel probe, Exit IP, TCP ping)
        │    └── MtuDetector (LinkProperties / NetworkInterface auto-MTU)
        │
        ├── VPN Core & System Services
        │    ├── VlessVpnService (VpnService + Foreground Service + TUN + `wasVpnActive` persistence)
        │    ├── BootReceiver (`BOOT_COMPLETED` + `MY_PACKAGE_REPLACED` seamless restore)
        │    ├── VlessTileService (Quick Settings Tile)
        │    ├── XrayConfigGenerator / SingBoxConfigGenerator / NativeCoreManager
        │    └── TunnelHealthMonitor
        │
        └── Telemetry & Logging
             ├── VlessokApp (AppMetrica init + UncaughtExceptionHandler)
             ├── AppTelemetry (Yandex AppMetrica 8.6.0, noise filter, batching, redaction)
             └── VpnLogger & DiagnosticReportBuilder
```

---

## 2. База данных Room (`vpn_client_database`, `version = 7`)

Файл: `app/src/main/java/com/example/data/AppDatabase.kt`.

### Таблицы
1. **`vless_profiles` (`VlessProfile`)**:
   - Протокол: `VLESS` или `HYSTERIA2`.
   - Зашифрованные поля (AES-GCM через Android Keystore `VlessVpnKeyAlias`): `uuidEncrypted` (VLESS UUID или HY2 auth), `pbkEncrypted` (Reality public key), `obfsPasswordEncrypted` (Salamander password).
   - Параметры транспорта и безопасности: `type`, `security`, `sni`, `sid`, `fp`, `path`, `serviceName`, `host`, `flow`, `alpn`, `allowInsecure`, `xhttpMode`, `spiderX`, `extra`, `obfsType`, `upMbps`, `downMbps`, `mport`, `encryption`, `pqv`.
   - Привязка к подписке: `subscriptionId` (`Long?`, `null` для ручных профилей).
2. **`routing_rules` (`RoutingRule`)**:
   - В `v1.3.0+` активно используются только поприложенные правила: `type = "PROCESS"`, `value = <packageName>`, `action = "PROXY"`.
   - Устаревшие записи `DOMAIN`/`IP`/`GEOSITE`/`GEOIP` от старых версий автоматически очищаются через `RoutingRuleRepository.cleanupLegacyNonAppRules()` при старте или после обновления APK.
3. **`subscriptions` (`Subscription`)**:
   - URL, название, метаданные трафика (`uploadBytes`, `downloadBytes`, `totalBytes`, `expireEpochSec`, `profileCount`, `lastUpdatedMs`).

### Цепочка миграций (`AppDatabase.ALL_MIGRATIONS`)
- `1 -> 2`: `flow`, `alpn`, `allowInsecure` в `vless_profiles`
- `2 -> 3`: `xhttpMode` в `vless_profiles`
- `3 -> 4`: очистка устаревших/невалидных `routing_rules`
- `4 -> 5`: `spiderX`, `extra` в `vless_profiles`
- `5 -> 6`: таблица `subscriptions` + поля Hysteria 2 (`protocol`, `subscriptionId`, `obfsType`, `obfsPasswordEncrypted`, `upMbps`, `downMbps`, `mport`)
- `6 -> 7`: поля Xray 26 (`encryption`, `pqv`) в `vless_profiles`

> `fallbackToDestructiveMigration(false)` защищает пользовательские профили от тихого сброса БД.

---

## 3. DataStore Preferences (`vless_settings`)

Файл: `app/src/main/java/com/example/data/VlessPreferencesRepository.kt`.

| Ключ | Тип | Дефолт | Назначение |
|---|---|---|---|
| `routing_mode` | `String` | `"RULE"` | `"RULE"` (Per-App VPN) или `"GLOBAL"` (весь трафик) |
| `auto_connect_on_boot` | `Boolean` | `false` | Автоподключение после перезагрузки устройства |
| `was_vpn_active` | `Boolean` | `false` | Сохраняет активное состояние VPN для автовосстановления после `ACTION_MY_PACKAGE_REPLACED` |
| `last_known_version_code` | `Int` | `0` | Отслеживание перехода `versionCode` при бесшовном обновлении |
| `last_update_check_ms` | `Long` | `0L` | Троттлинг фоновой проверки GitHub Releases (1 раз в 6 часов) |
| `dismissed_update_tag` | `String` | `""` | Тег скрытого пользователем баннера обновления на Dashboard |

---

## 4. Жизненный цикл VPN и бесшовного обновления

1. Пользователь запускает туннель (Dashboard или Quick Settings Tile) → `VlessVpnService.ACTION_START`.
2. `VlessVpnService`:
   - Определяет список разрешённых пакетов (в режиме `RULE` — выбранные приложения + companion-пакеты через `AppDependencyResolver`, например Google App/GMS/WebView для Gemini; в `GLOBAL` — всё устройство, кроме `com.vlessok.app`).
   - Выбирает нативное ядро (`Xray-core` для `VLESS`, `sing-box` для `Hysteria 2`), генерирует JSON-конфиг, запускает процесс ядра, ждёт готовности локального SOCKS5-порта (`20808` / `20809`).
   - Открывает `VpnService.Builder` (IPv4 + IPv6 block + DNS Leak protection + динамический MTU) и подключает `libhev_socks5_tunnel.so`.
   - При переходе в `CONNECTED` записывает `wasVpnActive = true` в DataStore и публикует событие `vpn_connected` в AppMetrica.
3. При установке новой версии APK поверх:
   - ОС убивает процесс без вызова `user_stop` → `wasVpnActive` остаётся `true`.
   - ОС отправляет `ACTION_MY_PACKAGE_REPLACED` в `BootReceiver`.
   - `BootReceiver` очищает временные конфиги (`singbox_config.json`, `xray_config.json`, `hev_tunnel.yml`), чистит legacy-правила, фиксирует событие `app_upgraded` и автоматически перезапускает `VlessVpnService` (или показывает уведомление для быстрого запуска на Android 14/15).

---

## 5. Дизайн-система и адаптивный UI

- **Тема:** Airy Pastel Minimalism (`ui/theme/Color.kt`, `Theme.kt`, `Type.kt`).
- **Адаптивность (`MainActivity.kt`):**
  - `maxWidth < 600.dp` (телефоны): нижняя `NavigationBar`.
  - `maxWidth >= 600.dp` (планшеты/складные): боковая `NavigationRail` + центрированный контент с `widthIn(max = 680.dp)`.
- **Навигация «Назад»:** `BackHandler(enabled = currentTab != AppTab.DASHBOARD)` возвращает на вкладку «Обзор».
- **Доступность:** все интерактивные элементы имеют touch target `>= 48.dp` и уникальные `testTag`.
