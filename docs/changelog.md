# Журнал изменений (Changelog)

## v1.3.1 (versionCode 6) — Бесшовные обновления поверх, автопроверка GitHub Releases и техдокументация

### Бесшовные обновления и сохранение состояния
- **Автовосстановление VPN после обновления (`BootReceiver`, `VlessVpnService`, `VlessPreferencesRepository`)**: состояние `wasVpnActive` сохраняется при `CONNECTED` и не сбрасывается при системной остановке процесса во время установки APK поверх. При получении `ACTION_MY_PACKAGE_REPLACED` клиент очищает устаревшие временные конфиги (`singbox_config.json`, `xray_config.json`, `hev_tunnel.yml`), удаляет legacy не-app правила, логирует переход `versionCode` в `app_upgraded` и автоматически поднимает туннель (с безопасным уведомлением быстрого запуска на Android 14/15).
- **Защита целостности Room и Keystore (`AppDatabase`, `backup_rules.xml`, `data_extraction_rules.xml`)**: экспортирована полная цепочка миграций `AppDatabase.ALL_MIGRATIONS` (`v1 -> v7`, `fallbackToDestructiveMigration(false)`), удалён устаревший seed `GEOSITE: category-ads-all` из `onCreate`, а зашифрованный Android Keystore файл `vpn_client_database` исключён из облачного бэкапа и кросс-девайс переноса при полном сохранении на локальном обновлении.
- **CI/CD контроль совместимости подписи (`.github/workflows/ci.yml`, `release.yml`)**: добавлена обязательная проверка `applicationId == "com.vlessok.app"`, поддержка постоянного ключа (`DEBUG_KEYSTORE_BASE64` / `debug.keystore.base64`) и сверка SHA-256 отпечатка сертификата собранного APK через `apksigner verify --print-certs` перед публикацией релиза.

### Встроенная проверка обновлений из GitHub Releases
- **Модуль `AppUpdateChecker` и `VpnViewModel`**: тихая фоновая проверка `GET /repos/<GITHUB_REPO>/releases/latest` не чаще раза в 6 часов + ручная проверка в Настройках, строгий SemVer-компаратор (стабильный релиз > pre-release), приоритетный выбор `universal`/`release` APK (fallback на `html_url`).
- **Play-Policy совместимость**: без `REQUEST_INSTALL_PACKAGES` и без загрузки APK в процессе приложения — скачивание передаётся системному браузеру через `Intent.ACTION_VIEW`.
- **UI обновлений (`SettingsScreen`, `DashboardScreen`, `MainActivity`)**: карточка «Обновление приложения» в Настройках и скрываемый пастельный баннер на главном экране (все кликабельные элементы `>= 48dp`).

### Техническая документация и правила для разработки
- Созданы [`AGENTS.md`](../AGENTS.md), [`docs/seamless-updates-and-releases.md`](./seamless-updates-and-releases.md) и [`docs/telemetry-and-debugging.md`](./telemetry-and-debugging.md).
- Актуализированы `README.md`, `docs/architecture.md` и `docs/cores-and-configs.md` под `v1.3.1`.

## v1.3.0 (versionCode 5) — Чистый Per-App VPN, исправление пресета Gemini и телеметрия Yandex AppMetrica

### Маршрутизация и пресет Gemini
- **Чистая Per-App маршрутизация (`RulesScreen`, `RulePresetEngine`, `VpnViewModel`)**: убраны конфликтующие доменные/IP/geosite правила; 3-я вкладка переименована в **«Приложения»**; добавлена автоматическая очистка устаревших не-app правил при запуске (`cleanupLegacyNonAppRules()`).
- **Исправлен пресет `Gemini`**: при включении пресета `InstalledAppsLoader.resolveInstalledPackageSet(...)` проверяет установленные пакеты напрямую через `PackageManager` и автоматически добавляет приложение Gemini (`com.google.android.apps.bard`) вместе с системными Google-компаньонами.

### Диагностика и телеметрия (Yandex AppMetrica)
- **Интеграция Yandex AppMetrica (`io.appmetrica.analytics:analytics:8.6.0`, `AppTelemetry`, `VlessokApp`)**: всегда включённая анонимная телеметрия, сбор JVM/нативных крэшей и ANR, батчинг значимых строк журнала с фильтрацией шума и жёсткая авторедакция всех ключей, UUID, паролей и IP-адресов перед отправкой.

## v1.2.1 (versionCode 4) — Airy Pastel Minimalism (Soft Blush & Pale Cloud Lilac) и Manrope tnum

