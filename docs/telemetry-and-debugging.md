# Телеметрия и диагностика (`vlessok`)

Документ описывает интеграцию **Yandex AppMetrica**, систему локального журналирования `VpnLogger`, экспорт диагностических отчётов и жёсткие правила редактирования персональных/секретных данных.

---

## 1. Архитектура телеметрии

| Компонент | Файл | Ответственность |
|---|---|---|
| Инициализация SDK | `VlessokApp.kt` | Запускает `AppTelemetry.init(this)` в `Application.onCreate()` до старта Activity/Service. Устанавливает глобальный `UncaughtExceptionHandler` с записью crash-лога и синхронным сбросом буфера AppMetrica. |
| Центральный фасад | `telemetry/AppTelemetry.kt` | Инициализация `io.appmetrica.analytics:analytics:8.6.0`, отправка событий, ошибок, app/error environment, фильтрация шума и батчинг логов. |
| Тестовый перехватчик | `AppTelemetry.TelemetrySink` | Позволяет в Robolectric/JVM тестах перехватывать события и ошибки без реального сетевого SDK (`setTestSinkForTesting` / `resetForTesting`). |
| Локальный журнал | `log/VpnLogger.kt` | Кольцевой буфер + файловый лог `vpn_diagnostic_log.txt` (авто-ротация), форвард значимых записей в батч-буфер `AppTelemetry.recordLogLine`. |
| Редакция и экспорт | `log/DiagnosticReportBuilder.kt` | Редактирует чувствительные данные (`redactSensitiveText`), формирует текстовый отчёт для буфера обмена и `.txt` файл через `FileProvider`. |

### Почему выбран Yandex AppMetrica
- Стабильно принимает аналитику, крэши и ANR из РФ без включённого VPN.
- Конфигурация `AppMetricaConfig`:
  - `withCrashReporting(true)`
  - `withNativeCrashReporting(true)`
  - `withAnrMonitoring(true)`
  - `withLocationTracking(false)` (геолокация жёстко выключена)
  - `withAppVersion(BuildConfig.VERSION_NAME)`

---

## 2. Инициализация и секретный ключ

- Ключ передаётся через `BuildConfig.APPMETRICA_API_KEY` (AI Studio Secrets / GitHub Secret `APPMETRICA_API_KEY`).
- Валидация `AppTelemetry.isValidApiKey(key)` отклоняет пустые строки, строки короче 16 символов и любые плейсхолдеры с `DEFAULT_VALUE`, `PLACEHOLDER`, `YOUR_`.
- При отсутствии валидного ключа приложение работает штатно, события в SDK не отправляются, но локальный `VpnLogger` и экспорт отчётов работают полностью.

---

## 3. Автоматическая редакция секретов (Zero-Leak Policy)

**Каждое** сообщение лога, ошибка или диагностический отчёт перед выходом за пределы устройства проходит через `DiagnosticReportBuilder.redactSensitiveText` + `AppTelemetry.sanitizeMessage`:

| Тип секрета | Маска замены |
|---|---|
| UUID (`xxxxxxxx-xxxx-xxxx-xxxx-xxxxxxxxxxxx`) | `[UUID]` |
| `vless://...`, `hysteria2://...`, `hy2://...` | `[VPN_URI]` |
| Параметры `pbk=`, `sid=`, `pqv=`, `password=`, `auth=`, `obfs-password=`, `encryption=` | `<param>=[REDACTED]` |
| JSON-поля `"id"`, `"password"`, `"publicKey"`, `"shortId"`, `"obfs_password"` | `"<key>":"[REDACTED]"` |
| IPv4-адреса (кроме loopback `127.0.0.1` и локальных `10.0.0.x` / `172.19.0.x`) | `[IP]` |
| IPv6-адреса | `[IPV6]` |

**Запрещено** передавать сырые адреса серверов (`profile.server`), реальные IP-адреса или URL подписок в `params` событий `AppTelemetry.trackEvent`.

---

## 4. Каталог событий AppMetrica

