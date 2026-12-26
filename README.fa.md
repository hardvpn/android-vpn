<p align="center"><img src="docs/images/banner.png" alt="HardVPN" width="100%"></p>

<p align="center"><a href="README.md">English</a> · <b>فارسی</b> · <a href="https://hardvpn.net">وب‌سایت</a></p>

<div dir="rtl">

HardVPN یک برنامهٔ VPN متن‌باز برای اندروید است. Xray، WireGuard، AmneziaWG و OpenVPN را در یک برنامهٔ ساده کنار هم می‌آورد و رابط فارسی و انگلیسی دارد.

در این مخزن فقط کد برنامه هست. هیچ سرور، فهرست سرور یا کلید امضایی در آن نیست و سرور را خودتان اضافه می‌کنید.

## تصویرها

<p align="center">
  <img src="docs/images/home.png" alt="صفحهٔ خانه، آمادهٔ اتصال" width="24%">
  <img src="docs/images/connected.png" alt="صفحهٔ خانه در حالت متصل" width="24%">
  <img src="docs/images/wireguard.png" alt="بخش وایرگارد" width="24%">
  <img src="docs/images/openvpn.png" alt="فهرست سرورهای OpenVPN" width="24%">
</p>
<p align="center"><sub>سرورها و عددهای این تصویرها نمونه‌اند.</sub></p>

## امکانات

- **Xray:** پروتکل‌های VLESS، VMess، Trojan، Shadowsocks، Hysteria2 و چند پروتکل دیگر، با لینک یا اشتراک.
- **WireGuard و AmneziaWG:** کانفیگ را بچسبانید و وصل شوید. پروفایل‌ها رمزشده ذخیره می‌شوند و کلید رمز در Keystore اندروید است.
- **OpenVPN:** فهرست سرورها با پروفایل `.ovpn`، روی هستهٔ OpenVPN 3.
- **سرور خودکار:** سرورها را آزمایش می‌کند و به یکی از سریع‌ترین‌ها وصل می‌شود.
- **سایت‌های مستقیم:** در خانه و اکسپلور، سایت‌هایی که ایرانی، چینی یا روسی تشخیص داده شوند بدون VPN باز می‌شوند. این سایت‌ها IP واقعی شما را می‌بینند.
- **بدون کتابخانهٔ تبلیغات و آمارگیری.**

## خوب است بدانید

- صاحب سرور می‌تواند IP شما، سایت‌هایی که باز می‌کنید و هر چیزی را که رمزنگاری نشده ببیند. از سروری استفاده کنید که به صاحبش اعتماد دارید.
- هیچ VPN‌ی شما را کاملاً ناشناس نمی‌کند.
- اگر می‌خواهید با قطع شدن VPN اینترنت هم قطع شود، گزینهٔ «Block connections without VPN» را در تنظیمات اندروید روشن کنید.

## ساخت برنامه

به JDK 21، Android SDK و Git نیاز دارید. در ویندوز Git for Windows را هم نصب کنید.

</div>

```bash
git clone --recurse-submodules https://github.com/hardvpn/android-vpn.git
cd android-vpn/V2rayNG
./gradlew assembleDirectDebug
```

<div dir="rtl">

دکمهٔ **Download ZIP** گیت‌هاب زیرپروژه‌ها را دانلود نمی‌کند. از دستور بالا استفاده کنید یا [بستهٔ کامل سورس](https://github.com/hardvpn/android-vpn/raw/source-package/HardVPN-2.4.0-preview.2-source.zip) را دانلود کنید.

ساخت اول به اینترنت نیاز دارد و طول می‌کشد. جزئیات در [راهنمای ساخت](docs/HARDVPN_BUILD.md) (انگلیسی) است.

برای گذاشتن فهرست سرور خودتان، فایل [`hardvpn-servers.properties.example`](V2rayNG/hardvpn-servers.properties.example) را در همان پوشه با نام `hardvpn-servers.properties` کپی و پر کنید. گیت این فایل را نادیده می‌گیرد، ولی لینک‌ها از داخل APK قابل خواندن‌اند؛ پس لینک خصوصی در آن نگذارید.

## منابع و مجوز

HardVPN نسخهٔ تغییریافتهٔ [v2rayNG](https://github.com/2dust/v2rayNG) از 2dust و مشارکت‌کنندگان آن است و از نوامبر ۲۰۲۶ تغییر کرده است. از [Xray-core](https://github.com/XTLS/Xray-core)، [AndroidLibXrayLite](https://github.com/2dust/AndroidLibXrayLite)، [AmneziaWG](https://github.com/amnezia-vpn/amneziawg-android)، [WireGuard](https://www.wireguard.com)، [OpenVPN 3](https://github.com/OpenVPN/openvpn3) و [hev-socks5-tunnel](https://github.com/heiher/hev-socks5-tunnel) هم استفاده می‌کند. این پروژه مستقل است و سازندگان آن پروژه‌ها آن را نساخته یا تأیید نکرده‌اند.

مجوز: [GNU GPL نسخهٔ ۳](LICENSE). فهرست کامل اجزا: [docs/LICENSES.md](docs/LICENSES.md).

ناشر: KAZEMIOM ENTERPRISES INC.

</div>