### Дизайн и типографика
- **Airy Pastel Minimalism (Material Design 3, WCAG AA)**: ультрасветлый розово-белый фон (`#FFF7FB`), чистые белые карточки (`#FFFFFF`) без тяжёлых теней с деликатными обводками (`#F0C6DC`) и мягкими скруглениями `20–28dp`, зефирные (`#FFF0F7` / `#FFE2F0`) и облачно-лиловые (`#F3ECFF`) поверхности.
- **Чистый линейный градиент на главной карточке**: плавный переход от нежно-розового к светло-лиловому без шума и текстур, глубокий ягодно-сливовый текст (`#3A1A2E`), малиново-розовые CTA-кнопки (`#C93D7E`), лавандовый вторичный (`#8355D6`) и некислотный изумрудный (`#137A5C`) семантический статус подключения.
- **Шрифт Manrope + табличные цифры (`tnum`)**: геометрический гротеск `Manrope` по всему интерфейсу с ровными табличными цифрами для скорости, трафика, таймера, задержки и квот подписок.

## v1.2.0 (versionCode 3) — Пастельный розово-лиловый дизайн, упрощённые настройки, фильтры правил и 64-битный APK

### Дизайн и UX
- **Пастельная розово-лиловая тема**: обновлённая светлая и тёмная цветовые схемы, мягкие скругления, двухцветное свечение на главном экране, градиентная кнопка подключения и соответствующая адаптивная иконка приложения.
- **Чистые настройки без лишних тумблеров**: удалены избыточные переключатели IPv6, защиты от утечек DNS и выбора MTU — защита от утечек (IPv4-only + DoH) и авто-MTU работают всегда автоматически.
- **Единая диагностика в Настройках**: журнал действий, диагностический отчёт и быстрый экспорт собраны в одном месте; главный экран стал чище.
- **Фильтры и поиск правил**: добавлены вкладки «Все / Приложения / Домены / IP» и строка поиска по правилам маршрутизации.

### Сборка и оптимизация
- **64-битная сборка (`arm64-v8a`, `x86_64`)**: убраны устаревшие 32-битные бинарники (`armeabi-v7a`, `x86`), что заметно уменьшило размер APK и ускорило сборку.
- **Проверка качества**: расширены Robolectric и Compose UI тесты (59 тестов), включая проверку компактных экранов `360dp`, 48dp touch-targets и запуска `MainActivity`.

## v1.1.0 (versionCode 2) — Hysteria 2, управляемые подписки, Deep-links, шторка в 1 тап, автозапуск и R8

### Ядра и протоколы
- **Актуальные бинарники ядер**: `sing-box` обновлён до **`v1.14.8`** (все 4 Android ABI), `Xray-core` зафиксирован на актуальной **`v26.11.9`**.
- **Полная поддержка Hysteria 2 (`hysteria2://` и `hy2://`)**:
  - Разбор и сериализация ссылок с поддержкой пароля (`auth`), **Port Hopping (`mport`)**, обфускации **Salamander** (`obfs=salamander&obfs-password=...`), ограничений скорости (`upmbps`/`downmbps`), `sni`, `alpn`, `insecure` и IPv6.
  - Генерация Hysteria 2 outbound в `SingBoxConfigGenerator` (QUIC TLS без `utls`, автоматическая конвертация `mport` в `server_ports` + `hop_interval: "30s"`).
  - Переключатель протокола `VLESS` / `Hysteria 2` в редакторе профиля с валидацией пароля обфускации и бейджами `HY2` / `sing-box` / `Xray` на карточках и экране «Обзор».
  - Пароль обфускации `obfsPassword` и пароль авторизации шифруются через Android Keystore (AES-GCM).
