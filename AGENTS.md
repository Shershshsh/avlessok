# AGENTS.md — Правила разработки и поддержки проекта `vlessok`

Этот документ — **нормативный свод правил** для AI-агентов и разработчиков, работающих с кодовой базой `vlessok` (`com.vlessok.app`). Любое изменение кода, схемы БД, конфигурации сборки или CI/CD **обязано** соблюдать перечисленные ниже инварианты.

---

## 1. Неприкосновенные инварианты бесшовного обновления (CRITICAL)

Пользовательские устройства обновляются **поверх установленного APK** без удаления приложения и с полным сохранением профилей, подписок, выбранных приложений, настроек и активного состояния VPN.

| Инвариант | Текущее значение | Запрещено |
|---|---|---|
| `applicationId` | `com.vlessok.app` (`app/build.gradle.kts`) | Менять, добавлять `applicationIdSuffix` или `productFlavors` |
| Ключ подписи | `debug.keystore.base64` (в AI Studio) + GitHub Secret `DEBUG_KEYSTORE_BASE64` (в Actions, т.к. синк AI Studio не пушит `*.keystore*`) | Изменять, перегенерировать, удалять `debug.keystore.base64`, `debug.keystore` или секцию `signingConfigs` в `app/build.gradle.kts` |
| Версионирование | `versionCode` строго монотонно возрастает (`6` для `v1.3.1`) | Понижать или дублировать `versionCode` между релизами |
| Имя Room БД | `"vpn_client_database"` (`AppDatabase.kt`) | Переименовывать файл БД или включать `fallbackToDestructiveMigration(true)` |
| Имя DataStore | `"vless_settings"` (`VlessPreferencesRepository.kt`) | Переименовывать файл DataStore или удалять существующие ключи без миграции |
| Keystore alias | `"VlessVpnKeyAlias"` (`CryptoHelper.kt`) | Переименовывать alias или менять алгоритм/формат шифрования без обратной расшифровки |

> **Последствие нарушения:** Android PackageInstaller вернёт `INSTALL_FAILED_UPDATE_INCOMPATIBLE` (при смене подписи) или `INSTALL_FAILED_VERSION_DOWNGRADE` (при откате `versionCode`), либо пользователь потеряет все сохранённые VLESS/Hysteria 2 ключи.

---

## 2. Правила работы с базой данных Room и миграциями

1. Текущая версия схемы: **`version = 7`** (`AppDatabase.kt`).
2. `fallbackToDestructiveMigration(false)` — **обязательно** и никогда не должно переключаться в `true`.
3. Все миграции регистрируются централизованно в массиве `AppDatabase.ALL_MIGRATIONS` (`MIGRATION_1_2` .. `MIGRATION_6_7`).
4. При любом изменении `@Entity` (`VlessProfile`, `RoutingRule`, `Subscription`):
   - Увеличить `version` в `@Database(...)` ровно на `+1`.
   - Добавить объект `MIGRATION_N_N1 = object : Migration(N, N+1)` с безопасным SQL (`ALTER TABLE ... ADD COLUMN ... NOT NULL DEFAULT ...` или `CREATE TABLE IF NOT EXISTS ...`).
   - Добавить новую миграцию в `AppDatabase.ALL_MIGRATIONS`.
   - Обновить end-to-end тест цепочки миграций `v1 -> vN` в `StressAndRoutingRobolectricTest.kt` и убедиться, что `./gradlew :app:testDebugUnitTest` зелёный.
5. **Резервное копирование (`backup_rules.xml`, `data_extraction_rules.xml`):** файл `vpn_client_database` (`-wal`, `-shm`) намеренно исключён из облачного бэкапа и cross-device transfer, так как ключи Android Keystore (`VlessVpnKeyAlias`) аппаратно привязаны к конкретному устройству и не переносятся. При локальном обновлении APK поверх данные **не затрагиваются** и сохраняются полностью.

---

## 3. Архитектура маршрутизации (Pure Per-App VPN)

`vlessok` использует **исключительно поприложенную маршрутизацию (Per-App VPN)** и глобальный режим:

