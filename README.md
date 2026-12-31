# ClearFeed

[![Android CI](https://github.com/jerryxyj/clearfeed/actions/workflows/android-ci.yml/badge.svg)](https://github.com/jerryxyj/clearfeed/actions/workflows/android-ci.yml)
[![Release](https://img.shields.io/github/v/release/jerryxyj/clearfeed?include_prereleases)](https://github.com/jerryxyj/clearfeed/releases)
[![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg)](./LICENSE)
[![Get it on Obtainium](https://img.shields.io/badge/Obtainium-Get%20it%20on%20Obtainium-8a2be2?logo=android&logoColor=white)](https://apps.obtainium.imranr.dev/redirect?r=obtainium://app/%7B%22id%22%3A%22io.github.clearfeed%22%2C%22url%22%3A%22https%3A%2F%2Fgithub.com%2Fjerryxyj%2Fclearfeed%22%2C%22author%22%3A%22jerryxyj%22%2C%22name%22%3A%22ClearFeed%22%7D)

**English** | [简体中文](./README.zh-CN.md)

> An open-source Android AI filter for **X (`x.com`)**, **Xiaohongshu / RedNote (`xiaohongshu.com` / `rednote.com`)**, **Reddit (`reddit.com`)**, **Threads (`threads.net`)**, **Bluesky (`bsky.app`)**, and **Zhihu (`zhihu.com`)**.  
> Built with a **dual-engine architecture**: a **Built-in AI Clean Browser (zero Accessibility permissions, works on corporate MDM devices)** + an **Optional Native Accessibility Pass-Through Overlay** (for X & RedNote).

---

## Screenshots (Stealth Mode on RedNote)

<table>
  <tr>
    <td align="center">
      <img src="./docs/screenshots/rednote-stealth-ads.png" width="240" alt="Stealth mode frosting soft-ad and affiliate bait" /><br />
      <sub>Soft-ad & affiliate bait frosted calmly with concise reasons</sub>
    </td>
    <td align="center">
      <img src="./docs/screenshots/rednote-stealth-misinfo.png" width="240" alt="Suspected misinfo and finance funnel filtered" /><br />
      <sub>Suspected misinfo & finance funnel filtered (tap to verify)</sub>
    </td>
    <td align="center">
      <img src="./docs/screenshots/rednote-stealth-feed.png" width="240" alt="Multiple ads cleaned while keeping genuine posts" /><br />
      <sub>Multiple disguised ads cleaned; real travel posts stay untouched</sub>
    </td>
  </tr>
</table>

---

## Key Features

- **Dual-Engine Design (Corporate MDM Friendly)**
  - **Built-in AI Clean Browser (No Accessibility Needed · Recommended)**: Supports **6 platforms** — **X**, **Xiaohongshu / RedNote** (`xiaohongshu.com` / `rednote.com`), **Reddit** (with Shadow-DOM-safe overlays), **Threads**, **Bluesky**, and **Zhihu** (auto Desktop PC mode to avoid mobile app walls) — with lazy-loading, a clean **dropdown platform switcher**, per-platform visibility toggles, one-tap RedNote **Login / Wide PC Viewport** controls, external app-hijack blocking, and one-tap **`App↗` (`原App↗`)** deep-link handoff to official native apps.
  - **Native Accessibility Pass-Through Overlay (Optional)**: All anchored badges and translucent collapse masks use `FLAG_NOT_TOUCHABLE` so scrolling and taps pass straight through to the underlying app. Overlays clear immediately on scroll and re-render `220ms` after pausing.
- **Flexible Display Modes (Zero-Distraction Default)**
  - **Stealth Mode (Default)**: Hides ads/soft-ads completely (`display: none`) on single-column feeds (X, Reddit, Threads, Bluesky, Zhihu), and turns flagged RedNote / Xiaohongshu waterfall cards into **calm frosted placeholders** showing the concise filter reason + tap-to-view/verify — zero loud orange/red banners, zero scroll-back flash thanks to an in-page **0ms JS verdict cache**.
  - **Minimal Mask / Corner Badge / Top Dynamic-Island Capsule**: Switch styles anytime from the browser toolbar, including interactive **`🔍 Fact-Check`** for suspected misinformation.
- **Built-in Browser Multimodal Image Ad Screening (Android 9+)**: Inspects cover/post images (downscaled ≤ 512px JPEG) on short-caption or image-only posts via Gemini vision to catch ad copy baked into pictures, falling back cleanly to text screening on non-Gemini providers.
- **3-Tier Filter Funnel (Fast & Low Cost)**
  1. **L1 Local Rules (0ms, Free)**: Instantly catches native promoted labels (`Promoted` / `广告` / `品牌合作`), crypto referral spam, private-chat diversion bait, and user-defined keywords.
  2. **L2 Batched LLM Screening**: Batches up to 6 posts per call using **`gemini-3.5-flash-lite`** (or any OpenAI-compatible `/chat/completions` endpoint such as DeepSeek or Ollama) with strict JSON Schema output and `"store": false`.
  3. **L3 Live Fact-Checking**: Tapping **`🔍 Fact-Check`** invokes **`gemini-helium` + Google Search Grounding** to verify claims against web sources and display citations inline.
- **Local SQLite Hash Cache, Author Auto-Block & Token Tracking**: Caches all verdicts locally (including normal posts) for 0ms repeat hits, auto-blocks repeat promo authors after a configurable threshold (**0ms / 0 tokens**), tracks API token usage & estimated USD cost, and provides one-tap false-positive whitelisting/unblocking in the History tab.
- **Bilingual In-App UI (i18n)**: Switch between **System / English / 简体中文** directly in Settings — instantly updating Compose UI, injected WebView DOM buttons, overlays, and LLM prompt/reason language.
- **Shareable Rule Packs (Import / Export + Presets)**: Export, copy, share, or import keywords, custom prompts, and blocked promo authors as clean JSON (strictly excludes API keys). Ships with 3 built-in starter presets for instant 1-tap setup.
- **In-App Update Checker & Tiny R8 APK (~2.7 MB)**: Checks GitHub Releases for newer versions right from Settings with one-tap APK downloads. R8 minification & resource shrinking cut release APK size from ~26 MB down to **~2.7 MB**.
- **Built-in Simulator**: Preview capsules, badges, and collapse masks without opening third-party apps.
- **BYOK (Bring Your Own Key)**: Zero backend servers. Your API key stays exclusively in app-private local storage.

---

## Architecture

```mermaid
flowchart LR
    W["Built-in AI Clean Browser (WebView + JS Injection)"] --> P["FilterPipeline"]
    A["Native X / RedNote App (Optional)"] --> B["AccessibilityService (220ms Debounce)"] --> C["PlatformAdapter"] --> P
    P --> D{"SQLite Hash Cache"}
    D -- Hit --> H["DOM Collapse/Badge or Pass-Through Overlay"]
    D -- Miss --> E["L1 Local Rule Filter"]
    E -- Hit --> H
    E -- Miss --> F["L2 Batched LLM (gemini-3.5-flash-lite / OpenAI-Compatible)"]
    F --> D
    F --> H
    H -- "Tap Fact-Check" --> G["L3 Google Search Grounding (gemini-helium)"]
    G --> H
```

---

## Privacy & Account Safety

- **Never modifies, patches, or injects** official X or Xiaohongshu / RedNote APKs.
- **No HTTPS MITM or VPN packet interception**, avoiding SSL pinning issues and account risk.
- **No credential scraping** or third-party backend servers.
- Uses `TYPE_ACCESSIBILITY_OVERLAY` when native mode is enabled — no separate `SYSTEM_ALERT_WINDOW` permission required.
- Sends `"store": false` on Gemini Interactions API requests so feed text is not stored server-side.

---

## Quick Start

1. **Download APK (Recommended)**
   - Grab the latest **R8-shrunk `ClearFeed-v0.5.8.apk` (~2.8 MB)** (with `SHA256SUMS.txt`) from [GitHub Releases](https://github.com/jerryxyj/clearfeed/releases), or subscribe with one tap via **[Obtainium (Add ClearFeed)](https://apps.obtainium.imranr.dev/redirect?r=obtainium://app/%7B%22id%22%3A%22io.github.clearfeed%22%2C%22url%22%3A%22https%3A%2F%2Fgithub.com%2Fjerryxyj%2Fclearfeed%22%2C%22author%22%3A%22jerryxyj%22%2C%22name%22%3A%22ClearFeed%22%7D)**. Or build from source:
   ```bash
   ./gradlew assembleRelease
   ```
   Source build output: `app/build/outputs/apk/release/app-release.apk`
2. **Install on Android** (Android 9 / API 28+; optional screenshot check requires Android 11+)
   ```bash
   adb install -r ClearFeed-v0.5.8.apk
   ```
3. **Configure Your API Key (BYOK)**
   - Open the **Settings** tab, choose **Gemini API** (free/low-cost key via [Google AI Studio](https://aistudio.google.com/apikey), default `gemini-3.5-flash-lite` + `gemini-helium`) or an **OpenAI-compatible API** (e.g. DeepSeek or local **Ollama**), enter your key, and tap **Test API Connection**.
4. **Browse with AI Filtering (No Accessibility Required)**
   - On the Home tab, tap **X (Twitter)** or **Xiaohongshu** (or open the **Browser** tab), sign in, and ads/soft-ads will automatically collapse or display inline badges. Use the top bar to switch between **Mask / Badge / Pause**, **Mobile / PC** UA, or tap **`原App↗`** to open the current post in the official app to comment.
5. **Optional: Native Accessibility Mode**
   - If your device permits Accessibility services, enable **ClearFeed** in Android Accessibility settings for pass-through overlays inside the official native apps, or preview them in the **Simulator** tab.

---

## Extending to New Platforms (Contributing)

Implement `io.github.clearfeed.parser.PlatformAdapter` using pure-Kotlin `UiNode` trees (directly unit-testable on the JVM):

```kotlin
interface PlatformAdapter {
    val platform: SocialPlatform
    val packageNames: Set<String>
    fun extractVisiblePosts(
        root: UiNode,
        screenWidth: Int,
        screenHeight: Int
    ): List<ExtractedPost>
}
```

Contributions for **Weibo, Bilibili, Instagram, Mastodon**, and native `PlatformAdapter` support are welcome!

---

## Third-Party Notices

This project uses the following open-source libraries (all **Apache License 2.0**, compatible with MIT):

- [AndroidX & Jetpack Compose](https://developer.android.com/jetpack/androidx) — Apache-2.0
- [kotlinx.coroutines & kotlinx.serialization](https://github.com/Kotlin) — Apache-2.0
- [OkHttp](https://square.github.io/okhttp/) — Apache-2.0

---

## Disclaimer

- ClearFeed is an independent open-source project and is **not** affiliated with or endorsed by **X Corp.**, **Xiaohongshu / RedNote**, **Reddit**, **Meta (Threads)**, **Bluesky**, **Zhihu**, **Google**, or **OpenAI**.
- It does not tamper with official apps or bypass platform access controls (platform-restricted actions such as commenting on RedNote web are handed off to the official app via **`原App↗`**).
- ClearFeed operates strictly in **BYOK (Bring Your Own Key)** mode with no intermediary server. Users are responsible for securing their API keys and complying with all applicable platform and model-provider Terms of Service.

---

## License

[MIT License](./LICENSE)
