# Архитектура приложения vlessok

Приложение построено по схеме **MVVM + Repository** на Kotlin, Jetpack Compose, Room (`v7`), DataStore и Android `VpnService`.

## Слои и основные компоненты

### 1. UI и состояние (`com.example.ui.*`)

- `MainActivity` (`launchMode="singleTop"`):
  - Инициализирует `enableEdgeToEdge()`, граф навигации и обрабатывает системные разрешения (`VpnService.prepare()` и `POST_NOTIFICATIONS` для Android 13+).
  - Принимает входящие deep-link ссылки `vless://`, `hysteria2://`, `hy2://` через `onCreate()` и `onNewIntent()`, открывая диалог предпросмотра перед импортом.
  - Обрабатывает 1-тап добавление плитки Quick Settings (`VlessTileService.requestPinTile` с фоллбэк-инструкцией для Android 8–12) и переход в системные настройки Always-on VPN.
  - Предоставляет нижнюю панель навигации для 4 экранов: **Обзор**, **Профили**, **Правила**, **Настройки**.
- `VpnViewModel`:
  - Центральная точка управления состоянием экрана (подписки на `StateFlow` из Room, DataStore, `VlessVpnService` и `VpnLogger`).
  - Управляет импортом/редактированием/удалением VLESS и Hysteria 2 профилей, полным жизненным циклом подписок (добавление, обновление одной/всех, удаление), очередью deep-link, пакетным пингом серверов (`Semaphore(4)`), дебаунсированным перезапуском активного VPN (`restartVpnIfActive`) и автоопределением MTU.
- Экраны (`ui/screens/*`):
  - `DashboardScreen` / `DashboardComponents`: статус туннеля, карточка предупреждения `TunnelHealthWarningCard` при сбоях REALITY/TLS/авторизации или недоступности сервера (с кнопками «Переподключить» и «Диагностика»), живая телеметрия скорости/трафика/времени, проверка внешнего IP и сквозного пинга, протокольный индикатор (`HY2 / QUIC`, `XHTTP / REALITY` и др.), консоль логов и сворачиваемая панель диагностики JSON.
  - `ProfilesScreen` / `ProfileDialogs`: секция управляемых подписок (счётчик узлов, прогресс-бар квоты трафика, дата истечения, обновление, удаление), список серверов с бейджами протокола/ядра (`HY2` / `XHTTP` / `sing-box` / `Xray`), диалог импорта (с опциональным названием подписки), редактор профилей с переключателем `VLESS` / `Hysteria 2` (`mport`, `Salamander`, `Up/Down Mbps`, `SpiderX`, `XHTTP Extra JSON`, `encryption`, `pqv`).
  - `RulesScreen` / `AppPickerDialog`: модель opt-in VPN («по умолчанию всё напрямую, выбирается только то, что идёт через VPN»), пресеты (включая отдельный **Gemini / Google AI** без блокировки браузеров), добавление `DOMAIN`/`IP/CIDR`/`GEOSITE`/`GEOIP`/`PROCESS` в VPN (с опциональным переключением в `БЛОК` для рекламы/трекеров), тумблер 1-тап в списке приложений с подсказкой зависимостей (`+ Google и Play Сервисы`), сброс приложений и очистка правил.
  - `SettingsScreen`: DNS-защита, блокировка IPv6, авто/ручной MTU, стратегия маршрутизации (`RULE` / `GLOBAL`), разрешение уведомлений (Android 13+) и блок **«Системная интеграция»** (кнопка добавления плитки в шторку, тумблер автозапуска после перезагрузки, Always-on VPN).
- Тема и типографика (`ui/theme/*`):
  - Локально встроенные шрифты `Plus Jakarta Sans` (интерфейс) и `JetBrains Mono` (логи, IP, адреса серверов, квоты подписок, диагностика).

### 2. Данные и безопасность (`com.example.data.*`, `com.example.security.*`)

- **Room (`AppDatabase`, версия 7)**:
  - Таблица `vless_profiles` (`VlessProfile`, `ProfileDao`, `VlessProfileRepository`): хранит профили VLESS и Hysteria 2 (`protocol`, `subscriptionId`, `obfsType`, `obfsPasswordEncrypted`, `upMbps`, `downMbps`, `mport`, `spiderX`, `extra`, `encryption`, `pqv`). Метод `replaceSubscriptionProfiles()` транзакционно обновляет узлы подписки, сохраняя ручные профили и текущий выбранный сервер.
  - Таблица `subscriptions` (`Subscription`, `SubscriptionDao`, `SubscriptionRepository`): хранит URL (уникальный индекс), имя, время обновления, статистику трафика (`uploadBytes`, `downloadBytes`, `totalBytes`), `expireEpochSec` и `profileCount`.
  - Таблица `routing_rules` (`RoutingRule`, `RoutingRuleDao`, `RoutingRuleRepository`) с атомарным `upsertRule`, нормализацией и детерминированной сортировкой `sortByPrecedence()`.
  - `AppDependencyResolver`: при выборе Gemini или Google App в Per-App VPN автоматически добавляет установленные пакеты-компаньоны (`com.google.android.googlequicksearchbox`, `com.google.android.gms`, `com.google.android.gsf`, `com.google.android.webview`) в белый список TUN.
  - Последовательные миграции без потери данных: `MIGRATION_1_2` → `MIGRATION_2_3` → `MIGRATION_3_4` → `MIGRATION_4_5` → `MIGRATION_5_6` → `MIGRATION_6_7`.