- **VLESS XHTTP / SplitHTTP и Xray 26 (`pqv`, `encryption`)**:
  - Усилены Gradle-задачи `downloadXray` и `downloadSingBox`: обязательное удаление старого `.so` перед распаковкой, контроль SHA-256 и встроенных маркеров версии (`go1.27.` для `Xray 26.11.9`, `1.14.8` для `sing-box`), что полностью исключает попадание устаревшего бинарника `Xray 25.3.6` в сборку `arm64-v8a`.
  - Добавлена полная поддержка новых параметров **Xray 26**: `pqv` (`realitySettings.mldsa65Verify`) и VLESS `encryption` в модели `VlessProfile` (Room `v7`, `MIGRATION_6_7`), `VlessUrlParser`, редакторе профилей и `XrayConfigGenerator`.
  - Исправлена маршрутизация DNS и пинга: верхнеуровневый `dns.tag = "dns-remote"` с портовыми правилами (`443 -> proxy`, `53 -> direct`), `sniffing.routeOnly = true` в `XrayConfigGenerator`, привязка `hosts-dns` к `proxy.domain_resolver` и `action: "reject"` для IPv6 в `SingBoxConfigGenerator`, приоритет `probe-in` (индекс 0) и подсети DC Telegram (`149.154.160.0/20`, `91.108.4.0/22` и др.) в пресете Telegram.
  - Добавлен детектор здоровья туннеля (`TunnelHealthMonitor`) с Material 3 карточкой предупреждения на экране «Обзор» при ошибках REALITY/TLS/авторизации или отсутствии ответа от сервера (кнопки «Переподключить» и «Диагностика», автоскрытие при успешном пинге/Exit IP).

### Маршрутизация, Gemini и упрощённый экран «Правила»
- **Выделенный пресет `Gemini / Google AI` и исправление AI-пресетов (`RulePresets`)**:
  - `Gemini / Google AI` вынесен в отдельный пресет с полным набором доменов веб-поверхностей (`gemini.google.com`, `aistudio.google.com`, `ai.google.dev`, `notebooklm.google.com`), API/авторизации и мобильного бэкенда (`robinfrontend-pa.googleapis.com`, `generativelanguage.googleapis.com`, `alkalimakersuite-pa.clients6.google.com`, `assistant-s3-pa.googleapis.com`, `play.googleapis.com`, `accounts.google.com`).
  - Сервисные пресеты (`Gemini`, `ChatGPT / AI`, `Telegram`, `YouTube`, `Discord`, `Instagram`, `TikTok и X`) переведены на чисто доменную/CIDR-маршрутизацию (`candidatePackages = emptyList()`), чтобы включение пресета больше не переводило Android в белый список `addAllowedApplication` и не отрезало браузеры от TUN.
- **Автоподключение зависимостей Gemini в Per-App VPN (`AppDependencyResolver`, `VlessVpnService`, `AndroidManifest.xml`)**:
  - При выборе приложения Gemini (`com.google.android.apps.bard`) `VlessVpnService` автоматически включает в `addAllowedApplication()` установленные пакеты-компаньоны (`com.google.android.googlequicksearchbox`, `com.google.android.gms`, `com.google.android.gsf`, `com.google.android.webview`), объявленные точечными `<package>` в `<queries>` (без `QUERY_ALL_PACKAGES`).
- **Упрощение UI под модель opt-in VPN (`RulesScreen`, `AppPickerDialog`, `VpnViewModel`)**:
  - Убран лишний выбор `VPN | ОБХОД | БЛОК`: в режиме `RULE` всё по умолчанию идёт напрямую, а правила добавляются сразу в VPN; опция блокировки (`Блокировать вместо VPN`) оставлена только для `ДОМЕН`/`GEOSITE` и пресета «Блок рекламы».
  - В `AppPickerDialog` заменены две кнопки на единый переключатель «В VPN» в 1 тап, добавлена подсказка `+ Google и Play Сервисы` и кнопка сброса выбранных приложений (`clearAppRules()`).

### Управляемые подписки и Deep-links
- **Хранение и обновление подписок (Room `v7`, `MIGRATION_5_6` → `MIGRATION_6_7`)**:
  - Новая сущность `Subscription` (`subscriptions`), `SubscriptionDao` и `SubscriptionRepository`.
  - Разбор заголовков `subscription-userinfo` (`upload`, `download`, `total`, `expire`) и `profile-title` (включая `base64:` и URL-кодирование) с актуальным `User-Agent: vlessok/1.1.0`.
  - Карточки подписок на экране «Профили» со счётчиком узлов, индикатором расхода трафика, датой истечения, обновлением одной подписки или всех сразу («Подписки») и удалением без потери ручных профилей.
  - Транзакционное обновление `replaceSubscriptionProfiles()` сохраняет выбор активного узла даже при незначительном переименовании сервера провайдером.
- **Системные Deep-links**: `MainActivity` (`launchMode="singleTop"`) перехватывает `vless://`, `hysteria2://` и `hy2://` с диалогом предпросмотра перед импортом.

