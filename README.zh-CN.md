# ClearFeed（净流 AI）

[![Android CI](https://github.com/jerryxyj/clearfeed/actions/workflows/android-ci.yml/badge.svg)](https://github.com/jerryxyj/clearfeed/actions/workflows/android-ci.yml)
[![Release](https://img.shields.io/github/v/release/jerryxyj/clearfeed?include_prereleases)](https://github.com/jerryxyj/clearfeed/releases)
[![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg)](./LICENSE)
[![Get it on Obtainium](https://img.shields.io/badge/Obtainium-Get%20it%20on%20Obtainium-8a2be2?logo=android&logoColor=white)](https://apps.obtainium.imranr.dev/redirect?r=obtainium://app/%7B%22id%22%3A%22io.github.clearfeed%22%2C%22url%22%3A%22https%3A%2F%2Fgithub.com%2Fjerryxyj%2Fclearfeed%22%2C%22author%22%3A%22jerryxyj%22%2C%22name%22%3A%22ClearFeed%22%7D)

[English](./README.md) | **简体中文**

> 面向 **X (`x.com`)**、**小红书 / RedNote (`xiaohongshu.com` / `rednote.com`)**、**Reddit (`reddit.com`)**、**Threads (`threads.net`)**、**Bluesky (`bsky.app`)** 与 **知乎 (`zhihu.com`)** 的开源 Android AI 净化工具。  
> 提供 **双引擎模式**：**内置 AI 净化浏览器（免无障碍 · 支持企业托管设备，网页 DOM 直接折叠）** + **原生无障碍穿透式微悬浮层（可选，X 与小红书）**。

---

## 实机效果（小红书「静默净化」模式）

<table>
  <tr>
    <td align="center">
      <img src="./docs/screenshots/rednote-stealth-ads.png" width="240" alt="静默模式：软广与引流毛玻璃隐藏" /><br />
      <sub>软广与私域引流收成毛玻璃，轻柔注明过滤原因</sub>
    </td>
    <td align="center">
      <img src="./docs/screenshots/rednote-stealth-misinfo.png" width="240" alt="疑似不实与金融引流识别" /><br />
      <sub>疑似不实与金融引流识别（轻触可核查/查看）</sub>
    </td>
    <td align="center">
      <img src="./docs/screenshots/rednote-stealth-feed.png" width="240" alt="多条暗广同时净化，保留真实分享" /><br />
      <sub>法律/简历/伪科普暗广同步净化，真实游记不受影响</sub>
    </td>
  </tr>
</table>

---

## 核心特性

- **双引擎自由选择（兼容企业 MDM 策略）**
  - **内置 AI 净化浏览器（免无障碍 · 推荐）**：支持 **6 大平台** —— **X**、**小红书 / RedNote**（自动识别 `xiaohongshu.com` / `rednote.com`，提供一键 **`去登录`** 与 **`宽屏`** 侧栏视口切换）、**Reddit**（兼容 Shadow DOM）、**Threads**、**Bluesky** 与 **知乎**（默认 PC 网页版避开下载 App 弹窗）；采用懒加载 + **顶部下拉平台切换器**、首页可自定义隐藏不用的平台、拦截第三方 App 劫持，并支持全部 6 平台 **`原App↗`** 一键跳转官方客户端详情页。
  - **原生无障碍穿透式微悬浮（可选）**：所有悬浮角标与半透明遮罩均启用 `FLAG_NOT_TOUCHABLE`（点击与滑动直接穿透至底层 App）；滑动立即隐藏贴合层，停顿 `220ms` 后再渲染。
- **无打扰净化模式（默认「静默净化」）**
  - **静默净化（Stealth · 默认）**：单列信息流（X / Reddit / Threads / Bluesky / 知乎）中的广告/软广直接隐身（`display: none`）；小红书双列瀑布流卡片收成**克制的淡灰毛玻璃占位卡**，轻柔展示过滤原因与轻触查看/核查提示（无红框、无橙框、无刺眼横幅）。内置 **0ms JS 本地缓存**，回刷零闪烁、零延迟。
  - **极简折叠 / 角标 / 顶部灵动岛胶囊**：随时在浏览器状态栏一键切换；疑似不实内容支持点击 **`🔍 核查`** 联网辟谣。
- **内置浏览器纯图多模态鉴广（Android 9+）**：对正文极短或纯图帖子自动抓取封面/配图缩略图（≤ 512px JPEG），调用 Gemini 多模态识别图中硬广/软广文字，非 Gemini 接口自动回退纯文本初筛。
- **三级漏斗筛选引擎（低延迟 + 极低成本）**
  1. **L1 本地规则（0ms，零成本）**：直接识别官方推广标记（`Promoted` / `广告` / `品牌合作`）、币圈返佣引流、私域导流与用户自定义关键词。
  2. **L2 极速 LLM 批量初筛**：每次最多打包 6 条帖子调用 **`gemini-3.5-flash-lite`**（或任意 OpenAI 兼容接口，如 DeepSeek / Ollama），强制 JSON Schema 结构化输出；所有请求均携带 `"store": false`。
  3. **L3 联网搜索事实核查**：点击疑似不实胶囊上的「`🔍 核查`」时，调用 **`gemini-helium` + Google Search Grounding** 查证权威信源并弹窗展示结论与信源域名。
- **本地 SQLite 哈希缓存、营销号自动拉黑与 Token 统计**：已判定帖子（含正常帖子）本地缓存 0ms 命中；同一营销账号累计命中广告达到阈值后自动拉黑（**0ms / 0 Token 秒拦**），并在首页展示真实 API Token 用量与预估美元花费，支持「记录」页一键加白名单/解除拉黑。
- **App 内置中英双语切换（i18n）**：可在「设置」顶部一键切换 **`跟随系统 / English / 简体中文`**，同步切换界面文案、WebView 注入按钮、悬浮提示及 LLM Prompt/判定理由语言。
- **可分享规则包（导入 / 导出 + 内置预设）**：一键导出、复制、分享或导入关键词、自定义 Prompt 与已拉黑营销号（JSON 格式，**绝不包含 API Key**）。内置 3 套中英双语开箱即用预设包。
- **应用内检查更新 & 超轻量 R8 正式包（约 2.7 MB）**：在「设置」底部一键检查 GitHub Releases 新版本并直达 APK 下载；开启 R8 压缩与资源裁剪后安装包从 26 MB 缩减至 **约 2.7 MB**。
- **内置模拟测试场**：无需打开第三方 App 即可直接预览胶囊、微角标与遮罩效果；开启无障碍后亦可在模拟页触发真实系统悬浮层。
- **BYOK（自带 API Key）**：开源无中间服务器，API Key 仅保存在本机应用私有存储中。

---

## 系统架构

```mermaid
flowchart LR
    W["内置 AI 净化浏览器 (WebView + JS 注入)"] --> P["FilterPipeline"]
    A["X / 小红书 原生界面 (可选)"] --> B["AccessibilityService (220ms 防抖)"] --> C["PlatformAdapter"] --> P
    P --> D{"SQLite 哈希缓存"}
    D -- 命中 --> H["DOM 折叠/角标 或 穿透悬浮层"]
    D -- 未命中 --> E["L1 本地规则引擎"]
    E -- 命中 --> H
    E -- 未命中 --> F["L2 LLM 批量初筛 (gemini-3.5-flash-lite / OpenAI 兼容)"]
    F --> D
    F --> H
    H -- "点击 🔍 核查" --> G["L3 Google Search 联网核查 (gemini-helium)"]
    G --> H
```

---

## 隐私与账号安全

- **不破解、不注入** 官方 X 或小红书客户端 APK。
- **不劫持 HTTPS 流量（无 MITM / VPN）**，无证书校验或接口签名风控。
- **不索要账号 Cookie 或密码**。
- 使用 `TYPE_ACCESSIBILITY_OVERLAY`，**不需要**额外申请 `SYSTEM_ALERT_WINDOW` 悬浮窗权限。
- 调用 Gemini Interactions API 时默认传 `"store": false`，不要求云端保留你的浏览文本。

---

## 快速开始

1. **直接下载 APK（推荐）**
   - 前往 [GitHub Releases](https://github.com/jerryxyj/clearfeed/releases) 下载最新版 **R8 压缩包 `ClearFeed-v0.5.2.apk`（约 2.7 MB）**（附带 `SHA256SUMS.txt` 校验文件），也可点击 **[Obtainium 一键订阅 ClearFeed](https://apps.obtainium.imranr.dev/redirect?r=obtainium://app/%7B%22id%22%3A%22io.github.clearfeed%22%2C%22url%22%3A%22https%3A%2F%2Fgithub.com%2Fjerryxyj%2Fclearfeed%22%2C%22author%22%3A%22jerryxyj%22%2C%22name%22%3A%22ClearFeed%22%7D)** 自动跟踪更新，或自行从源码构建：
   ```bash
   ./gradlew assembleRelease
   ```
   源码构建产物路径：`app/build/outputs/apk/release/app-release.apk`
2. **安装到 Android 手机**（Android 9 / API 28+，纯图看图鉴广需 Android 11+）
   ```bash
   adb install -r ClearFeed-v0.5.2.apk
   ```
3. **填写 API Key**
   - 前往「设置」页面，选择 **Gemini API**（可在 [Google AI Studio](https://aistudio.google.com/apikey) 获取免费/低价 Key，默认 `gemini-3.5-flash-lite` + `gemini-helium`）或 **OpenAI 兼容接口**（如 DeepSeek 或本地 **Ollama**），填入 Key 后点击「测试 API 连接」。
4. **开始净化浏览（免无障碍 · 推荐）**
   - 在首页点击「刷 X (Twitter)」或「刷小红书」（或切到底部「浏览」Tab），登录账号后即可自动在页面内折叠/标注广告与疑似不实内容，支持顶部一键切换「折叠 / 角标 / 暂停」及「手机版 / PC版」UA。
5. **可选：开启原生无障碍模式**
   - 如设备允许开启无障碍权限，可在首页点击「开启无障碍」并在系统设置中启用「净流 AI」，在原生客户端内使用穿透式微悬浮层；也可先在「模拟」Tab 预览效果。

---

## 扩展新平台（贡献指南）

只需实现 `io.github.clearfeed.parser.PlatformAdapter` 接口（纯 Kotlin `UiNode` 树解析，支持直接写 JVM 单元测试）：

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

欢迎提交 PR 适配 **微博、B站动态、Instagram、Mastodon** 及更多原生 `PlatformAdapter`！

---

## 第三方开源依赖（Third-Party Notices）

本项目使用了以下开源库（均为 **Apache License 2.0**，与 MIT 兼容）：

- [AndroidX & Jetpack Compose](https://developer.android.com/jetpack/androidx) — Apache-2.0
- [kotlinx.coroutines & kotlinx.serialization](https://github.com/Kotlin) — Apache-2.0
- [OkHttp](https://square.github.io/okhttp/) — Apache-2.0

---

## 免责声明（Disclaimer）

- 本项目为独立开源工具，与 **X Corp.**、**小红书 / RedNote**、**Reddit**、**Meta (Threads)**、**Bluesky**、**知乎**、**Google**、**OpenAI** 等公司无任何官方关联或背书。
- 本项目不破解或修改任何官方客户端，不提供绕过平台访问控制的手段（例如评论等受平台限制的操作需通过 **`原App↗`** 在官方客户端内完成）。
- 本项目采用 **BYOK（自带 API Key）** 模式，不含任何中间服务器；使用者需自行保管 API Key，并遵守对应平台与模型服务商的服务条款。

---

## 许可证

[MIT License](./LICENSE)
