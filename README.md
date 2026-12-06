# NekoBox-podkop

[![API](https://img.shields.io/badge/API-21%2B-brightgreen.svg?style=flat)](https://android-arsenal.com/api?level=21)
[![License: GPL-3.0](https://img.shields.io/badge/license-GPL--3.0-orange.svg)](https://www.gnu.org/licenses/gpl-3.0)

[Русская версия](#русская-версия) · [English version](#english-version)

## Русская версия

**NekoBox-podkop — модификация [NekoBox for Android](https://github.com/MatsuriDayo/NekoBoxForAndroid) с ядром [sing-box-extended](https://github.com/shtorm-7/sing-box-extended).**

Приложение представляет собой универсальный набор инструментов проксирования для Android. Ветка `feature/dnscat2-sshuttle` — разработка версии **1.6**.

> **Использование нейросети.** При разработке этой модификации применялась нейросеть: анализ и перенос кода, исправление ошибок, доработка интерфейса и подготовка документации. Изменения проверялись сборками проекта. Нейросеть не встроена в приложение и не участвует в его работе на устройстве.

### Возможности ядра

- Ядро: [sing-box-extended 1.14.6-extended-2.7.4](https://github.com/shtorm-7/sing-box-extended/releases/tag/v1.14.6-extended-2.7.4) с интеграционными патчами из `buildScript/lib/core/patches/`.
- Транспорт **XHTTP** и **VLESS Encryption**.
- Стандартный `urltest` и отдельная группа `fallback` для полных конфигураций sing-box.
- Встроенные профили dnscat2, sshuttle и AmneziaWG из ветки 1.6.

Приложение понимает podkop-ссылки с `type=xhttp`, параметрами `mode`, `host`, `path`, Xray `extra` JSON, а также VLESS-ссылки с параметром `encryption`. В настройках профиля доступны режим XHTTP, дополнительный JSON и ключ VLESS Encryption.

### Дополнительные возможности модификации

- Выбор конкретного профиля для отдельного приложения в режиме VPN.
- Маршрутизация остального трафика напрямую или через прокси; по умолчанию используется режим **«Напрямую»**.
- Локальные и удалённые SRS-наборы, включая правила для российских заблокированных доменов, IP-адресов и рекламы.
- Автоматический URL-пинг и выбор профиля с наименьшей успешной задержкой.
- Частичный экспорт группы с поиском и фильтром доступных профилей.
- Стабильный `ANDROID_ID` устройства как HWID по умолчанию при загрузке подписок.
- Русскоязычный интерфейс для добавленных функций.

Подробности о переносе ядра и сборке: [PORTING.md](PORTING.md).

### Загрузка

APK собираются workflow **Preview Build** и **Release Build** в GitHub Actions этого репозитория. Workflow можно запустить вручную на вкладке **Actions**; готовые APK появятся в артефактах сборки. Публикация релизов в GitHub Releases не гарантируется.

### Ссылки проекта

- Исходный код модификации: [NVlid/NekoBoxForAndroid-podkop](https://github.com/NVlid/NekoBoxForAndroid-podkop)
- Техническая документация: [PORTING.md](PORTING.md)
- Telegram: [t.me/filialus](https://t.me/filialus)
- Оригинальный разработчик NekoBox: [MatsuriDayo](https://github.com/MatsuriDayo)

### Поддерживаемые прокси-протоколы

- SOCKS (4/4a/5)
- HTTP(S)
- SSH
- Shadowsocks
- VMess
- Trojan
- VLESS (включая Xray XHTTP и VLESS Encryption)
- AnyTLS
- ShadowTLS
- TUIC
- Hysteria 1/2
- WireGuard
- AmneziaWG (встроенный, без плагина)
- Trojan-Go (trojan-go-plugin)
- NaïveProxy (naive-plugin)
- Mieru (mieru-plugin)

Для поддержки дополнительных протоколов загрузите плагины со [страницы плагинов NekoBox](https://matsuridayo.github.io/nb4a-plugin/).

### AmneziaWG и AmneziaVPN

- **AmneziaWG:** импортируйте `.conf` из файла или буфера обмена. Для ручного добавления откройте **Добавить профиль → Ручные настройки → AmneziaWG** (сразу после WireGuard) и вставьте содержимое `.conf`.
- **AmneziaVPN Self-hosted:** импортируйте гостевой ключ `vpn://` или файл `.vpn` для AmneziaWG, WireGuard или одиночного Xray VLESS.
- Ключи управления сервером, подключения через API Amnezia Free/Premium, OpenVPN и каскады Xray не поддерживаются.

[Технические подробности](docs/EXTERNAL-PROTOCOLS.md#amneziawg-и-amneziavpn).

### Поддерживаемые форматы подписок

- Распространённые форматы, включая Shadowsocks, ClashMeta и v2rayN.
- Outbound-конфигурации sing-box.

Импортируются только outbound'ы, то есть узлы. Правила маршрутизации и другая посторонняя информация игнорируются.

### Сборка из исходного кода

Основные команды:

```sh
./run init action gradle
./run lib core
./gradlew app:assemblePreviewRelease
```

Требования, обновление ядра и структура патчей описаны в [PORTING.md](PORTING.md).

### Благодарности

Ядро:

- [SagerNet/sing-box](https://github.com/SagerNet/sing-box)
- [shtorm-7/sing-box-extended](https://github.com/shtorm-7/sing-box-extended) — ядро версии 1.6
- [podkop-net/podkop-engine](https://github.com/podkop-net/podkop-engine) — ядро предыдущей версии
- [itdoginfo/podkop](https://github.com/itdoginfo/podkop) — проект podkop

Android-интерфейс:

- [MatsuriDayo/NekoBoxForAndroid](https://github.com/MatsuriDayo/NekoBoxForAndroid)
- [ThroneForAndroid](https://github.com/throneproj/ThroneForAndroid) — дизайн и структура экранов настроек, адаптированные для NekoBox-podkop
- [shadowsocks/shadowsocks-android](https://github.com/shadowsocks/shadowsocks-android)
- [SagerNet/SagerNet](https://github.com/SagerNet/SagerNet)

Веб-панель:

- [Yacd-meta](https://github.com/MetaCubeX/Yacd-meta)

---

<a id="english-version"></a>

## English version

**NekoBox-podkop is a fork of [NekoBox for Android](https://github.com/MatsuriDayo/NekoBoxForAndroid) with the [sing-box-extended](https://github.com/shtorm-7/sing-box-extended) core.**

The app is a universal proxy toolchain for Android. The `feature/dnscat2-sshuttle` branch is the development branch for **1.6**.

> **Use of AI.** A neural network was used while developing this modification for code analysis and porting, bug fixes, UI improvements, and documentation. Changes were verified with project builds. The neural network is not embedded in the app and does not take part in its operation on the device.

### Core features

- Core: [sing-box-extended 1.14.6-extended-2.7.4](https://github.com/shtorm-7/sing-box-extended/releases/tag/v1.14.6-extended-2.7.4) with integration patches from `buildScript/lib/core/patches/`.
- **XHTTP** transport and **VLESS Encryption**.
- Standard `urltest` and a separate `fallback` group for full sing-box configurations.
- Built-in dnscat2, sshuttle, and AmneziaWG profiles from the 1.6 branch.

The app understands podkop share links using `type=xhttp` with `mode`, `host`, `path`, and Xray `extra` JSON, as well as VLESS links with the `encryption` parameter. XHTTP mode, extra JSON, and the VLESS Encryption key are available in each profile's settings.

### Additional modification features

- A specific profile can be assigned to an individual app in VPN mode.
- Unmatched traffic can be routed directly or through the proxy; **Direct** is the default.
- Local and remote SRS rule-sets, including rules for Russian blocked domains, IP addresses, and advertisements.
- Automatic URL testing and selection of the profile with the lowest successful latency.
- Partial group export with search and an availability filter.
- The device's stable `ANDROID_ID` is used as the default HWID for subscription requests.
- Russian localization for the added features.

Core porting and build details: [PORTING.md](PORTING.md).

### Downloads

APKs are produced by this repository's **Preview Build** and **Release Build** GitHub Actions workflows. Run a workflow manually from the **Actions** tab and download the APKs from its artifacts. Publication to GitHub Releases is not guaranteed.

**The original NekoBox version on Google Play has been controlled by a third party since May 2024 and is not open source. Do not download it.**

### Project links

- Modification source code: [NVlid/NekoBoxForAndroid-podkop](https://github.com/NVlid/NekoBoxForAndroid-podkop)
- Technical documentation: [PORTING.md](PORTING.md)
- Telegram: [t.me/filialus](https://t.me/filialus)
- Original NekoBox developer: [MatsuriDayo](https://github.com/MatsuriDayo)

### Supported proxy protocols

- SOCKS (4/4a/5)
- HTTP(S)
- SSH
- Shadowsocks
- VMess
- Trojan
- VLESS (including Xray XHTTP and VLESS Encryption)
- AnyTLS
- ShadowTLS
- TUIC
- Hysteria 1/2
- WireGuard
- AmneziaWG (built in; no plugin required)
- Trojan-Go (trojan-go-plugin)
- NaïveProxy (naive-plugin)
- Mieru (mieru-plugin)

Download plugins for additional protocol support from the [NekoBox plugins page](https://matsuridayo.github.io/nb4a-plugin/).

### AmneziaWG and AmneziaVPN

- **AmneziaWG:** import a `.conf` file or paste its contents from the clipboard. To add a profile manually, open **Add Profile → Manual Settings → AmneziaWG** (just after WireGuard) and paste the `.conf` contents.
- **AmneziaVPN Self-hosted:** import a `vpn://` guest key or a `.vpn` file for AmneziaWG, WireGuard, or a standalone Xray VLESS profile.
- Server administration keys, Amnezia Free/Premium API connections, OpenVPN, and Xray chains are unsupported.

[Technical details](docs/EXTERNAL-PROTOCOLS.md#amneziawg-и-amneziavpn) (in Russian).

### Supported subscription formats

- Widely used formats, including Shadowsocks, ClashMeta, and v2rayN.
- sing-box outbound configurations.

Only outbounds (nodes) are imported. Routing rules and other unrelated information are ignored.

### Building from source

Main commands:

```sh
./run init action gradle
./run lib core
./gradlew app:assemblePreviewRelease
```

Requirements, core updates, and the patch layout are documented in [PORTING.md](PORTING.md).

### Credits

Core:

- [SagerNet/sing-box](https://github.com/SagerNet/sing-box)
- [shtorm-7/sing-box-extended](https://github.com/shtorm-7/sing-box-extended) — the 1.6 core
- [podkop-net/podkop-engine](https://github.com/podkop-net/podkop-engine) — the previous release's core
- [itdoginfo/podkop](https://github.com/itdoginfo/podkop) — the podkop project

Android GUI:

- [MatsuriDayo/NekoBoxForAndroid](https://github.com/MatsuriDayo/NekoBoxForAndroid)
- [ThroneForAndroid](https://github.com/throneproj/ThroneForAndroid) — settings design and navigation adapted for NekoBox-podkop
- [shadowsocks/shadowsocks-android](https://github.com/shadowsocks/shadowsocks-android)
- [SagerNet/SagerNet](https://github.com/SagerNet/SagerNet)

Web dashboard:

- [Yacd-meta](https://github.com/MetaCubeX/Yacd-meta)
