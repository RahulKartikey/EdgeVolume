<div align="center">

<img src="assets/edgevolume-banner.jpg" alt="Edge Volume — Silky. Tiny. Effortless." width="100%" />

# Edge Volume

**Silky 60/90/120/144Hz floating edge volume handle for Android.**  
<sub>Pure Kotlin · Zero third-party dependencies · ~212 KB APK · Zero ads</sub>

<br />

<a href="https://github.com/RahulKartikey/EdgeVolume/releases/latest">
  <img src="https://img.shields.io/github/v/release/RahulKartikey/EdgeVolume?style=flat-square&color=22D3EE&label=Release" alt="Latest Release" />
</a>
<img src="https://img.shields.io/badge/Android-8.0%2B%20(API%2026--35)-0F1115?style=flat-square&logo=android&logoColor=4ADE80" alt="Android 8.0+" />
<img src="https://img.shields.io/badge/Kotlin-Pure%20Framework-0F1115?style=flat-square&logo=kotlin&logoColor=5CA4FF" alt="Pure Kotlin" />
<img src="https://img.shields.io/badge/Size-~212%20KB-0F1115?style=flat-square" alt="~212 KB" />
<img src="https://img.shields.io/badge/License-MIT-0F1115?style=flat-square" alt="MIT" />

<br /><br />

**[Download Latest APK (`EdgeVolume.apk`)](https://github.com/RahulKartikey/EdgeVolume/releases/latest)**

</div>

---

## Highlights

- **Ultra-Lightweight (~212 KB)** — Zero Compose, zero AndroidX, zero third-party SDKs. Pure Kotlin + Android Framework APIs + GPU-accelerated `Canvas`.
- **Two Refined Styles** — Minimal **Edge Pill** or draggable **Assistive Ball**, left or right edge, adjustable size and idle opacity.
- **Custom 4-Slider Volume Panel** — Smooth capsule sliders for Media, Ring, Alarm, and Call volume with tabular numbers and DND-aware silent mode.
- **Android 10–16 Gesture & Cutout Safe** — Uses `setSystemGestureExclusionRects` so edge gestures never fight the handle, plus full display-cutout safety and OEM boot resilience across Samsung, Pixel, OnePlus, Xiaomi, Realme, Vivo, Nothing, and Motorola.
- **Flagship Minimal Branding & Clean Drawer** — 4K crystal-glass capsule icon, crisp pure-text Dark/Light `Edge Volume` wordmark, and silky 1:1 swipe drawer with 1-tap In-App Updates and GitHub link — zero clutter.
- **Quick Settings Tile & Fallback Panel** — Control volume instantly even when the overlay is paused.
- **Smart Landscape Handling** — Automatically dim, keep normal, or hide the handle while gaming or watching videos.
- **Built-In In-App Updates** — Checks GitHub Releases once every 12h (or manually from the left drawer) and updates seamlessly right inside the app.
- **Subtle Async Haptics & Adaptive Icon** — Background-dispatched vibration feedback (zero UI frame stalls) plus flagship 3D adaptive & Material You monochrome icon.

---

## Permissions Explained

| Permission | Why it's needed |
| :--- | :--- |
| `SYSTEM_ALERT_WINDOW` | Draws the floating edge handle / ball over other apps |
| `FOREGROUND_SERVICE_SPECIAL_USE` | Keeps the edge handle responsive across modern Android OEMs |
| `RECEIVE_BOOT_COMPLETED` | Optional auto-start after device reboot |
| `ACCESS_NOTIFICATION_POLICY` | Optional Silent/DND toggle inside the volume panel |
| `INTERNET` & `REQUEST_INSTALL_PACKAGES` | Strictly for checking & installing app updates from GitHub Releases (zero telemetry/ads) |

---

## Build from Source

Requires **JDK 17** and **Android SDK (API 35)**:

```bash
gradle assembleRelease
```

To sign with your own release key, create a local `keystore.properties` (never committed):

```properties
storeFile=/path/to/edgevolume-release.jks
storePassword=...
keyAlias=edgevolume
keyPassword=...
```

---

## License

Licensed under the [MIT License](LICENSE).

---

<div align="center">
<sub>Made with ♥ by <b><a href="https://github.com/RahulKartikey">Rahul Kartikey</a></b></sub>
</div>
