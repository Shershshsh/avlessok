# Бесшовные обновления и выпуск релизов (`vlessok`)

Этот документ описывает инженерные механизмы, гарантирующие **установку каждой новой версии APK поверх текущей** с полным сохранением пользовательских данных, автоматическим восстановлением VPN и встроенной проверкой обновлений из GitHub Releases.

---

## 1. Почему Android разрешает или блокирует установку поверх

При установке APK поверх существующего приложения Android `PackageManager` проверяет **три жёстких условия**:

1. **Совпадение `applicationId`:** обязан оставаться `com.vlessok.app`.
2. **Совпадение сертификата подписи (APK Signature Scheme v2/v3):** SHA-256 отпечаток сертификата нового APK обязан бит-в-бит совпадать с установленным на устройстве. При несовпадении установка падает с `INSTALL_FAILED_UPDATE_INCOMPATIBLE`.
3. **Неубывающий `versionCode`:** `new.versionCode >= installed.versionCode` (для релизов строго `>`). При откате возникает `INSTALL_FAILED_VERSION_DOWNGRADE`.

---

## 2. Канонический ключ подписи

- Постоянный ключ подписи проекта хранится в AI Studio в файле **`debug.keystore.base64`** (при сборке декодируется в `debug.keystore` и используется в `app/build.gradle.kts`).
- **Важно про GitHub Sync:** AI Studio при синхронизации с GitHub не отправляет файл `debug.keystore.base64` в репозиторий. Поэтому для GitHub Actions этот ключ один раз сохраняется в **GitHub → Settings → Secrets and variables → Actions → `DEBUG_KEYSTORE_BASE64`** (скопировать содержимое `debug.keystore.base64` целиком).
- При наличии `DEBUG_KEYSTORE_BASE64` в GitHub Secrets все APK из AI Studio и все APK из GitHub Releases подписываются **одним и тем же сертификатом** и гарантированно ставятся поверх друг друга.
- **Правило:** `debug.keystore.base64` и блок `signingConfigs` в `app/build.gradle.kts` **запрещено** удалять или изменять.
- Workflow `.github/workflows/release.yml` перед публикацией проверяет `applicationId == "com.vlessok.app"` и сверяет SHA-256 отпечаток сертификата собранного APK (`apksigner verify --print-certs`) с ожидаемым keystore.

---

## 3. Сохранение всех пользовательских данных при обновлении

При обновлении APK поверх Android сохраняет внутренний каталог `/data/data/com.vlessok.app/` и аппаратные ключи Android Keystore. Чтобы обновление никогда не сломало чтение старых данных, действуют следующие механизмы:

### 3.1 Room Database (`vpn_client_database`, `version = 7`)
- `AppDatabase.kt` жёстко фиксирует `.fallbackToDestructiveMigration(false)`.
- Вся цепочка миграций (`MIGRATION_1_2` .. `MIGRATION_6_7`) экспортирована в `AppDatabase.ALL_MIGRATIONS`.
- При изменении схемы разработчик обязан добавить `MIGRATION_N_N1` и покрыть цепочку `v1 -> vN` тестом в `StressAndRoutingRobolectricTest.kt`.
- **Cloud Backup / Cross-Device Transfer (`backup_rules.xml`, `data_extraction_rules.xml`):** файлы `vpn_client_database`, `vpn_client_database-wal` и `vpn_client_database-shm` исключены из облачного бэкапа и переноса на другое устройство, потому что секреты в таблице `vless_profiles` зашифрованы через Android Keystore (`VlessVpnKeyAlias`), который не переносится между устройствами. На локальное обновление APK поверх на том же устройстве эти правила не влияют.

### 3.2 DataStore Preferences (`vless_settings`)
- Файл `vless_settings` в `VlessPreferencesRepository.kt` обратно совместим: новые ключи всегда имеют дефолтные значения:
  - `was_vpn_active: Boolean = false`
  - `last_known_version_code: Int = 0`
  - `last_update_check_ms: Long = 0L`
  - `dismissed_update_tag: String = ""`
- `resetToDefaults()` очищает только пользовательские тумблеры (`routing_mode`, `auto_connect_on_boot`, `dismissed_update_tag`), не трогая `was_vpn_active`, `last_known_version_code` и `last_update_check_ms`.

### 3.3 Автовосстановление VPN после `ACTION_MY_PACKAGE_REPLACED`
Во время установки APK поверх Android принудительно останавливает процесс приложения (включая работающий `VlessVpnService`), а сразу после завершения установки доставляет `Intent.ACTION_MY_PACKAGE_REPLACED` в `BootReceiver`:

1. **До обновления:** `VlessVpnService` записывает `wasVpnActive = true` при переходе в `CONNECTED`. Флаг сбрасывается в `false` **только** при осознанной остановке (`user_stop`), отзыве VPN-прав (`revoked`) или фатальной ошибке (`error_*`). При убийстве процесса системой флаг остаётся `true`.
2. **После обновления (`BootReceiver`):**
   - Удаляет устаревшие не-app правила (`cleanupLegacyNonAppRules()`).
   - Удаляет временные конфиги старой версии (`singbox_config.json`, `xray_config.json`, `hev_tunnel.yml`) из `filesDir`.
   - Обновляет `lastKnownVersionCode` и отправляет диагностическое событие `app_upgraded` (`trigger = my_package_replaced`) с количеством сохранённых профилей.
   - Если `wasVpnActive == true || autoConnectOnBoot == true`, есть разрешение `VpnService.prepare(context) == null` и выбран профиль — автоматически запускает `VlessVpnService`.
   - Если Android 14/15 заблокирует фоновый старт Foreground Service, `BootReceiver` перехватывает исключение и публикует уведомление быстрого переподключения (`VpnNotificationHelper.postReconnectPromptNotification`).