- **`RULE` (режим «Приложения», по умолчанию):**
  - В `VlessVpnService` через `VpnService.Builder.addAllowedApplication(pkg)` в TUN-интерфейс попадают **только** выбранные пользователем приложения (`RoutingRule.TYPE_PROCESS` + `ACTION_PROXY`).
  - Сам пакет `com.vlessok.app` **никогда** не добавляется в `addAllowedApplication` (защита от routing loop).
  - Если в режиме `RULE` не выбрано ни одного приложения, VPN-интерфейс не перехватывает трафик других приложений (показывается подсказка на главном экране).
- **`GLOBAL` (режим «Весь трафик»):**
  - Вызывается `addDisallowedApplication(packageName)` для самоисключения `com.vlessok.app`, весь остальной трафик устройства идёт в туннель.
- **Почему в клиенте НЕТ доменных/IP-правил одновременно с Per-App:**
  - `VpnService.Builder.addAllowedApplication()` работает на уровне ядра Android до попадания пакетов в TUN. Если приложение не в списке `allowed`, его трафик вообще не видит локальный прокси — поэтому доменные правила для других приложений физически не могут сработать.
  - При старте (`VpnViewModel.init` и `BootReceiver` на `ACTION_MY_PACKAGE_REPLACED`) устаревшие доменные/IP/geosite правила (`TYPE_DOMAIN`, `TYPE_IP`, `TYPE_GEOSITE`) автоматически удаляются вызовом `RoutingRuleRepository.cleanupLegacyNonAppRules()`.
- **Пресеты приложений (`RulePresetEngine.kt`):**
  - Пресет `GEMINI` включает companion-пакеты (`com.google.android.apps.bard`, `com.google.android.googlequicksearchbox` и др.), проверяя их наличие через `InstalledAppsLoader.resolveInstalledPackageSet(...)` (с прямым fallback `PackageManager.getPackageInfo` для системных/нелаунчерных пакетов).

---

## 4. Двухъядерный VPN-движок

- **Xray-core (`libxray.so`, v26.11.9):** используется для `VLESS` (TCP/XHTTP/gRPC/WS + Reality / TLS / Vision / `encryption` / `pqv`). Генерируется `XrayConfigGenerator.kt`.
- **sing-box (`libsingbox.so`, v1.14.8):** используется для `Hysteria 2` (`hysteria2://`, `hy2://`, QUIC + Salamander + `mport`). Генерируется `SingBoxConfigGenerator.kt`.
- **TUN-мост (`libhev_socks5_tunnel.so`):** прокидывает файловый дескриптор TUN в локальный SOCKS5-порт ядра.
- **Обязательные защиты:**
  - DNS Leak protection (жёстко включена).
  - IPv6 blocking (жёстко включена).
  - Автоопределение MTU (`MtuDetector.AUTO_MTU`).
  - Автовосстановление туннеля после бесшовного обновления: `VlessVpnService` сохраняет `wasVpnActive = true` при `CONNECTED` и сбрасывает в `false` **только** при явном `user_stop`, `revoked` или `error_*` (при убийстве процесса ОС во время установки APK поверх флаг остаётся `true`, и `BootReceiver` на `ACTION_MY_PACKAGE_REPLACED` поднимает VPN обратно или показывает уведомление быстрого запуска на Android 14/15).

---

## 5. Телеметрия и приватность (Yandex AppMetrica)

- Модуль: `com.example.telemetry.AppTelemetry` + SDK `io.appmetrica.analytics:analytics:8.6.0`.
- Аналитика работает анонимно и всегда включена (без UI-переключателя), при наличии валидного `BuildConfig.APPMETRICA_API_KEY`.
- **Строгие правила приватности (NEVER VIOLATE):**
  - Перед отправкой любая строка лога/ошибки **обязана** проходить через `DiagnosticReportBuilder.redactSensitiveText(...)` и `AppTelemetry.sanitizeMessage(...)`.
  - В телеметрию **запрещено** отправлять: UUID, пароли (`auth`, `obfs-password`), Reality `pbk`/`sid`/`pqv`, реальные IP-адреса серверов и пользователей, домены прокси-серверов, URL подписок.
  - Все секреты хранятся в AI Studio Secrets / GitHub Secrets и прокидываются через `BuildConfig` (файл `.env.example` содержит **непустые** плейсхолдеры `*_DEFAULT_VALUE` — пустые значения ломают генерацию `BuildConfig.java` плагином Secrets Gradle Plugin!).

