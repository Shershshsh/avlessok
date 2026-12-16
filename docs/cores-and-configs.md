# Ядра проксирования и генерация конфигураций

## Выбор ядра по протоколу и транспорту

| Протокол / транспорт профиля | Используемое ядро | Нативный бинарник | Генератор конфига |
|---|---|---|---|
| **VLESS** `xhttp`, `splithttp` или с `pqv` / нестандартным `encryption` | **Xray-core** `v26.11.9` | `libxray.so` | `XrayConfigGenerator` |
| **Hysteria 2** (`hysteria2://`, `hy2://`, QUIC) | **sing-box** `v1.14.8` | `libsing-box.so` | `SingBoxConfigGenerator` |
| **VLESS** `tcp`, `ws`, `grpc`, `httpupgrade` | **sing-box** `v1.14.8` | `libsing-box.so` | `SingBoxConfigGenerator` |

Выбор ядра выполняется единым флагом `VlessProfile.usesXrayCore`:
- `XHTTP` (`splithttp`), а также постквантовые параметры **Xray 26** (`pqv` → `realitySettings.mldsa65Verify`, нестандартный `users[0].encryption`) автоматически запускаются через `Xray-core v26.11.9` с переменной `XRAY_LOCATION_ASSET` на каталог `geoip.dat` / `geosite.dat`.
- **Hysteria 2** и стандартные транспорты VLESS работают через `sing-box v1.14.8`.

### Особенности генерации Hysteria 2 (`SingBoxConfigGenerator`)

- Исходящий блок `type: "hysteria2"` включает `server`, `password`, и `tls` (без `utls`, так как QUIC не использует TCP-отпечатки uTLS).
- **Port Hopping (`mport`)**: диапазоны вида `20000-50000` или `20000-30000,40000` преобразуются функцией `formatSingBoxServerPorts()` в формат `sing-box` (`["20000:50000"]`) с `hop_interval: "30s"`. При наличии `server_ports` поле `server_port` опускается (взаимоисключающие поля схемы `sing-box`).
- **Обфускация Salamander**: при `obfsType == "salamander"` и непустом пароле добавляется блок `obfs: { "type": "salamander", "password": "..." }`.
- **Полоса пропускания**: при положительных `upMbps` / `downMbps` передаются `up_mbps` / `down_mbps`.

## Локальные порты (Inbounds) и tun2socks

Оба генератора поднимают два локальных интерфейса на `127.0.0.1`:

1. **`20808`** (`socks-in` с явным `"ip": "127.0.0.1"` и `"sniffing": { "routeOnly": true }` / `mixed-in`): принимает весь трафик из TUN через `hevtunnel` (`hev-socks5-tunnel`).
2. **`20809`** (`probe-in`, SOCKS5): стоит первым правилом маршрутизации (индекс 0) и всегда направляется в `proxy` (даже в режиме `RULE`). Используется экраном «Обзор» (`LatencyChecker`) для замера реального сквозного пинга до `cp.cloudflare.com` и определения внешнего Exit IP через туннель.

Конфигурация моста `hev_tunnel.yml` для 64-разрядного Android использует безопасный размер стека `task-stack-size: 86016`, динамический `tunnel.mtu` (синхронизированный с `VpnService.Builder.setMtu()` через `MtuDetector`: автоопределение `LinkProperties.mtu - 80` в пределах `1280..1500` или ручное значение), `log-level: 'error'` с выводом в `hev_tunnel.log` (читается в «Журнал событий» и «Диагностику»), адрес `ipv4: '172.19.0.1'` и `ipv6: 'fd00:1::1'` при активном `blockIpv6`.

## Режимы маршрутизации

### `GLOBAL`
- Весь трафик устройства (за исключением собственного пакета `com.vlessok.app`, локальных подсетей LAN и адреса самого VPN-сервера) уходит в `proxy`.
- Если включена DNS-защита:
  - в `Xray-core` задаётся верхнеуровневый тег `dns.tag = "dns-remote"` (что исключает утечку в случайный системный тег `xray.system.<uuid>`), а маршрутизация разделена по портам: `dns-remote` на порт `443` (DoH `1.1.1.1` / `8.8.8.8`) идёт в `proxy`, а порт `53` (резервный локальный DNS базовой сети) — в `direct`;
  - в `sing-box` удалённые DoH-запросы идут через `dns-remote` (`detour: "proxy"`), а если домен сервера заранее разрешён в `serverIp`, исходящий `proxy` привязывается к `domain_resolver: "hosts-dns"` для мгновенного разрешения без петли.