- **DataStore (`VlessPreferencesRepository`)**:
  - Хранит `routingMode` (`"RULE"` / `"GLOBAL"`), `dnsLeakProtection`, `blockIpv6`, `mtu` (`0` = Авто) и `autoConnectOnBoot`.
- **Android Keystore (`KeystoreManager`)**:
  - Шифрует `uuid`/пароль Hysteria 2, Reality `pbk` и пароль обфускации `obfsPassword` алгоритмом `AES/GCM/NoPadding` под ключом `VlessVpnSecureKey`.
  - Использует потокобезопасный `ConcurrentHashMap`-кэш расшифрованных значений (`decryptCache`).

### 3. Сетевой слой и парсинг (`com.example.parser.*`, `com.example.network.*`)

- `VlessUrlParser`: разбор и обратная сериализация (`toUrl`) ссылок `vless://`, `hysteria2://` и `hy2://` (включая IPv6, `spx`, `extra`, `encryption`, `pqv`/`mldsa65verify`, `mport`, `salamander`, `upmbps`/`downmbps`, URL-кодирование и смешанные Base64-подписки).
- `SubscriptionFetcher`: HTTP/HTTPS-загрузка подписок (`User-Agent: vlessok/1.1.0`, лимит `5 MB`) с разбором заголовков `subscription-userinfo` и `profile-title` (включая `base64:` и URL-кодирование).
- `MtuDetector`: автоопределение оптимального MTU по активному интерфейсу (`LinkProperties.mtu - 80`, диапазон `1280..1500`).
- `LatencyChecker`: прямой TCP-пинг, сквозная SOCKS5-проверка (`HEAD /generate_204`) и определение внешнего Exit IP через локальный probe-порт `20809`.
- `TrafficFormatter` и `VpnLogger`: форматирование скоростей/объёмов и потокобезопасный кольцевой буфер логов на 500 записей.

### 4. VPN-сервис и системная интеграция (`com.example.vpn.*`)

```text
[Приложения Android] -> TUN (tun0, динамический MTU 1280..1500, 172.19.0.1/30)
         │
         ▼
[hevtunnel TProxyService] (tun2socks, stack 86016)
         │  TCP + UDP -> SOCKS5 127.0.0.1:20808
         ▼
[Xray-core v26.11.9 / sing-box v1.14.8] (отдельный нативный процесс)
   ├── inbound 127.0.0.1:20808 (трафик туннеля)
   ├── inbound 127.0.0.1:20809 (probe-in для пинга и Exit IP)
   └── outbound proxy (VLESS или Hysteria 2 -> удалённый сервер) / direct / block
```

- `VlessVpnService`:
  - Сериализует `ACTION_START`, `ACTION_RESTART` и `ACTION_STOP` через `Mutex`, отслеживает смену сети для динамического MTU.
  - Выбирает ядро через `profile.usesXrayCore` (`XHTTP`/`SplitHTTP` либо профили с `pqv` / нестандартным `encryption` → `libxray.so`, `Hysteria 2` и прочие VLESS → `libsing-box.so`).
  - Дожидается открытия локального порта `20808` (`waitForLocalProxyReady`), определяет локальный IPv4 DNS базовой сети (`detectUnderlyingIpv4Dns`), поднимает TUN-интерфейс (`establishTun`) и подключает `hevtunnel`; при остановке безопасно завершает процесс (`destroyCoreProcessSafely`).
- `TunnelHealthMonitor` (`TunnelHealthClassifier`):
  - В реальном времени классифицирует критические строки логов `Xray-core` / `sing-box` (`REALITY: processed invalid connection`, ошибки авторизации, TLS/x509, таймауты исходящего подключения) в структурированное предупреждение `TunnelHealthWarning` с автоматической очисткой при успешном сквозном пинге или проверке Exit IP.
- `VlessTileService`:
  - Быстрая плитка Quick Settings (`TileService`) с методом `requestPinTile()` для 1-тап добавления на Android 13+.
- `BootReceiver`:
  - Обрабатывает `ACTION_BOOT_COMPLETED` и `ACTION_MY_PACKAGE_REPLACED` при включённом `autoConnectOnBoot`: если системное согласие VPN уже выдано (`VpnService.prepare() == null`), запускает `VlessVpnService`; при ограничении FGS на Android 14/15 показывает уведомление быстрого подключения.
