<div align="center">

<img src="docs/assets/sunaro-banner.svg" alt="Sunaro — Open-Source Lightweight Native Android Personal Agent and Mobile Intelligent Hub" width="100%" />

<br/>

[![Stage](https://img.shields.io/badge/Stage-Dev%20%C2%B7%20Pre--Alpha-F59E56?style=for-the-badge)](ROADMAP.md)
[![CalVer](https://img.shields.io/badge/CalVer-26.1--dev.28-8B7CF6?style=for-the-badge)](ROADMAP.md)
[![Platform](https://img.shields.io/badge/Android-8.0%2B%20(API%2026%2B)-3DDC84?style=for-the-badge&logo=android&logoColor=white)](#build--test)
[![Stack](https://img.shields.io/badge/Kotlin%20%2B%20Compose-Native-7F52FF?style=for-the-badge&logo=kotlin&logoColor=white)](#architecture--dependencies)
[![License](https://img.shields.io/badge/License-GNU%20AGPL--3.0-blue?style=for-the-badge)](LICENSE)

### Sunaro · A mobile intelligence hub for Android

**Sunaro brings your apps, devices and automations together on your phone.**

Nim is Sunaro’s built-in Personal Agent. With app connectors, Nim can help you make sense of information, plan your day, follow up on tasks and more.

[简体中文](README.zh-CN.md) · **[English](README.md)**

[Privacy](PRIVACY.md) · [Release notes](RELEASE_NOTES.md)

**Softea** · [GitHub @JumpTea](https://github.com/JumpTea) · [Bilibili](https://space.bilibili.com/3707052255873980) · [X](https://x.com/shane_tian13)

</div>

---

> [!WARNING]
> **First open-source release · Dev (Pre-Alpha)**
> Intended for developers and contributors testing early features. Use test accounts and back up data before trying connected actions.

> **We recommend [DSH-GO by Chimney](https://github.com/ccch1mneyyy/dsh-Go)**
>
> DSH-GO puts DeepSeek Harness in your pocket. You can run it right on your phone or control your computer remotely. We love the care Chimney put into the mobile experience, and we learned a lot from DSH-GO while building Sunaro.
>
> The two projects are independent, but you can use them together. Open DSH-GO from Sunaro’s sidebar for terminal or remote development work, or hand off a task when the option appears in chat.

[Vision & Manifesto](#vision--open-source-manifesto) · [Why Sunaro](#why-sunaro-core-differentiation) · [Try it](#try-a-workflow) · [Capabilities](#capabilities) · [APK Pre-release](#apk-download--pre-release) · [Model & API](#model--api-configuration) · [Architecture & Stack](#architecture--dependencies) · [Build & Test](#build--test) · [Roadmap](#calver--roadmap) · [FAQ](#faq) · [Contributing](#contributing--community) · [License & Credits](#open-source-scope-licensing--credits)

---

## Vision & Open-Source Manifesto

Personal AI is evolving rapidly: commercial ecosystems bring polished cloud integration, while existing open-source agent projects excel in desktop CLIs, server orchestration, and developer web workflows. Yet on the smartphone ordinary people carry every hour — where notifications, messages, calendars, and real-world devices live — a **lightweight, native, approachable, and open-source** personal agent has remained rare.

**Sunaro is built to bridge that gap along a clear, transparent path:**

- **A phone-first Personal Agent**. Use chat and the connectors you authorize to organize messages, plan your day and follow up on tasks.
- **Keep choice and clarity in the user's hands**: Core source code is open for audit under GNU AGPL-3.0; memories and OTP filters stay local-first; LLM, vision, and voice providers remain freely swappable; you manage notification access, cloud services and automation rules separately.
- **Earn long-term trust through openness**: When a Personal Agent touches your inbox, routines, and physical devices, **open-source transparency, clear boundaries, and user sovereignty** are the foundation we commit to.

---

## Why Sunaro: Core Differentiation

| Dimension | Commercial Closed-Source Agents | Typical Open-Source Agents | **Sunaro** |
|---|---|---|---|
| **Form Factor** | Focused on single-vendor ecosystem & cloud integration | Mostly desktop CLIs, servers, or web workflows geared toward developers | **Native Android Mobile Intelligent Hub × Proactive Personal Agent** for everyone, ready out of the box |
| **Autonomy & Mobile Reach** | Strong inside proprietary ecosystems; narrower cross-ecosystem flexibility | Highly scriptable, often requiring self-hosting or manual setup | **Nim adjustable-initiative engine** + local advance reminders + native mail / calendar / digest / notes / gallery / smart-home execution |
| **Privacy & Ownership** | Primarily cloud-synchronized by default | Often still depend on cloud relays or complex deployment | **Local-first**: on-device OTP/verification-code interception and independent per-capability consent |
| **Model & Voice Freedom** | Typically paired with fixed models and plans | Flexible models, though native mobile full-duplex voice & live vision are rare | **Model-agnostic**: DeepSeek keyless sign-in, OpenAI-compatible APIs, independent Vision/ASR/TTS & offline fallback |
| **Openness & Craft** | Mature UX, with limited inspectability or self-customization | Transparent code, with less focus on native mobile polish | **GNU AGPL-3.0 core** combining native Jetpack Compose fluidity, refined theming, and everyday accessibility |

---

## Try a workflow

1. Create a checklist in Nim, check off one item and ask “我还有什么要跟进的？” to see what remains. Try snoozing a follow-up for ten minutes. No account is needed.
2. Connect a test mailbox and ask for recent mail. If the first email describes one meeting with a full date and time in plain text, try “把第一封邮件里的会议加入日历，提前 15 分钟提醒我”. Review and save the draft in your calendar. Back in Nim, confirm if you want a local reminder. Opening the draft alone won’t schedule one. For explicit reschedule or cancel emails, try “把第一封邮件里的会议改期” or “按第二封邮件取消会议提醒” to review the old-vs-new diff and update or cancel the existing reminder in place (choosing manually when multiple reminders match).
3. In a regular Home chat or Nim, enter “记笔记：周五带转接头” to draft a local note. Edit it, save it and tap “查看笔记” to open that note. After checking mail, try “把第二封邮件存成笔记” to save the second email, “把这封邮件里的待办整理成清单” to make a checklist, or chain two steps with “把第二封里的待办列出来，再给第一项找明天下午半小时” (you can switch times, keep only the checklist, or cancel the follow-up slot). Once you check off an item, try “把没完成的事存成笔记” to save only remaining pending items into a reviewed note. Use a complete plain-text message with explicit tasks such as `- [ ] Review the design`. Review the contents before saving. Nim reconnects to the mailbox to verify the original. The chat model receives neither the email body nor your edits.
4. Ask “你记住了什么？” or “管理记忆” to inspect Nim’s memory sources, task scopes, and one-tap sharing revocation; say “保存例行任务：工作日早晨汇总会议和待办，并存笔记” then “试跑…” to test a reusable read-only/confirmed routine; or ask “项目有什么变化？” and “核对跨设备进度” to review meaningful project updates and reconcile cross-device tasks.
5. **Before enabling automation.** Review the rule, recipients and connected account. Disable the rule after testing.

---

## Capabilities

**Pre-Alpha limitations.** These are development features. Live mail delivery, background automation, remote devices and voice quality still need testing across providers and phones. Use test data and review actions before enabling them.

Switch between Chat and Nim at the top. Tap the selected Chat label for model and thinking settings. The drawer holds history, plans and message summaries. Use **+** for attachments or dictation. Chat acts on request. With permission, Nim can also track ongoing projects. The two share a user profile and keep separate private memories. Explicit cross-lookups are read-only.

### 1. Proactive Personal Agent · Nim
- **Project Boards & Continuous Follow-Ups**: Organize clues, checklists, notes, and source materials per project to track progress and pending decisions, surfacing only meaningful project updates while suppressing unchanged items and preserving sources and last progress.
- **Adjustable Initiative & Local Advance Reminders**: Tune proactivity levels; parse natural-language schedules and compute exact advance trigger times on-device.
- **Multi-Round Research & Report Diffing**: Gather public sources with verifiable citations, inspect revision diffs, and export Markdown reports.
- **Daily Briefs**: Prioritize meaningful changes, items awaiting confirmation, due-soon items, and remaining checklists; deduplicate across mail, calendar, and todos; and offer direct Done, Snooze 10m, and Don’t remind again actions.
- **Reusable Routines**: Save, dry-run, pause/resume, delete, and inspect history for recurring workflows; read-only steps may be marked auto-allowed, while write or external steps always require per-run confirmation.
- At the highest initiative level, Nim can suggest one unfinished item when the chat is idle during the day. Ask “空档建议” or specify a date and duration (e.g., tomorrow afternoon for 30 minutes) to look for an open slot in your calendar if read access is already granted. With notifications disabled, reminders appear only in Nim.

### 2. Mobile Information Hub · Cross-App Digest
- **Share-to-Digest**: Share any chat snippet to extract schedule changes, tasks, and pending replies — local-first.
- **Unified Info Center**: Combine system notifications, missed-call reminders, and user-selected local recording folders (never records phone calls) with per-app priority filtering.
- **On-Device OTP Protection**: Filters recognized verification-code notifications on the device. Unusual formats may evade detection.
- **Home-screen widget**. Read recent digests and open the information center or Nim from the Glance widget.

### 3. Open Connector Ecosystem · Mail, MCP & Cross-Device
- **App connectors** — Work with email, calendars, tasks, notes and more. The connector catalog includes Feishu, DingTalk, Google Workspace (Gmail / Calendar / Drive), WeCom, Slack, Notion, GitHub and Linear. Each connected service explicitly lists its read scope, foreground-confirmed write actions, and re-authorization state; self-host the stateless OAuth broker template in [tools/oauth-broker](tools/oauth-broker/README.md) with zero secrets in the APK.
- **Mail and messages.** Read mail, check calendars or reply. While unlocked, a direct send request with a unique recipient, account, supported channel and explicit content can submit once without another confirmation. Asking for wording only gives a suggestion. If delivery is uncertain, check sent items before trying again.
- **MCP & OAuth Connectors**: Built-in MCP client & registry, OAuth PKCE session management, and collaborative workflows.
- **Cross-Device Bridges**: Remote PC bridge, ProxyMail identity support, end-to-end device sync with reconnect task-fingerprint reconciliation (merging progress, preventing duplicate creation, and filtering sensitive payloads via `SyncPrivacyFilter`), and opt-in drawer handoff to [DSH-GO](https://github.com/ccch1mneyyy/dsh-Go).

### 4. Sunaro Live voice and video (in development)
- **Getting started.** Tap voice or video. Realtime calls need a separate Alibaba Cloud Model Studio workspace, region and key with Qwen Omni realtime and streaming recognition enabled. Detailed replies and visual extraction use a text and vision model in the same workspace. Charges may apply. If unavailable, adjust the settings or choose a turn-based standard call with on-demand images.
- **Talking over a reply.** Realtime video uses full duplex. Voice can adapt to headphones and echo cancellation. Say “switch to full duplex”, “switch to half duplex” or “switch to smart duplex”. In full duplex the microphone stays active during playback. A finalized, complete utterance interrupts the reply. Noise and pauses can affect detection. Chat keeps spoken captions and detailed answers together in the conversation. Say “continue writing” after interrupting a detailed answer. Nim has a dedicated call screen.
- **Camera and screen.** The phone streams sampled images while the camera or authorized screen sharing is active. The assistant returns audio and captions. Collapsing the panel keeps sharing active. Leaving the app pauses the camera. Return through the Sunaro Live overlay or notification. Locking pauses speech and ends screen sharing. If Android keeps the call alive, unlocking resumes voice automatically. Restart the camera or share again manually.
- **Smart Gallery & Local AI Notebook**: On-device photo/video search (Android 14+ partial access), critique and memory stories, plus a local Markdown notebook with offline and AI writing proposals.

### 5. Local Memory & 3-Layer Self-Evolution (Dreaming)
- **Cross-Session Memory Consolidation**: Distills long-term impressions, preferences, and routines while idle/charging, with full inspection and one-tap clear.
- **Explainable Controllable Memory**: Inspect what Nim remembers, its source and task scope, edit, forget/undo, or revoke all shared Home memories in one tap while keeping Nim isolated from independent AI profiles and character cards.
- **Rule review and rollback**. Inspect proposed automations, review their source, and restore earlier versions.

### 6. Phone Controls & Physical World
- **System controls** include multi-channel volume, Do Not Disturb, media controls and haptics. To use the optional floating orb, open **Settings → Live activity and floating orb** and allow display over other apps. Outside Sunaro, tap the orb to return to the conversation or open a shortcut. During a call, Sunaro Live takes its place.
- **Optional L2 Extension**: Hidden by default; optional Shizuku bridge for power users.
- **Smart home**. Open Nim → Apps → Smart Home to manage Home Assistant, MQTT, webhooks, BLE and NFC. Ask Nim to list devices (with status, protocol, ID, and duplicate notices) or turn on a light, disambiguate duplicate lights, refuse offline/read-only targets, confirm the action, and verify reported state read-back.

---

## APK Download & Pre-release

- **Requirements**: Android 8.0 (API 26) or higher — no Root, PC, or ADB required.
- **Install Sunaro Dev only.** This is a Pre-Alpha build. The optional side-by-side test app is for developers and is built from source.
- Choose a build from [Releases](https://github.com/JumpTea/Sunaro/releases) and verify the APK against the checksum attached to that release. For [unreleased changes](CHANGELOG.md), build from source using the instructions below.

> [!TIP]
> **Zero-key start**: Tap *"Start Directly"* on first launch to explore local message digests, Nim checklists, local advance reminders, offline Mandarin speech, local notebook, and the demo lamp with no API key required.
> Try creating a Nim checklist with two sample items, check one off, then delete the test list. No mailbox access is needed.

---

## Model & API Configuration

Configure providers anytime under **Settings → AI Model Access** and **Settings → Voice Channel**:

1. **DeepSeek Keyless Sign-In**: Official browser authorization flow (review [DeepSeek's official terms](https://github.com/deepseek-ai/deepseek-harness/blob/master/packages/account/deepseek-account/README.md) first).
2. **Any OpenAI-Compatible Endpoint**: Configure endpoint URL, model name, and API key (stored strictly in Android Keystore `AES/GCM` via `SecretStore`).
3. **Dedicated Vision Model (Optional)**: Point vision tasks to a separate multimodal model or leave blank to reuse a vision-capable primary model.
4. **ASR & TTS Voice Routing**: Independently select DeepSeek, OpenAI-compatible, or system/offline voice channels with automatic fallback.

---

## Architecture & Dependencies

Sunaro uses a **single Gradle module (`:app`) with strict unidirectional package boundaries** to stay lightweight and avoid heavy framework bloat (no Hilt, Dagger, Retrofit, RxJava, or Lottie):

```mermaid
flowchart TD
    Root["Composition Root · SunaroApp / CoreAssembly"]
    UI["ui/ · Jetpack Compose Screens, Settings, Chat, Voice, Gallery & Notebook"]
    Surface["surface/ · Glance Desk Widget + Live Activity + Floating Orb"]
    Plugins["plugins/* · InfoTap / World (HA·MQTT·Webhook·BLE·NFC)"]
    Appearance["appearance/ · Serializable Themes & Dynamic Visual Engine"]
    Core["core/ · EmanatorCore Pure Engine (Zero Compose)<br/>SignalBus · Reflex · Nim · Connectors (Mail/MCP/OAuth/RemotePC/Sync) · Live Voice/Vision · Dreaming · SecretStore"]

    Root --> Core
    Root --> Appearance
    Root --> Plugins
    Root --> Surface
    UI --> Core
    UI --> Appearance
    Surface --> Core
    Surface --> Appearance
    Plugins --> Core
```

- **Security & Privacy Redlines**: Zero `AccessibilityService`, zero `WRITE_SECURE_SETTINGS`, zero phone-call recording, `allowBackup="false"`, and Keystore-backed `SecretStore`.
- **Dual-Loop Execution**: Deterministic triggers execute locally via `SignalBus → ReflexEngine → ActuatorHub` (0-token); complex planning and connectors run via `BrainRouter` and `Nim`.

### Core Tech Stack & Key Dependencies

| Component / Library | Version | License | Role |
|---|---|---|---|
| Kotlin & AGP | `2.2.21` / `8.13.1` | Apache-2.0 | Native Android build & language runtime |
| Jetpack Compose BOM & Material 3 | `2025.06.01` | Apache-2.0 | Declarative UI, warm monochrome, custom themes and motion |
| AndroidX Lifecycle / WorkManager / Glance | `2.9.1` / `2.12.0` / `1.1.1` | Apache-2.0 | Lifecycle state, low-power scheduling & desk widget |
| OkHttp & OkHttp-SSE | `4.12.1` | Apache-2.0 | HTTP, streaming SSE, MCP & OAuth transport |
| kotlinx.coroutines & serialization | `1.11.0` / `1.9.0` | Apache-2.0 | Structured concurrency & atomic JSON storage |
| Coil 3 (`coil-compose` / `coil-video`) | `3.1.0` | Apache-2.0 | Gallery image & video thumbnail loading |
| Vosk Android & JNA | `0.3.75` / `5.18.1` | Apache-2.0 | Offline Mandarin speech recognition fallback |
| Shizuku API & Provider | `13.1.5` | MIT | Optional hidden L2 advanced system bridge |

---

## Build & Test

**Requirements**: JDK 21, Android SDK 36, Build Tools `36.0.0`, and `ANDROID_HOME`. First build downloads dependencies and verifies the offline Mandarin speech model via SHA-256 (subsequent builds work with `--offline`). On Windows, replace `sh ./gradlew` with `gradlew.bat`.

| Channel | App Name | CalVer Version | Application ID |
|---|---|---|---|
| `dev` | Sunaro Dev | `26.1-dev.28` | `io.sunaro.app` |
| `test (optional)` | Sunaro Test | `26.1-dev.28-test` | `io.sunaro.app.preview` |

Source builds and release APKs bundle both profile pictures and the DSH-GO logo for offline display. The drawer and details each have a fixed bundled icon, independent of companion installation. See [asset notices](ASSETS.md).

```bash
# 1. Run deterministic architecture, dependency & privacy guardrails
python scripts/pr_guardrails.py

# 2. Run all JVM unit tests
sh ./gradlew :app:testDebugUnitTest

# 3. Assemble Dev / side-by-side test APKs
sh ./gradlew :app:assembleDebug
sh ./gradlew :app:assembleDebug -PsunaroPreview=true
```

---

## CalVer & Roadmap

Sunaro uses **Calendar Versioning (`YY.MINOR-stage.BUILD`)** progressing through **`Dev → Alpha → Beta → RC → Stable`**. See **[ROADMAP.md](ROADMAP.md)** for full milestones and verification goals. The first two numbers denote the year and the release series within that year. Dev 28 is development iteration 28.

---

## FAQ

<details>
<summary><strong>1. Do I need Root, a PC, or a paid API key to try Sunaro?</strong></summary>

No. Sunaro runs natively on stock Android 8+ without Root, PC, or ADB. Tap *"Start Directly"* on launch to try local message digests, Nim checklists, local advance reminders, offline speech dictation, the local notebook, and the demo smart lamp with zero API keys.
</details>

<details>
<summary><strong>2. Can Sunaro Dev and Sunaro Test be installed side by side?</strong></summary>

Yes. They use distinct Application IDs (`io.sunaro.app` and `io.sunaro.app.preview`) with completely isolated local data. Just avoid enabling identical background automations in both builds simultaneously.
</details>

<details>
<summary><strong>3. How does Sunaro protect verification codes and personal privacy?</strong></summary>

Recognized code notifications are filtered on-device. Detection can miss unfamiliar formats. Limit notification access, review enabled connectors and check what you share with cloud providers.
</details>

<details>
<summary><strong>4. Why can't a self-built APK upgrade over an official build?</strong></summary>

Android enforces matching signing certificates for same-ID upgrades. When building or distributing a modified fork, follow [ASSETS.md](ASSETS.md) to use your own Application ID, app name, and icons, or test on a separate device/emulator to preserve local data.
</details>

---

## Contributing & Community

Please review our **[CODE_OF_CONDUCT.md](CODE_OF_CONDUCT.md)** before participating:

- **Issues**: Use structured **Issue Forms** (Bug Report, Feature Request, Dev Feedback) and redact all personal data before uploading logs or screenshots.
- **Discussions**: Use **GitHub Discussions** for workflows, architecture ideas, and community Q&A.
- **Pull requests** — see [CONTRIBUTING.md](CONTRIBUTING.md). CI checks architecture, tests and builds. Optional DeepSeek review is advisory.
- **Contributor credit** — add your preferred public name to [CONTRIBUTORS.md](CONTRIBUTORS.md) if you wish to be listed.
- **Security**: Report vulnerabilities privately per **[SECURITY.md](SECURITY.md)** via GitHub Security Advisories.

---

## AI profiles, character cards and appearance

- **Choose an AI**. Tap the title on Home to rename an AI, change its picture, or add an OpenAI Chat Completions compatible HTTPS endpoint. The default AI has no assigned persona. Model marks and custom pictures appear in the picker. Home shows the AI’s name.
- Each added AI has separate text chats and credentials. You can share, copy or move only the preferences you enter manually, after confirmation. Changing the model inside the default profile retains its history.
- Each added AI can remember how you like it to reply. This option is off by default. Enable “自动记住表达偏好” in the profile’s memory settings. From then on, explicit requests such as “以后用中文回答，先说结论” in completed chats become local labels sent only to that AI’s model. Forget individual labels, or turn the option off and save to clear them all. The original chat remains separate and the last six exchanges may still be included in requests.
- **Character cards**. Select the built-in Whale (大肥鱼, DeepSeek only) or [import a JSON or PNG card](docs/character-cards.md). Each card has its own conversation and preferences. Chat and voice use the same character description.
- New installations start with warm monochrome colors. Existing themes, wallpaper, soft light and theme transfers remain available. The initiative slider follows the theme. Drag it on the welcome screen to rotate the Sunaro mark faster toward the right. Holding a stop produces progressively stronger feedback at each level, subject to device capabilities and touch settings. Leaving the stop or lifting your finger ends it.
- The opening animation plays by default. The first launch and welcome screen stay clear. The second time you open the app from its launcher icon, a small tab slides out from the left edge once Home is ready. Tap its text to turn off the animation or dismiss the tab to keep it. You can also change it in Settings → Theme.

---

## Open-Source Scope, Licensing & Credits

| Category | Scope | License & Boundary |
|---|---|---|
| **Core Source Code** | Core logic, generic UI, connectors, automation engines, build scripts & unit tests | **[GNU AGPL-3.0](LICENSE)**. Binary distribution requires Corresponding Source (Section 6); modified network-facing versions must satisfy Section 13. Provided "AS IS" without warranty (Sections 15 & 16). |
| **Author & Contributor Attribution** | Original material referencing `NOTICE` | Under AGPL-3.0 Section 7(b), conveying source, modified versions, or binaries must preserve the reasonable attribution in **[NOTICE](NOTICE)**. |
| **Brand & Visual Assets** | Sunaro name, wordmark, banner, app icons, original companion art, bespoke animations and splash art | Rights reserved — see **[ASSETS.md](ASSETS.md)**. Public third-party modified builds must use distinct app names, icons, and Application IDs to avoid confusion with official builds. |
| **Third-Party Material & Libraries** | AndroidX / Kotlin / OkHttp / Coil / Vosk / JNA (Apache-2.0), Shizuku and Lobe Icons (MIT) | Owned by respective rights holders under their original licenses; see [ASSETS.md](ASSETS.md), [ThirdParty.txt](app/src/main/assets/licenses/ThirdParty.txt), and [Speech.txt](app/src/main/assets/licenses/Speech.txt). |

Our thanks to Chimney and the open-source projects and contributors behind Sunaro.

Copyright © 2026 **Softea** · [GitHub @JumpTea](https://github.com/JumpTea).