### Системная интеграция и оптимизация релиза
- **Плитка в шторке в 1 тап**: кнопка «Добавить» в разделе «Системная интеграция» вызывает `StatusBarManager.requestAddTileService` на Android 13+ (с диалогом-подсказкой для Android 8–12).
- **Автозапуск после перезагрузки и Always-on VPN**: добавлены `BootReceiver` (`BOOT_COMPLETED`, `MY_PACKAGE_REPLACED`), настройка `autoConnectOnBoot` в DataStore (с безопасным уведомлением быстрого подключения при ограничении FGS на Android 14/15) и быстрый переход в системный Always-on VPN.
- **R8-оптимизация релиза**: включены `isMinifyEnabled = true` и `isShrinkResources = true` в `release` + настроены правила `app/proguard-rules.pro` (включая явное сохранение `org.amnezia.awg.hevtunnel.**` для JNI-моста `tun2socks`, проверено задачей `:app:minifyReleaseWithR8`).

### Проверка качества
- Тестовая база расширена до **49 тестов** (JVM + Robolectric + Compose UI), включая Hysteria 2, Xray 26 (`pqv`/`encryption`), `TunnelHealthClassifier`, пресет Telegram с IPv4 DC CIDR, подписки, deep-links, плитку шторки и автозапуск.
- Все **150** конфигураций матрицы проверены реальными бинарниками **`sing-box v1.14.8`** (101/101, 0 ошибок, 0 предупреждений) и **`Xray-core v26.11.9`** (49/49, 0 ошибок).

## 2026-12 (r3) — Стресс-тестирование, автоопределение MTU, защита маршрутизации и полировка UX

### Критические исправления маршрутизации и ядра
- **Исправлена петля Per-App VPN для неустановленных приложений (`VlessVpnService`, `RulePresets`, генераторы конфигов)**:
  - Пресеты с доменами (YouTube, Discord, Telegram, ChatGPT и др.) больше не добавляют фиктивный пакет неустановленного приложения.
  - `VlessVpnService` проверяет фактическое наличие пакетов перед генерацией конфига (`effectivePerAppProxy`) и при `allowedCount == 0` гарантированно вызывает `addDisallowedApplication(packageName)`, исключая самозамыкание TUN.
- **Приоритет правил и поддержка IP/CIDR + wildcards (`RoutingRule`, `XrayConfigGenerator`, `SingBoxConfigGenerator`)**:
  - Введена детерминированная сортировка `RoutingRule.sortByPrecedence()` (`DOMAIN/IP`: `BLOCK` → `DIRECT` → `PROXY`, далее `GEOSITE`, далее `GEOIP`).
  - `RoutingRule.normalize()` корректно обрабатывает `*.domain.com` и IPv4/IPv6 CIDR, отсекая некорректные шаблоны (`*`, пробелы); IP/CIDR направляются в `ip`/`ip_cidr` и исключаются из DNS-списков доменов.
- **Устойчивость DNS и обновлений Geo-баз**:
  - Добавлен резервный `8.8.8.8` для `dns-bootstrap` и `direct` DNS; `LatencyChecker.measureViaSocks5()` проверяет валидный префикс `HTTP/` и использует `connectivitycheck.gstatic.com` как запасной эндпоинт.
  - `prepareXrayGeoAssets()` маркирует `.asset_stamp` по `VERSION_CODE` и `lastUpdateTime`, обновляя `geoip.dat`/`geosite.dat` после переустановки/апдейта APK.
- **KSP 2.3.6**: обновлён `googleDevtoolsKsp` до `2.3.6`, устраняя `AWT-EventQueue-0` NPE при инкрементальной компиляции Room.

### Автоопределение MTU
- Добавлен модуль **`MtuDetector`** с разрешением `ACCESS_NETWORK_STATE`: читает `LinkProperties.mtu` / `NetworkInterface.mtu`, вычитает оверхед туннеля (`80` байт) и ограничивает диапазон `1280..1500` (с адаптивным фоллбэком для мобильной сети `1380`, Wi-Fi/LAN `1420`, вложенного VPN `1280`).
- Динамический MTU применяется синхронно в `VpnService.Builder.setMtu()` и `hev_tunnel.yml`, мониторится при смене сети (`ConnectivityManager.NetworkCallback`), настраивается в «Настройках» (`Авто`, `1280`, `1380`, `1420`, `1500`) и отображается в «Диагностике».

