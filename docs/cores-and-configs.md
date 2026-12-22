# Нативные ядра, генерация конфигов и Per-App VPN (`vlessok`)

Документ описывает выбор VPN-ядра, структуру генерируемых конфигураций и механику маршрутизации пакетов на Android.

---

## 1. Нативные бинарники (64-bit: `arm64-v8a`, `x86_64`)

| Бинарник | Версия | Роль |
|---|---|---|
| `libxray.so` | **Xray-core `v26.11.9`** | Все профили **`VLESS`** (`tcp`, `xhttp`/`splithttp`, `grpc`, `ws`, `httpupgrade`; `reality`, `tls`, `none`; `xtls-rprx-vision`, `encryption`, `pqv` / `mldsa65Verify`). |
| `libsingbox.so` | **sing-box `v1.14.8`** | Все профили **`Hysteria 2`** (`hysteria2://`, `hy2://`; QUIC TLS, обфускация Salamander, Port Hopping `mport`, ограничения `upMbps`/`downMbps`). |
| `libhev_socks5_tunnel.so` | **hev-socks5-tunnel** | Проброс файлового дескриптора Android TUN (`tunFd`) в локальный SOCKS5-сервер ядра (`127.0.0.1:20808`) с размером стека задач `86016` байт. |

Бинарники автоматически загружаются и проверяются (SHA-256 + маркер версии в `app/.core-versions/`) задачами Gradle `downloadXray` и `downloadSingBox` в `app/build.gradle.kts`.

---

## 2. Локальные порты и TUN-интерфейс

| Порт / интерфейс | Назначение |
|---|---|
| `127.0.0.1:20808` (`socks-in`) | Основной SOCKS5-вход ядра для `hev-socks5-tunnel` (TCP + UDP Associate). |
| `127.0.0.1:20809` (`probe-in`) | Выделенный SOCKS5-вход для измерения пинга через туннель (`LatencyChecker`), определения Exit IP и fallback-загрузки подписок. |
| TUN IPv4 `172.19.0.1/30` | Виртуальный интерфейс `VpnService.Builder`. |
| TUN IPv6 `fd00:1::1/126` | Захватывает и отклоняет IPv6-трафик при активной защите от IPv6-утечек. |
| MTU `1280..1500` | Рассчитывается автоматически через `MtuDetector` (физический MTU интерфейса минус 80 байт оверхеда, с мониторингом смены сети через `ConnectivityManager.NetworkCallback`). |

---

## 3. Чистая Per-App маршрутизация (`RULE` vs `GLOBAL`)

### Почему домены и Per-App не совмещаются
На Android `VpnService.Builder.addAllowedApplication(pkg)` действует **в ядре ОС** до доставки пакетов в TUN:
- Если задан хотя бы один пакет в `addAllowedApplication`, ядро Android отправляет в TUN трафик **только** этих приложений.
- Трафик всех остальных приложений (например, браузера) никогда не попадает в TUN и не доходит до Xray/sing-box — поэтому доменные правила внутри конфига ядра для невыбранных приложений физически не могут сработать.

Чтобы полностью исключить путаницу и «мёртвые» правила, начиная с **`v1.3.0`** в `vlessok` оставлена чистая, предсказуемая модель:

1. **Режим `RULE` («Приложения»):**
   - Пользователь выбирает конкретные приложения на вкладке **«Приложения»** (вручную или пресетами).
   - `AppDependencyResolver` автоматически добавляет установленные системные companion-пакеты, необходимые для работы выбранного приложения (например, при выборе `Gemini` / `com.google.android.apps.bard` подключаются `com.google.android.googlequicksearchbox`, `com.google.android.gms`, `com.google.android.gsf`, `com.google.android.webview`).
   - Все пакеты из итогового списка передаются в `VpnService.Builder.addAllowedApplication(pkg)`.
   - Пакет `com.vlessok.app` **всегда** исключён из списка, чтобы избежать самозамыкания туннеля.
   - Внутри ядра весь трафик, дошедший до TUN, направляется напрямую в `proxy` (за исключением адреса самого VPN-сервера `direct` и приватных подсетей).
   - Если в режиме `RULE` список приложений пуст, интерфейс не перехватывает приложения (и на Dashboard отображается подсказка).
2. **Режим `GLOBAL` («Весь трафик»):**
   - Вызывается `VpnService.Builder.addDisallowedApplication("com.vlessok.app")`.
   - Весь трафик всех остальных приложений устройства направляется через туннель `proxy`.

---

## 4. Пресеты приложений (`RulePresetEngine.kt`)

Пресеты на вкладке «Приложения» работают поверх установленных на устройстве пакетов:
- При включении пресета `InstalledAppsLoader.resolveInstalledPackageSet(...)` проверяет все `candidatePackages` пресета не только по списку лаунчерных иконок, но и прямым запросом `PackageManager.getPackageInfo(...)` (важно для системных и companion-пакетов Google/Gemini, перечисленных в `<queries>` в `AndroidManifest.xml`).
- Например, пресет **Gemini** автоматически находит и включает `com.google.android.apps.bard` вместе с системными Google-зависимостями, если они установлены.

---

## 5. Ключевые инварианты генераторов конфигов

### `XrayConfigGenerator.kt` (VLESS)
- `dns.tag = "dns-remote"`, DoH-серверы (`https://1.1.1.1/dns-query`, `https://8.8.8.8/dns-query`) маршрутизируются через `proxy` (порт 443), bootstrap-резолвинг адреса сервера идёт в `direct` (исключает петлю при доменном `profile.server`).
- `sniffing.routeOnly = true` (сохраняет исходный destination IP при корректном SNI/HTTP-сниффинге).
- Поддержка Xray 26: `realitySettings.mldsa65Verify` (`pqv`), VLESS `encryption`, XHTTP `mode`, `extra`, `spiderX`.
- `probe-in` (`20809`) всегда идёт первым правилом в `proxy` для точного измерения задержки через туннель.

### `SingBoxConfigGenerator.kt` (Hysteria 2)
- `hysteria2` outbound с нативным QUIC TLS (без `utls`), поддержкой `obfs: { type: "salamander", password: ... }`, `up_mbps`/`down_mbps`, а также конвертацией `mport` в массив `server_ports` + `hop_interval: "30s"`.
- Выделенный `hosts-dns` привязан к `proxy.domain_resolver` для резолвинга адреса сервера без петли.
- `action: "reject"` для IPv6 при включённой защите от утечек.

---

## 6. Мониторинг здоровья туннеля (`TunnelHealthMonitor`)

- Потоково анализирует `stdout`/`stderr` активного ядра.
- Распознаёт критические ошибки рукопожатия (`REALITY`, `TLS`, `authentication failed`, `connection refused`, `i/o timeout`) и выставляет `TunnelHealthWarning` на главном экране с кнопками **«Переподключить»** и **«Диагностика»**.
- Автоматически снимает предупреждение при успешном пинге через `probe-in` или определении Exit IP.