### `RULE` (Раздельное туннелирование)
1. **Доменные, IP/CIDR и Geo-правила (`DOMAIN`, `GEOSITE`, `GEOIP`)**:
   - Перед генерацией конфига правила сортируются по детерминированному приоритету (`RoutingRule.sortByPrecedence`): сначала точные домены и IP/CIDR (`BLOCK` → `DIRECT` → `PROXY`), затем `GEOSITE` (`BLOCK` → `PROXY` → `DIRECT`), затем `GEOIP`.
   - Поддерживаются wildcard-шаблоны (`*.example.com` нормализуется в суффикс `example.com`) и IP/CIDR (`185.60.216.0/22`, `8.8.4.4`), которые автоматически направляются в `ip`/`ip_cidr` и не попадают в DNS-списки доменов.
   - Несовпавший трафик по умолчанию идёт в `direct` (`route.final = "direct"`).
   - В `sing-box` массивы `rule_set` подключаются только при наличии реальных `GEOSITE`/`GEOIP`-правил, а скачивание `.srs`-баз идёт через `download_detour: "proxy"`, чтобы блокировки провайдера не срывали загрузку с GitHub.
   - В `Xray-core` правила `geosite:`/`geoip:` добавляются только при наличии `geoip.dat` и `geosite.dat` (`hasGeoAssets = true`), которые обновляются автоматически при смене версии APK (`.asset_stamp`).
2. **Пресеты сервисов и правила приложений (`PROCESS` / Per-App VPN)**:
   - Сервисные пресеты (**Gemini / Google AI**, **ChatGPT / AI**, **Telegram**, **YouTube**, **Discord**, **Instagram**, **TikTok и X**) работают строго по доменам и IP/CIDR (`candidatePackages = emptyList()`, устаревшие пакеты вынесены в `legacyPackages` для чистого удаления при выключении). В частности, пресет **Gemini / Google AI** включает веб-домены (`gemini.google.com`, `aistudio.google.com`) и мобильные бэкенды Android-клиента (`robinfrontend-pa.googleapis.com`, `generativelanguage.googleapis.com`, `alkalimakersuite-pa.clients6.google.com`, `play.googleapis.com`, `accounts.google.com` и др.), не блокируя браузеры и другие приложения.
   - Android OS применяет правила приложений (`TYPE_PROCESS`) до попадания пакетов в `tun2socks` (внутри `VlessVpnService.establishTun()`):
     - Учитываются только **реально установленные** приложения (`isPackageInstalled`): если в правилах остались удалённые пакеты, `VlessVpnService` автоматически откатывается в доменный режим `RULE` с обязательным исключением собственного пакета `addDisallowedApplication(packageName)`, что исключает самозамыкание TUN.
     - При наличии выбранных приложений `ACTION_PROXY` список расширяется через **`AppDependencyResolver`**: например, выбор Gemini (`com.google.android.apps.bard`) автоматически добавляет установленные пакеты-компаньоны (`com.google.android.googlequicksearchbox`, `com.google.android.gms`, `com.google.android.gsf`, `com.google.android.webview`) в `Builder.addAllowedApplication(pkg)`, чтобы запросы авторизации, Play Integrity и Assistant API не уходили в обход VPN.
     - Внутри ядра при активном белом списке приложений `final` переключается на `proxy`, при этом доменные правила `RULE` продолжают фильтровать трафик (например, блокировку рекламы).

## Защита от петель маршрутизации и утечек

- **Предотвращение петли до сервера VPN**:
  - На уровне ОС (Android 13+): `addRouteExcludeAddress(serverIp)` исключает IP-адрес сервера из TUN.
  - На уровне ядра: если DNS разрешил `serverIp`, добавляется правило `direct` для `/32` (или `/128`); если разрешение DNS до запуска не удалось, добавляется запасное правило `direct` по домену (`domain: [profile.server]` в `sing-box`, `full:${profile.server}` в `Xray-core`).
  - В `Xray-core` на исходящем `freedom` (`direct`) используется актуальный `sockopt.domainStrategy` вместо устаревшего поля `settings.domainStrategy`.
- **Защита от утечки IPv6 (`blockIpv6 = true`)**:
  - TUN перехватывает весь IPv6-трафик (`fd00:1::1/126` + маршрут `::/0`), а `hev_tunnel.yml` задаёт `tunnel.ipv6: 'fd00:1::1'`.
  - Внутри ядра `sing-box` использует стратегию `ipv4_only` и правило `ip_version: 6` с `action: "reject"`; `Xray-core` использует `queryStrategy: UseIPv4` и правило `::/0 -> block`.
- **Защита от утечки DNS (`dnsLeakProtection = true`)**:
  - DNS-пакеты из TUN перехватываются модулем DNS внутри ядра (`hijack-dns` / `dns-out`) и разрешаются через защищённый HTTPS DNS поверх VPN-туннеля для проксируемых доменов или всего трафика.
