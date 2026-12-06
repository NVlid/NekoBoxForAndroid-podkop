# Перенос NekoBox for Android на sing-box-extended

[Русская версия](#русская-версия) · [English version](#english-version)

## Русская версия

В ветке `feature/dnscat2-sshuttle` (NekoBox 1.6) используется **sing-box-extended** от shtorm-7:

| | upstream NekoBox (main) | этот форк |
|---|---|---|
| Исходный код ядра | `MatsuriDayo/sing-box` @ `aed32ee` (1.12.19-neko-1) | `shtorm-7/sing-box-extended` @ `ec8956ae` (`v1.14.6-extended-2.7.4`) |
| Возможности ядра в Android-сборке | Стандартный sing-box + хуки nekoutils | XHTTP, VLESS Encryption, группа `fallback`, хуки nekoutils, встроенные адаптеры dnscat2, sshuttle и AmneziaWG |
| Приложение | VLESS ws/grpc/http/httpupgrade/quic | + **xhttp** (mode/host/path/Xray `extra` JSON), + ключ **VLESS Encryption** для каждого профиля |

> **Использование нейросети.** Нейросеть применялась при анализе и переносе кода, поиске несовместимостей, исправлении ошибок и подготовке документации. Изменения проверялись сборками проекта. Нейросеть не входит в состав приложения и не используется во время его работы.

### Структура изменений

#### 1. Исходный код ядра и патчи — `buildScript/lib/core/`

- `get_source_env.sh` фиксирует коммит и строку версии ядра (`CORE_VERSION`). Она передаётся компоновщику при сборке AAR; приложение показывает `1.14.6-extended-2.7.4-neko`.
- `get_source.sh` загружает ядро в соседний каталог `sing-box-extended`, переключается на зафиксированный коммит и применяет патчи из `buildScript/lib/core/patches/`.
- `patches/0001-0003-*.patch` восстанавливают пакет `nekoutils`, который присутствовал в форке MatsuriDayo на версии 1.12 и необходим libcore:

   - `GetGeoIPHeadlessRules` / `GetGeoSiteHeadlessRules` поддерживают ранее установленные локальные базы `geoip:` / `geosite:` через `route/rule/rule_set_local.go`. В APK эти базы не входят; для стандартных правил без локальных данных генератор использует удалённые SRS;
  - `Selector_OnProxySelected` — сообщает приложению об изменении selector; интеграция находится в `protocol/group/selector.go`.

- Патч `0004` требует доверенный ключ сервера при подключении по SSH. Патч `0005` позволяет существующим XHTTP-профилям использовать стандартный диапазон padding без явного `x_padding_bytes`.
- Патч `0006` оставляет сброс соединений на уровне приложения, а ядро получает доступность сети и имя интерфейса от Android. Патч `0007` сохраняет поддержку трёх байтов `reserved` в настройках пира WireGuard.

#### 2. libcore (Go) — `libcore/`

В sing-box 1.13/1.14 удалены несколько API, которые использовались libcore эпохи 1.12. При переносе они заменены эквивалентами из 1.14 без изменения API gomobile, поэтому Kotlin-код продолжает работать без изменений:

- `box.go`
  - `boxapi.SbV2rayServer` → `experimental/v2rayapi.StatsService` (`v2rayapi.NewStatsService` + `GetStats`); счётчики статистики сохраняют имена `outbound>>>tag>>>traffic>>>uplink/downlink` и семантику сброса при чтении.
  - `boxapi.CreateProxyHttpClient` → локальный `createProxyHttpClient`, выполняющий dialing через outbound по умолчанию с `dialer.NewDetour` (поведение удалённого boxapi сохранено).
  - `conntrack.Close()` (with_conntrack) → `adapter.NetworkManager.ResetNetwork(ctx)`.
  - `box.Context(...)` принимает реестры провайдеров outbound и сертификатов. Android-сборка передаёт пустые реестры.
  - Регистрация платформы перенесена в `adapter.PlatformInterface` (см. `platform_box.go`).
- `box_include.go`
  - Реестр DNS-транспортов использует новый обобщённый `dns.RegisterTransport[option.LocalDNSServerOptions](...)` для пользовательского транспорта `local`; `transport.RegisterTCP/RegisterUDP/RegisterTLS/RegisterHTTPS`, `quic.RegisterTransport/RegisterHTTP3Transport`, `hosts.RegisterTransport` и `fakeip.RegisterTransport` не изменились.
- `platform_box.go` — обёртка полностью переписана под значительно более обширный `adapter.PlatformInterface` из 1.14: `OpenInterface` (ранее `OpenTun`), `UsePlatformNetworkInterfaces`/`NetworkInterfaces`, `ReadWIFIState(ctx)`, `FindConnectionOwner(request)` (заменяет `process.Searcher`), заглушки для API уведомлений, neighbours, shell и bridge.
- `interface_monitor.go` — `DefaultInterfaceMonitor` теперь требует `MyInterfaces() []string`.
- `certs.go` — хак `//go:linkname` для `crypto/x509.systemRoots` заменён публичным API `x509.SetFallbackRoots` из Go ≥1.24 (проверка компоновщика Go 1.25 отклоняла бы linkname).
- `go.mod` и `go.sum` фиксируют зависимости. `libcore/go.mod` повторяет директивы `replace` ядра, поскольку Go учитывает их только в главном модуле.
- `build.sh` — теперь используются теги `with_gvisor,with_quic,with_wireguard,with_utls,with_clash_api,badlinkname` (тег `with_conntrack` больше не применяется); в ldflags добавлен `-checklinkname=0`, чтобы файлы sing-box с тегом `badlinkname` (badtls read-wait, ktls, oom killer) компоновались на Go 1.25/1.26.

#### 3. Приложение (Kotlin / Java) — `app/`

- `SingBoxOptions.java`
  - Добавлены `V2RayTransportOptions_XHTTPOptions` + `XHTTPXmuxOptions`, `XHTTPDownloadOptions`, `XHTTPDownloadTLSOptions` (имена JSON-полей podkop, диапазоны представлены строками);
  - `encryption` добавлено в `VLESSOutboundOptions` и `Outbound_VLESSOptions`;
- `StandardV2RayBean.java` — версия kryo-сериализации увеличена до 5; добавлены поля `xhttpMode`, `xhttpExtra` (исходный Xray extra JSON) и `vlessEncryption`; `xhttp` участвует в переключении транспорта так же, как http/httpupgrade.
- `V2RayFmt.kt`
  - Разбирает ссылки `type=xhttp` (`host`, `path`, `mode`, `extra`) и VLESS-ссылки с `encryption`;
  - `buildSingBoxOutboundStreamSettings` создаёт транспорт xhttp и преобразует Xray `extra` JSON в параметры sing-box (полное соответствие описано в `docs/LINKS.md` podkop-engine, включая `xmux`, `headers` и `downloadSettings`);
  - Экспорт ссылок записывает `mode`/`extra` и параметр VLESS encryption.
- Интерфейс: в `networks_value` добавлен `xhttp`; добавлены настройки `xhttpMode`, `xhttpExtra`, `vlessEncryption` (`standard_v2ray_preferences.xml`, `StandardV2RaySettingsActivity`, `Constants.kt`), строки в `values/` и `values-ru/`.

#### 4. CI — `.github/workflows/`

Оба workflow собирают ядро с Go 1.26.x. Модуль требует Go 1.26.4 или новее в этой линейке.

### Сборка

```sh
# требования: Linux (x86_64), Go 1.26.4+, JDK 21, Android SDK + NDK 25
./run init action gradle   # загрузить ресурсы приложения
./run lib core             # загрузить ядро и libneko, применить патчи, протестировать, собрать AAR
./gradlew app:assemblePreviewRelease   # или assembleOssRelease
```

Можно также запустить workflow **Preview Build** этого репозитория в GitHub Actions: он выполнит все перечисленные действия и загрузит APK в артефакты.

### Обновление ядра

1. Выберите [релиз sing-box-extended](https://github.com/shtorm-7/sing-box-extended/releases) и обновите `COMMIT_SING_BOX` и `CORE_VERSION` в `buildScript/lib/core/get_source_env.sh`.
2. Используйте чистый соседний checkout ядра и обновите `buildScript/lib/core/patches/`, если какие-либо изменения больше не применяются.
3. Синхронизируйте директивы `replace` и версии прямых зависимостей с ядром, затем выполните `go mod tidy` в `libcore/`.

### Известные отличия и ограничения

- «Сбросить соединения» теперь выполняет сброс через `NetworkManager` box — глобальная таблица `conntrack` из sing-box ≤1.12 больше не существует.
- Счётчики статистики по-прежнему сбрасываются при чтении, а приложение накапливает их значения.
- На Android x86_64 проверен Mieru-плагин [SagerNet 1.15.1](https://github.com/SagerNet/SagerNet/releases/tag/mieru-plugin-1.15.1). APK MatsuriDayo 2.2.0 для x86_64 содержит Linux-бинарник и на Android не запускается.
- В полных конфигурациях `urltest` больше не принимает специфичные для podkop поля `fallbacks`, `download_url`, `urls`, `mode`, `loss_url`, `loss_interval`, `loss_threshold`, `balance_size` и `balance_idle`. Для приоритетного переключения доступна отдельная группа `fallback`.
- При первом запуске удалённому SRS-набору нужен доступный URL, если нет локального `initial_path` или кэша.

---

<a id="english-version"></a>

## English version

The `feature/dnscat2-sshuttle` branch (NekoBox 1.6) uses **sing-box-extended** by shtorm-7:

| | upstream NekoBox (main) | this fork |
|---|---|---|
| Core source | `MatsuriDayo/sing-box` @ `aed32ee` (1.12.19-neko-1) | `shtorm-7/sing-box-extended` @ `ec8956ae` (`v1.14.6-extended-2.7.4`) |
| Core features in the Android build | Standard sing-box + nekoutils hooks | XHTTP, VLESS Encryption, `fallback` group, nekoutils hooks, embedded dnscat2, sshuttle, and AmneziaWG adapters |
| App | VLESS ws/grpc/http/httpupgrade/quic | + **xhttp** (mode/host/path/Xray `extra` JSON), + **VLESS Encryption** key per profile |

> **Use of AI.** A neural network was used for code analysis and porting, compatibility investigation, bug fixes, and documentation. Changes were verified with project builds. The neural network is not part of the app and is not used at runtime.

### Layout of the changes

#### 1. Core source & patches — `buildScript/lib/core/`

- `get_source_env.sh` pins the core commit and version (`CORE_VERSION`). The version is stamped when linking the AAR; the app displays `1.14.6-extended-2.7.4-neko`.
- `get_source.sh` fetches the core into the sibling `sing-box-extended` directory, checks out the pinned commit and applies `buildScript/lib/core/patches/`.
- `patches/0001-0003-*.patch` re-add the `nekoutils` package that the MatsuriDayo fork carried on 1.12 and that libcore needs:

   - `GetGeoIPHeadlessRules` / `GetGeoSiteHeadlessRules` keep support for previously installed `geoip:` / `geosite:` databases through `route/rule/rule_set_local.go`. The APK does not contain these databases; standard rules without local data use remote SRS files;
  - `Selector_OnProxySelected` — report selector changes to the app, wired into `protocol/group/selector.go`.

- Patch `0004` requires a trusted server host key for SSH connections. Patch `0005` lets existing XHTTP profiles use the default padding range without specifying `x_padding_bytes`.
- Patch `0006` keeps connection resets under the app's control while the core receives network availability and interface information from Android. Patch `0007` keeps support for three `reserved` bytes in WireGuard peers.

#### 2. libcore (Go) — `libcore/`

sing-box 1.13/1.14 removed several APIs that the 1.12-era libcore used. The port replaces them with the 1.14 equivalents without changing the gomobile API surface (the Kotlin code keeps working as-is):

- `box.go`
  - `boxapi.SbV2rayServer` → `experimental/v2rayapi.StatsService` (`v2rayapi.NewStatsService` + `GetStats`); stats counters keep the `outbound>>>tag>>>traffic>>>uplink/downlink` names and reset-on-read semantics.
  - `boxapi.CreateProxyHttpClient` → local `createProxyHttpClient` dialing through the default outbound with `dialer.NewDetour` (same behaviour as the removed boxapi).
  - `conntrack.Close()` (with_conntrack) → `adapter.NetworkManager.ResetNetwork(ctx)`.
  - `box.Context(...)` takes outbound and certificate provider registries. The Android build passes empty registries.
  - Platform registration moved to `adapter.PlatformInterface` (see `platform_box.go`).
- `box_include.go`
  - DNS transport registry uses the new generic `dns.RegisterTransport[option.LocalDNSServerOptions](...)` for the custom `local` transport; `transport.RegisterTCP/RegisterUDP/RegisterTLS/RegisterHTTPS`, `quic.RegisterTransport/RegisterHTTP3Transport`, `hosts.RegisterTransport`, `fakeip.RegisterTransport` are unchanged.
- `platform_box.go` — full rewrite of the wrapper against the (much larger) `adapter.PlatformInterface` of 1.14: `OpenInterface` (was `OpenTun`), `UsePlatformNetworkInterfaces`/`NetworkInterfaces`, `ReadWIFIState(ctx)`, `FindConnectionOwner(request)` (replaces `process.Searcher`), stubs for notification / neighbor / shell / bridge APIs.
- `interface_monitor.go` — `DefaultInterfaceMonitor` now requires `MyInterfaces() []string`.
- `certs.go` — the `//go:linkname` hack for `crypto/x509.systemRoots` is replaced with the Go ≥1.24 public API `x509.SetFallbackRoots` (the Go 1.25 linker check would reject the linkname).
- `go.mod` and `go.sum` lock dependencies. `libcore/go.mod` repeats the core's `replace` directives because Go reads those directives only from the main module.
- `build.sh` — tags are now `with_gvisor,with_quic,with_wireguard,with_utls,with_clash_api,badlinkname` (no more `with_conntrack`), ldflags add `-checklinkname=0` so the `badlinkname`-tagged sing-box files (badtls read-wait, ktls, oom killer) link on Go 1.25/1.26.

#### 3. App (Kotlin / Java) — `app/`

- `SingBoxOptions.java`
  - `V2RayTransportOptions_XHTTPOptions` + `XHTTPXmuxOptions`, `XHTTPDownloadOptions`, `XHTTPDownloadTLSOptions` (podkop JSON field names, ranges as strings);
  - `encryption` added to `VLESSOutboundOptions` and `Outbound_VLESSOptions`;
- `StandardV2RayBean.java` — kryo serialization bumped to version 5 with new fields `xhttpMode`, `xhttpExtra` (raw Xray extra JSON), `vlessEncryption`; `xhttp` participates in the transport switch like http/httpupgrade.
- `V2RayFmt.kt`
  - Parses `type=xhttp` links (`host`, `path`, `mode`, `extra`) and VLESS `encryption` links;
  - `buildSingBoxOutboundStreamSettings` builds the xhttp transport and maps the Xray `extra` JSON onto the sing-box options (full mapping per podkop-engine's `docs/LINKS.md`, including `xmux`, `headers` and `downloadSettings`);
  - Link export writes `mode`/`extra` and the VLESS encryption parameter.
- UI: `networks_value` gains `xhttp`; new preferences `xhttpMode`, `xhttpExtra`, `vlessEncryption` (`standard_v2ray_preferences.xml`, `StandardV2RaySettingsActivity`, `Constants.kt`), strings in `values/` and `values-ru/`.

#### 4. CI — `.github/workflows/`

Both workflows build the core with Go 1.26.x; the module requires at least 1.26.4 in that series.

### Building

```sh
# prerequisites: Linux (x86_64), Go 1.26.4+, JDK 21, Android SDK + NDK 25
./run init action gradle   # fetch Android app assets
./run lib core             # fetch the core and libneko, apply patches, test, and build the AAR
./gradlew app:assemblePreviewRelease   # or assembleOssRelease
```

Or run the **Preview Build** workflow of this repository on GitHub Actions — it does all of the above and uploads the APKs as artifacts.

### Updating the core

1. Pick a [sing-box-extended release](https://github.com/shtorm-7/sing-box-extended/releases) and update `COMMIT_SING_BOX` and `CORE_VERSION` in `buildScript/lib/core/get_source_env.sh`.
2. Use a clean sibling core checkout and update `buildScript/lib/core/patches/` if any changes no longer apply.
3. Sync the `replace` directives and direct dependency versions with the core, then run `go mod tidy` in `libcore/`.

### Known differences / caveats

- `Reset connections` now resets through the box `NetworkManager` — the global `conntrack` table of sing-box ≤1.12 no longer exists.
- Stats counters reset on read, as before (the app accumulates them).
- The [SagerNet 1.15.1 Mieru plugin](https://github.com/SagerNet/SagerNet/releases/tag/mieru-plugin-1.15.1) was tested on Android x86_64. The MatsuriDayo 2.2.0 APK for x86_64 contains a Linux executable that cannot run on Android.
- In full configs, `urltest` no longer accepts the podkop-specific `fallbacks`, `download_url`, `urls`, `mode`, `loss_url`, `loss_interval`, `loss_threshold`, `balance_size`, and `balance_idle` fields. The separate `fallback` group provides priority-based switching.
- On first startup, a remote SRS rule-set needs a reachable URL if no local `initial_path` or cache is available.