---

## 6. Автопроверка обновлений и Google Play Policy

- Проверка обновлений реализована в `AppUpdateChecker.kt` через `GET https://api.github.com/repos/<GITHUB_REPO>/releases/latest`.
- `GITHUB_REPO` автоматически инжектируется в `.env` в GitHub Actions (`${{ github.repository }}`).
- **Запреты Google Play Policy (MANDATORY):**
  - **НЕ добавлять** `REQUEST_INSTALL_PACKAGES` в `AndroidManifest.xml`.
  - **НЕ скачивать** и **НЕ запускать** `.apk` внутри процесса приложения (запрет Dynamic Code Loading).
  - Скачивание обновления всегда передаётся в системный браузер/загрузчик через `Intent(Intent.ACTION_VIEW, Uri.parse(url))`.
  - Не запрашивать `READ_EXTERNAL_STORAGE` / `READ_MEDIA_*`.

---

## 7. Дизайн-система и доступность (Airy Pastel Minimalism)

- Тема: **Airy Pastel Minimalism (Soft Blush & Pale Cloud Lilac, Material Design 3)** — централизована в `ui/theme/Color.kt`, `Theme.kt`, `Type.kt`.
- **Запрещено** хардкодить HEX-цвета в Composable-функциях — использовать только `MaterialTheme.colorScheme` и токены из `Theme.kt`.
- Ключевая палитра:
  - Фон: `#FFF7FB`, карточки: `#FFFFFF`, мягкие контейнеры: `#FFF0F7` / `#FFE2F0`, облачно-лиловые акценты: `#F3ECFF`, деликатные обводки: `#F0C6DC` (`elevation = 0.dp`).
  - Основной текст: `#3A1A2E`, вторичный: `#6B4860`, основной акцент: `#C93D7E`, вторичный акцент: `#8355D6`, семантические: `#137A5C` (успех/входящий) и `#C22D5E` (ошибка/исходящий).
- Шрифт: локально вшитый `Manrope` (`res/font/`), табличные цифры `TabularNumberTextStyle` (`tnum`) для всех числовых показателей (скорость, трафик, пинг, версия).
- **Доступность (48dp rule):** все кликабельные элементы (кнопки, чипы, `IconButton`, карточки) обязаны иметь область нажатия не менее `48.dp × 48.dp`. Не навешивать `.size(< 48.dp)` на `IconButton`. Все ключевые интерактивные элементы обязаны иметь `Modifier.testTag("snake_case")`.

---

## 8. Сборка, тестирование и чек-лист релиза

### Команды
- Сборка debug APK: `./gradlew :app:assembleDebug`
- Сборка release APK: `./gradlew :app:assembleRelease`
- Все локальные unit + Robolectric тесты: `./gradlew :app:testDebugUnitTest`
- **Запрещено:** запускать `./gradlew clean` без крайней необходимости, создавать `local.properties`, использовать `adb` или писать `androidTest/`.

### Чек-лист перед новым релизом (тег `vX.Y.Z`)
1. Поднять `versionCode` строго на `+1` и обновить `versionName` в `app/build.gradle.kts`.
2. Если менялась Room-схема — добавить `Migration`, включить в `AppDatabase.ALL_MIGRATIONS`, обновить тест миграций `v1 -> vN`.
3. Обновить `docs/changelog.md`.
4. Проверить, что `debug.keystore.base64` не изменён и `applicationId` остался `com.vlessok.app`.
5. Прогнать `./gradlew :app:testDebugUnitTest` — все тесты должны пройти (100% pass).
6. Отправить изменения в ветку `main` — workflow `.github/workflows/release.yml` сам обнаружит новую версию `vX.Y.Z` (если такого тега ещё нет), проверит подпись APK, соберёт релиз и опубликует APK + `SHA256SUMS.txt` в GitHub Releases (после чего клиенты автоматически увидят обновление).