### Юзабилити (UX)
- **Экран «Правила»**: исправлен выбор приложений в `AppPickerDialog` (тап по строке больше не закрывает диалог при пакетном выборе), добавлен баннер-предупреждение в режиме `GLOBAL` с кнопкой быстрого включения `RULE`, отключение пустой кнопки `+`, ввод по клавише `Done` и переключение действия правила (`VPN` → `ОБХОД` → `БЛОК`) в один тап.
- **Экран «Профили» и «Обзор»**: добавлены поля `SpiderX` и `XHTTP Extra JSON` с инлайн-валидацией JSON в редакторе профиля, зелёный бейдж `АКТИВЕН` на подключённом профиле, сохранность активной вкладки и раскрытия диагностики при повороте экрана (`rememberSaveable`), а также быстрый переход к правилам из пустого режима `RULE`.

### Стресс-тестирование
- Добавлен `StressAndRoutingRobolectricTest` и расширен `CoreLogicUnitTest` (MTU, нормализация/приоритеты/CIDR, пресеты, фаззинг VLESS-ссылок, UI Compose).
- Все **144** сгенерированных конфигурации матрицы (`6 транспортов × 3 режима безопасности × GLOBAL/RULE × Per-App × IPv6`) прошли проверку на реальных бинарниках **`Xray 26.11.9`** (48/48, 0 ошибок, 0 предупреждений) и **`sing-box 1.14.7`** (96/96, 0 ошибок, 0 предупреждений).

## 2026-12 (r2) — Исправление прохождения трафика через VPN и обновление ядер

### Исправления прохождения пакетов, DNS и диагностики
- **Обновление ядер с версионным трекингом (`app/build.gradle.kts`)**:
  - `Xray-core` обновлён с `v25.3.6` до **`v26.11.9`** (решена тихая отбраковка `REALITY minClientVer` современными серверами, обновлена обработка XHTTP и исправления SOCKS5 UDP Associate; добавлена загрузка `x86_64` помимо `arm64-v8a`).
  - `sing-box` обновлён с `v1.13.11` до **`v1.14.7`**.
  - Добавлены маркеры версий в `app/.core-versions/`, чтобы устаревшие бинарники и `geoip.dat`/`geosite.dat` автоматически обновлялись при пересборке.
- **`VlessVpnService` и `hev-socks5-tunnel`**:
  - Размер стека задач в `hev_tunnel.yml` увеличен с `24576` до **`86016`** байт (безопасный стандарт 64-битного Android/arm64).
  - Добавлен `tunnel.ipv6: 'fd00:1::1'` в `hev_tunnel.yml` при активной блокировке IPv6, `log-level: 'error'` и потоковое чтение `hev_tunnel.log` в журнал событий и диагностику.
  - Для Android 10+ интерфейс TUN помечается `setMetered(false)`.
  - Добавлена очистка ANSI-кодов из вывода `sing-box` и расширен буфер диагностики до 80 строк.
- **`XrayConfigGenerator`**:
  - Уровень логирования переведён с `warning` на **`info`**, чтобы ошибки рукопожатий XHTTP/Reality и DNS отображались в «Диагностика».
  - Указан явный `"ip": "127.0.0.1"` в `socks-in` для корректного SOCKS5 UDP Associate.
  - Добавлены запасной DoH-сервер `https://8.8.8.8/dns-query`, тегированный `dns-bootstrap` (`https+local://1.1.1.1/dns-query -> direct`) для исключения петли при доменном адресе сервера и актуальный `sockopt.domainStrategy` вместо устаревшего `freedom.domainStrategy`.
- **Полная поддержка `spx` (`spiderX`) и `extra` (XHTTP)**:
  - Добавлены поля `spiderX` и `extra` в `VlessProfile` (миграция Room `v4 -> v5`), `VlessUrlParser`, `EditProfileDialog`/`VpnViewModel` и `XrayConfigGenerator`.
- **`VpnViewModel`**: при сбое тестового запроса `probe-in` после подключения в журнал событий выводится явное предупреждение.

## 2026-12 — Глубокий рефакторинг, отладка, мультиархитектурный Xray и полировка UX

### Сборка и окружение
- Добавлен файл `.env.example` для корректной работы Secrets Gradle Plugin.
- Обновлена задача `downloadXray` в `app/build.gradle.kts` для поддержки мультиархитектурных сборок (`arm64-v8a`, `x86_64`, `armeabi-v7a`, `x86`) при сохранении `Xray-core` исключительно для транспортов `XHTTP`/`SplitHTTP` и `sing-box` для остальных транспортов.
- Исправлена задача `downloadSingBox`: добавлена очистка устаревших директорий `sing-box-*` в `jniLibs`, проверка HTTP-кодов ответа и `includeEmptyDirs = false`.
- Синхронизировано имя корневого проекта `vlessok` в `settings.gradle.kts`, удалён неиспользуемый файл `app/test_maven.gradle`.

