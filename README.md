<p align="center"><img src="docs/images/banner.png" alt="HardVPN" width="100%"></p>

<p align="center">
  <a href="LICENSE"><img alt="Licence: GPL-3.0" src="https://img.shields.io/badge/licence-GPL--3.0-1f6feb"></a>
  <img alt="Android 7.0 or newer" src="https://img.shields.io/badge/Android-7.0%2B-34a853">
  <img alt="Kotlin and Jetpack Compose" src="https://img.shields.io/badge/Kotlin-Jetpack%20Compose-7f52ff">
</p>

<p align="center"><b>English</b> · <a href="README.fa.md">فارسی</a> · <a href="https://hardvpn.net">Website</a></p>

HardVPN is an open-source Android VPN app. It brings Xray, WireGuard, AmneziaWG and OpenVPN together
behind one simple screen, in English and Persian.

This repository holds the source code only. It contains no servers, server lists or signing keys: you
add your own.

## Screenshots

<p align="center">
  <img src="docs/images/home.png" alt="Home screen, ready to connect" width="24%">
  <img src="docs/images/connected.png" alt="Home screen while connected" width="24%">
  <img src="docs/images/wireguard.png" alt="WireGuard section" width="24%">
  <img src="docs/images/openvpn.png" alt="OpenVPN server list" width="24%">
</p>
<p align="center"><sub>Persian interface. The servers and numbers shown are sample data.</sub></p>

## Features

- **Xray:** VLESS, VMess, Trojan, Shadowsocks, Hysteria2 and more, from lists the app keeps up to date.
- **WireGuard and AmneziaWG:** paste a configuration and connect. Profiles are stored encrypted, with
  a key held by the Android Keystore.
- **OpenVPN:** server lists of `.ovpn` profiles, on the OpenVPN 3 core.
- **Automatic server:** tests servers and connects to one of the fastest to answer.
- **Direct sites:** in Home and Explore, sites recognised as Iranian, Chinese or Russian open without
  the VPN. Those sites see your real IP address.
- **No ads or analytics** libraries in the app.

## Good to know

- The owner of a VPN server can see your IP address, the sites you open and anything that is not
  encrypted. Use servers whose owner you trust.
- No VPN makes you fully anonymous.
- To stop all traffic when the VPN drops, turn on Android's *Block connections without VPN*.

## Build

You need JDK 21, the Android SDK and Git. On Windows, also install Git for Windows.

```bash
git clone --recurse-submodules https://github.com/hardvpn/android-vpn.git
cd android-vpn/V2rayNG
./gradlew assembleDirectDebug
```

GitHub's green **Code > Download ZIP** button leaves out the submodules. Clone as above, or download the
[complete source package](https://github.com/hardvpn/android-vpn/raw/source-package/HardVPN-2.4.0-preview.2-source.zip).

The first build downloads the Xray core and compiles the other engines, so it takes a while and needs
an internet connection. NDK versions, Windows notes and troubleshooting are in
[docs/HARDVPN_BUILD.md](docs/HARDVPN_BUILD.md).

### Your own servers

The app builds without any server list. To ship one, copy
[`hardvpn-servers.properties.example`](V2rayNG/hardvpn-servers.properties.example) to
`hardvpn-servers.properties` in the same folder and fill in your links. Git ignores that file. The
links can still be read from the finished APK, so never put a private link in it.

Lists can also be encrypted and signed by a management server. Save the output of its
`hv-admin app-config` as `hardvpn-app-config.json` in the same folder, which Git ignores too.
Every list may have several links: the app moves on to the next one when a link fails.

## Project layout

| Path | Contents |
|---|---|
| `V2rayNG/app` | The Android app. HardVPN's own screens are in `ui/hardvpn` |
| `V2rayNG/openvpn` | OpenVPN module and its native bridge |
| `AndroidLibXrayLite` | Xray core for Android (submodule) |
| `amneziawg-android` | WireGuard and AmneziaWG engine (submodule) |
| `hev-socks5-tunnel` | Tunnel between Android's VPN interface and Xray (submodule) |
| `docs` | Build guide and licence notes |

## Contributing

Bug reports and pull requests are welcome. Read [CONTRIBUTING.md](CONTRIBUTING.md) first, and never
post server links, keys or IP addresses.

## Credits

HardVPN is a modified version of [v2rayNG](https://github.com/2dust/v2rayNG) by 2dust and contributors,
changed since November 2026. It also builds on:

- [Xray-core](https://github.com/XTLS/Xray-core) and [AndroidLibXrayLite](https://github.com/2dust/AndroidLibXrayLite)
- [AmneziaWG for Android](https://github.com/amnezia-vpn/amneziawg-android), based on [WireGuard](https://www.wireguard.com)
- [OpenVPN 3](https://github.com/OpenVPN/openvpn3), [Mbed TLS](https://github.com/Mbed-TLS/mbedtls), [Asio](https://github.com/chriskohlhoff/asio) and [LZ4](https://github.com/lz4/lz4)
- [hev-socks5-tunnel](https://github.com/heiher/hev-socks5-tunnel)

HardVPN is an independent project. It is not made or endorsed by any of these projects. WireGuard is a
registered trademark of Jason A. Donenfeld.

## Licence

[GNU General Public License v3.0](LICENSE). You may use, change and share the code under its terms, and
it comes without warranty. Notices of the included components: [docs/LICENSES.md](docs/LICENSES.md).

Published by KAZEMIOM ENTERPRISES INC.