| Событие | Источник | Ключевые параметры |
|---|---|---|
| `app_launch` | `VpnViewModel.init` | `profiles_count`, `selected_apps_count`, `routing_mode`, `legacy_rules_cleaned` |
| `app_upgraded` | `BootReceiver`, `VpnViewModel` | `trigger` (`my_package_replaced` / `app_launch`), `from_version_code`, `to_version_code`, `to_version_name`, `profiles_preserved`, `was_vpn_active`, `legacy_rules_cleaned` |
| `app_update_check` | `VpnViewModel` | `manual`, `status` (`available` / `up_to_date` / `error`), `latest_tag` / `latest_version`, `current_version` |
| `app_update_download_opened` | `VpnViewModel` | `tag`, `asset`, `size_bytes` |
| `vpn_connect_attempt` | `VlessVpnService` | `protocol`, `transport`, `security`, `core`, `routing_mode`, `selected_apps_count` |
| `vpn_connected` | `VlessVpnService` | `protocol`, `core`, `routing_mode`, `selected_apps_count`, `mtu`, `connect_ms` |
| `vpn_disconnected` | `VlessVpnService` | `reason`, `duration_sec`, `rx_bytes`, `tx_bytes` |
| `vpn_tunnel_warning` | `VlessVpnService` | `code`, `core` |
| `routing_mode_changed` | `VpnViewModel` | `mode` (`RULE` / `GLOBAL`) |
| `app_routing_changed` | `VpnViewModel` | `action` (`toggle_on` / `toggle_off` / `preset_on` / `preset_off` / `preset_not_installed` / `clear_all`), `preset` / `package`, `total_selected` |
| `profile_action` | `VpnViewModel` | `action` (`import`), `success`, `count`, `skipped`, `protocols` |
| `subscription_action` | `VpnViewModel` | `action` (`import`), `success`, `nodes_count`, `skipped_count` |
| `latency_check` | `VpnViewModel` | `via_tunnel`, `success`, `latency_ms`, `protocol` |
| `exit_ip_check` | `VpnViewModel` | `success`, `country_code`, `user_initiated` |
| `ping_all_profiles` | `VpnViewModel` | `total`, `alive`, `has_hy2` |
| `diagnostics_exported` | `VpnViewModel` | `action` (`copy_clipboard` / `share_txt` / `clear_logs`) |
| `diagnostic_log_batch` | `AppTelemetry` | `trigger`, `lines_count`, `logs` (редактированный батч значимых строк) |

### Environment-ключи (`putAppEnvironmentValue` / `putErrorEnvironmentValue`)
К каждому крэшу и ошибке автоматически прикрепляется контекст:
- `vpn_state` (`DISCONNECTED` / `CONNECTING` / `CONNECTED`)
- `routing_mode` (`RULE` / `GLOBAL`)
- `selected_apps_count`
- `active_core` (`Xray-core` / `sing-box` / `none`)
- `active_protocol` (`VLESS` / `HY2` / `none`)
- `active_mtu`
- `app_version_code`

---

## 5. Фильтрация шума и батчинг логов

Чтобы отправлять глубокий диагностический контекст без перерасхода трафика и квот AppMetrica:

- `AppTelemetry.isNoiseLogLine(line)` отсеивает рутинный «шум» (например, штатные `dns:`, `accepted tcp://`, `inbound/socks`, периодические тики счётчика скорости).
- Значимые строки накапливаются в кольцевом буфере `logBuffer` и отправляются пачкой (`diagnostic_log_batch`) при достижении:
  - **20 строк** в буфере, либо
  - **45 секунд** с последнего сброса, либо
  - **немедленно** при триггерах: ошибка VPN, отключение, `share_diagnostics`, `user_clear_logs`, `package_replaced`, `boot_completed`, `uncaught_crash`.

---

## 6. Как читать пользовательский отчёт `.txt`

Кнопка **«Поделиться отчётом (.txt)»** в **Настройки → Диагностика и журнал** генерирует структурированный файл со следующими секциями:
1. Версия приложения (`versionName`, `versionCode`), версия Android, ABI, модель устройства.
2. Статус VPN, активное ядро, PID процесса ядра, файловый дескриптор TUN, активный MTU, задержка, код страны Exit IP.
3. Режим маршрутизации и список выбранных приложений (`TYPE_PROCESS`).
4. Последний сгенерированный JSON-конфиг ядра (с полностью отредактированными секретами).
5. Вывод `stdout`/`stderr` нативного ядра (`Xray-core` / `sing-box`).
6. Хронологический журнал действий и ошибок `VpnLogger`.