3. **Запасной трекинг при открытии UI:** если `MY_PACKAGE_REPLACED` был отложен OEM-прошивкой, `VpnViewModel.init` всё равно обнаружит переход `lastKnownVersionCode in 1 until BuildConfig.VERSION_CODE`, залогирует апгрейд и обновит `lastKnownVersionCode`.

---

## 4. Встроенная проверка обновлений из GitHub Releases

### Как это работает
- Реализовано в `com.example.network.AppUpdateChecker` и подключено к `VpnViewModel`.
- Источник репозитория: `BuildConfig.GITHUB_REPO` (формат `owner/repo`).
  - В GitHub Actions (`ci.yml`, `release.yml`) значение инжектируется автоматически: `GITHUB_REPO=${{ github.repository }}`.
  - В AI Studio значение можно задать вручную через панель Secrets (`GITHUB_REPO`).
  - Если переменная не задана или равна плейсхолдеру `GITHUB_REPO_DEFAULT_VALUE`, клиент корректно переходит в состояние `UpdateUiState.NotConfigured` без сетевых ошибок.
- **Троттлинг:** при запуске приложения `VpnViewModel` выполняет тихую проверку не чаще **1 раза в 6 часов** (`lastUpdateCheckMs`).
- **Ручная проверка:** в разделе **Настройки → Обновление приложения** доступна кнопка «Проверить обновления».
- **Алгоритм выбора APK (`AppUpdateChecker.parseReleaseJson`):**
  1. Игнорирует `draft == true`.
  2. Сравнивает `tag_name` с `BuildConfig.VERSION_NAME` через строгий SemVer (`compareSemVer`: стабильный релиз `1.3.1` > пре-релиз `1.3.1-rc1`).
  3. Среди `assets` выбирает лучший `.apk` с `https://` URL (приоритет: `universal` + `release` → `universal` → `release` → первый `.apk`), иначе fallback на `html_url` релиза.
- **Соответствие Google Play Policy:** приложение **не** запрашивает `REQUEST_INSTALL_PACKAGES` и **не** скачивает APK внутри своего процесса. При нажатии «Скачать» открывается `Intent(Intent.ACTION_VIEW, Uri.parse(downloadUrl))` — загрузку и установку поверх выполняет системный браузер и PackageInstaller Android.

---

## 5. Пошаговая процедура выпуска нового релиза

1. Поднять `versionCode` (+1) и `versionName` (`X.Y.Z`) в `app/build.gradle.kts`.
2. Если менялись Room `@Entity`: добавить `Migration`, внести в `AppDatabase.ALL_MIGRATIONS`, обновить `v1 -> vN` тест.
3. Обновить `docs/changelog.md`.
4. Локально прогнать тесты:
   ```bash
   ./gradlew :app:testDebugUnitTest
   ```
5. Отправить изменения в `main` (через GitHub Sync в AI Studio или `git push origin main`). Workflow `.github/workflows/release.yml` автоматически сравнит `v<versionName>` с существующими тегами в репозитории: если такого тега ещё нет, сразу соберёт и опубликует релиз; если тег уже существует, завершится за ~3 секунды без лишней сборки. (Также доступны ручной запуск `workflow_dispatch` и пуш тега `v*`.)
6. GitHub Actions (`.github/workflows/release.yml`) автоматически:
   - проверит `applicationId` и наличие `debug.keystore.base64`;
   - инжектирует `GITHUB_REPO` и `APPMETRICA_API_KEY`;
   - прогонит unit/Robolectric тесты;
   - соберёт release APK и проверит совпадение SHA-256 отпечатка сертификата;
   - создаст GitHub Release с прикреплённым `.apk` и `SHA256SUMS.txt`.

---

## 6. Диагностика проблем установки

| Ошибка установщика Android | Причина | Решение |
|---|---|---|
| `INSTALL_FAILED_UPDATE_INCOMPATIBLE` | Новый APK подписан другим сертификатом (отличным от `debug.keystore.base64`) | Проверить `SHA-256` сертификата (`keytool -printcert -jarfile app.apk`), пересобрать с каноническим `debug.keystore.base64` |
| `INSTALL_FAILED_VERSION_DOWNGRADE` | `versionCode` нового APK меньше установленного | Увеличить `versionCode` в `app/build.gradle.kts` |
| Пропали данные после обновления | Ошибка в Room-миграции или случайно включён `fallbackToDestructiveMigration(true)` | Проверить `AppDatabase.ALL_MIGRATIONS` и прогнать `StressAndRoutingRobolectricTest` |
| Устройство не видит обновление в UI | Сборка сделана без `GITHUB_REPO` или последний релиз отмечен как Draft / Pre-release | Убедиться, что APK собран через `release.yml` (или задан Secret `GITHUB_REPO`) и релиз опубликован (не Draft) |