### Разрешения и соответствие Google Play
- Удалено чувствительное разрешение `QUERY_ALL_PACKAGES` из `AndroidManifest.xml`.
- Добавлен фильтр `<queries>` с `ACTION_MAIN` / `CATEGORY_LAUNCHER` для безопасного получения списка установленных приложений без лишних разрешений.
- Реализован runtime-запрос `POST_NOTIFICATIONS` для Android 13+ при запуске VPN и управление статусом уведомлений в разделе «Настройки».

### Отладка и надёжность ядра
- **`VlessVpnService`**:
  - Исправлен `waitForLocalProxyReady()` — при таймауте сокета больше не возвращается ложноположительный `proc.isAlive`.
  - Добавлен `destroyCoreProcessSafely()` (плавное завершение с ожиданием до 350 мс и принудительным закрытием), исключающий зависание старых процессов на портах `20808`/`20809`.
  - В диагностику ошибок добавлен список поддерживаемых ABI устройства.
- **`VlessTileService`**: заменён неконтролируемый `CoroutineScope` при клике на управляемый `tileScope` с отменой в `onDestroy()`.
- **`KeystoreManager`**: добавлен потокобезопасный `ConcurrentHashMap`-кэш расшифровки для снижения нагрузки на Android Keystore при рекомпозиции UI и безопасный fallback-логинг для JVM-тестов.
- **`VpnLogger`**: `SimpleDateFormat` заменён на потокобезопасный `DateTimeFormatter`, а буфер переведён на `ArrayDeque` (лимит 500 записей).
- **`RoutingRule.normalize()`**: исправлен порядок обрезки `?`, `#`, `/`, порта и хвостовой точки; добавлена очистка случайных префиксов `geosite:`/`geoip:` при сохранении регистра пакетов приложений.
- **`MainActivity`**: добавлено автообновление статуса разрешения `POST_NOTIFICATIONS` в событии `ON_RESUME` после возврата из системных настроек.
- **`SingBoxConfigGenerator` & `XrayConfigGenerator`**: добавлено запасное `direct`-правило по домену сервера при пустом `serverIp`, фильтрация пустых значений правил, пропуск пустого массива `rule_set` и загрузка `.srs`-наборов через `download_detour: "proxy"`.
- **`VlessVpnService`**: при отсутствии `libxray.so` на не-`arm64` архитектурах выводится подсказка о требовании `arm64-v8a` для XHTTP.
- **`LatencyChecker` & `SubscriptionFetcher`**: унифицирована работа с SOCKS5-туннелем в `openSocks5TunnelSocket()`, при активном VPN пинг меряется строго через туннель (без скрытого отката на прямой TCP), усилена валидация IPv4-октетов `0..255` и добавлен лимит размера подписки (5 МБ).
- **`ProfileDialogs`**: добавлен режим `stream-up` в выбор XHTTP-режимов редактора профилей.
- **`VpnViewModel` & `VlessProfileRepository`**: исправлен автовыбор оставшегося профиля при удалении (`profileRepository.getAllProfiles()`), добавлен лимит параллелизма при пинге всех узлов (`Semaphore(4)`), инлайновые ошибки импорта и полное редактирование всех полей VLESS-профиля.

### Типографика и UX
- Установлены локальные шрифты `Plus Jakarta Sans` и `JetBrains Mono` в `app/src/main/res/font/` и подключены в `Type.kt`.
- Восстановлен выбор действия `ОБХОД` (`ACTION_DIRECT`) на экране «Правила», добавлено уведомление при комбинации белого списка приложений с доменными правилами и кнопка очистки всех правил с подтверждением.
- В `AppPickerDialog` добавлен фильтр «Пользовательские» и пакетная кнопка «Обход».
- На экране «Профили» диалог импорта остаётся открытым при ошибке и показывает её причину инлайново; редактор профиля поддерживает все параметры VLESS/Reality/XHTTP/gRPC/TLS; добавлено подтверждение удаления и бейдж используемого ядра (`Xray` / `sing-box`).
- Убраны тосты при копировании в пользу Snackbar и обеспечены зоны касания `>= 48dp` для ключевых элементов управления.

### Тестирование и документация
- Расширена тестовая база: добавлены `CoreLogicUnitTest` и `UiAndViewModelRobolectricTest` (парсер, нормализация, генераторы конфигов, Keystore, `VpnViewModel`, диалоги и экраны Compose под Robolectric).
- Созданы `README.md` и руководства в `docs/`.
