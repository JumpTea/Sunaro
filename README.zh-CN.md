<div align="center">

<img src="docs/assets/sunaro-banner.svg" alt="Sunaro — 面向所有人的开源轻量级 Android 原生个人智能体与移动端智能中枢" width="100%" />

<br/>

[![Stage](https://img.shields.io/badge/Stage-Dev%20%C2%B7%20Pre--Alpha-F59E56?style=for-the-badge)](ROADMAP.md)
[![CalVer](https://img.shields.io/badge/CalVer-26.1--dev.28-8B7CF6?style=for-the-badge)](ROADMAP.md)
[![Platform](https://img.shields.io/badge/Android-8.0%2B%20(API%2026%2B)-3DDC84?style=for-the-badge&logo=android&logoColor=white)](#开发环境与构建)
[![Stack](https://img.shields.io/badge/Kotlin%20%2B%20Compose-Native-7F52FF?style=for-the-badge&logo=kotlin&logoColor=white)](#技术架构与核心依赖)
[![License](https://img.shields.io/badge/License-GNU%20AGPL--3.0-blue?style=for-the-badge)](LICENSE)

### Sunaro · Android 移动端智能中枢

**Sunaro 把常用应用、智能设备和自动化任务汇集到你的手机上。**

Nim 是 Sunaro 内置的个人智能体（Personal Agent）。通过应用连接器，Nim 可以帮你梳理信息、安排日程、持续跟进任务等。

**[简体中文](README.zh-CN.md)** · [English](README.md)

[隐私说明](PRIVACY.md) · [首发说明](RELEASE_NOTES.md)

**Softea** · [GitHub @JumpTea](https://github.com/JumpTea) · [B 站](https://space.bilibili.com/3707052255873980) · [X](https://x.com/shane_tian13)

</div>

---

> [!WARNING]
> **首次开源 · 开发中（Dev · Pre-Alpha）**
> 本次主要面向开发者和参与测试的贡献者。核心流程仍在调整，暂不建议用于重要日常任务。连接邮箱、日历和设备时，请使用测试账号并提前备份。

> **特别推荐 · Chimney 的 [DSH-GO](https://github.com/ccch1mneyyy/dsh-Go)**
>
> DSH-GO 把 DeepSeek Harness 装进口袋，既能在手机上直接运行，也能远程操控电脑。我们很喜欢它对移动开发体验的打磨，在开发 Sunaro 时也从中学到了很多。
>
> 两个项目独立开发，也可以搭配使用。需要用终端或远程开发时，你可以从 Sunaro 侧栏打开 DSH-GO，也可以在对话中出现转交提示时，把任务交给它。

[项目愿景与开源宣言](#项目愿景与开源宣言) · [核心差异化](#核心差异化为什么是-sunaro) · [试一个任务](#试一个任务) · [全景能力](#全景能力) · [APK 下载](#apk-下载与预发布) · [模型与 API](#模型与-api-配置指引) · [技术架构与依赖](#技术架构与核心依赖) · [构建与测试](#开发环境与构建) · [路线图](#calver-版本与-roadmap) · [FAQ](#常见问题faq) · [参与共建](#参与共建与社区渠道) · [开源许可](#开源范围许可与致谢)

---

## 项目愿景与开源宣言

个人 AI 正在快速演进：闭源生态在云端协同与软硬一体体验上积累深厚，而现有的开源个人智能体项目大多扎根于桌面命令行、服务器编排或 Web 工作流，在工程极客圈表现出色。但对于普通人每天随身携带、真正承载通知、消息、日程与生活设备的手机而言，始终缺少一款**轻量、原生、开箱即用且完全开放**的端侧个人智能体。

**Sunaro 希望补上这块拼图，走出一条清晰、克制而开放的道路：**

- **手机上的个人智能体**。以对话为入口，通过已授权的应用连接器整理信息、规划日程和持续跟进任务。
- **把选择权与透明度交回用户**：核心代码以 GNU AGPL-3.0 开放审阅，数据与记忆优先留在设备本地，模型与语音通道自由切换，可分别管理通知权限、云端服务与自动化规则。
- **以开放透明建立长期信任**：当一个 Personal Agent 深入参与你的消息整理、习惯记忆与物理设备联动，**开源透明、边界清晰、用户自主可控**，就是我们坚持的底线与宣言。

---

## 核心差异化：为什么是 Sunaro？

| 维度 | 商业闭源 Personal Agent | 常见开源 Personal Agent | **Sunaro** |
|---|---|---|---|
| **定位与形态** | 侧重单一厂商生态与云端一体化服务 | 多以桌面 CLI、服务器或 Web 工作流为主，偏开发者向 | **面向所有人的 Android 原生移动端智能中枢 × 主动型 Personal Agent**，轻量单包开箱即用 |
| **自主化与端侧联动** | 强于厂商自有应用内整合，跨生态开放度有限 | 灵活可编排，但往往需要自建环境或编写脚本 | **Nim 分级主动引擎** + 本地提前提醒 + 通知/邮件/日历/笔记本/相册/智能家居原生联动 |
| **隐私与数据归属** | 多以云端集中同步为主 | 部分仍依赖远程托管或复杂自部署配置 | **本地优先**：本机过滤识别出的验证码通知，通知、云端模型与自动执行均独立授权 |
| **模型与通道自由** | 通常绑定固定模型与订阅体系 | 模型扩展灵活，但移动端全双工语音与实时视觉较少兼顾 | **模型无关**：支持 DeepSeek 免钥登录、OpenAI 兼容接口、独立视觉/ASR/TTS 与离线中文兜底 |
| **开源透明度与质感** | 产品体验成熟，但内部机制与规则不可自由定制 | 代码开放透明，但移动端原生交互与美学打磨较少 | **核心代码 GNU AGPL-3.0 开源**，兼顾 Jetpack Compose 原生流畅度、主题美学与普通人易用性 |

---

## 试一个任务

1. 在 Nim 新建一张清单，勾选一项，问「我还有什么要跟进的？」试试让 Nim 在 10 分钟后提醒你检查剩余项。这个流程无需账号。
2. 接入测试邮箱，查询最近邮件。如果第一封邀请用纯文本写明了一场会议的完整日期和时间，可以说「把第一封邮件里的会议加入日历，提前 15 分钟提醒我」。在日历里核对并保存，回到 Nim 后再确认是否添加本机提醒。打开草稿不会自动创建提醒。收到明确改期或取消邮件时，可以说「把第一封邮件里的会议改期」或「按第二封邮件取消会议提醒」，核对新旧时间差异并原地更新或取消原提醒（多条同名时需先选择）。
3. 在普通主页或 Nim 输入「记笔记：周五带转接头」。编辑后保存，点「查看笔记」打开它。查信后还可以说「把第二封邮件存成笔记」「把这封邮件里的待办整理成清单」，或者两步串联「把第二封里的待办列出来，再给第一项找明天下午半小时」（支持「换时间」「只保存清单（不找空档）」「取消后续」，打开日历草稿前会重新查冲突）。勾掉已完成项后，再说「把没完成的事存成笔记」，Nim 会只预览剩余未完成项并在保存前复查状态。请使用完整的纯文本邮件，例如在「待办事项」下每行写一条 `- [ ] 核对文案`。确认前可以修改或取消。核对原信需要连接邮箱，正文和修改内容不会交给聊天模型。
4. 可以问「你记住了什么？」或「管理记忆」查看 Nim 的记忆来源、适用任务分类并一键撤销全部共享；也可以说「保存例行任务：工作日早晨汇总会议和待办，并存笔记」再「试跑…」体验可复用规则；或问「项目有什么变化？」与「核对跨设备进度」查看有实质变化的项目更新并核对跨设备任务指纹。
5. **尝试自动化前。** 先核对规则、收件人和关联账号，测试后关闭这条规则。

---

## 全景能力

**当前限制** 下列功能仍在开发。真实邮件收发、后台自动化、远程设备控制和语音效果仍需跨服务、跨机型验证。建议用测试数据试用，启用自动化前先检查执行范围。

在首页顶部切换 Chat 和 Nim。点已选中的 Chat 可选模型和思考等级，左上角侧栏可找历史、计划和消息摘要，输入框左侧「＋」可添加资料或听写。Chat 按你的要求办事。Nim 还能在授权范围内主动跟踪项目。两者共用用户画像，分别保存私人记忆。明确要求互查时只读引用。

### 1. 主动型个人智能体 · Nim
- **项目工作板与长期跟进**：把线索、清单、笔记与参考材料归档在同一项目，持续追踪进度与待决定事项；只汇总有实质变化的项目更新，静默无变化项并保留来源与上次进度。
- **分级主动度与本地提前提醒**：按需调节主动提醒档位；自然语言识别行程与提前量（如「明天 9 点出发，提前 40 分钟提醒」），在本地精确计算触发时间。
- **多轮公开研究与报告对照**：发起多轮资料搜集，展开可核验来源链接，支持报告版本差异对比与导出。
- **每日简报**：按「有变化 → 待确认 → 快到期 → 其余清单」排序，跨邮件、待确认会议和待办去重，并直接提供「已完成」「10 分钟后提醒」「不再提示」操作。
- **可复用例行任务**：支持保存、试跑、暂停/恢复、删除规则并查看运行记录；区分允许自动执行的只读步骤与始终需逐次确认的写入/外部操作。
- 在「主动帮忙」档，Nim 会在白天对话空闲时提示一件尚未处理的事。问「空档建议」或指定日期和时长（如「明天下午半小时」）时，Nim 可以用已授权的日历查找空档。未开启通知时，提醒只在 Nim 内显示。

### 2. 移动端信息中枢 · 跨应用消息摘要
- **消息摘要与分享直达**：分享任意聊天片段给 Sunaro，本机优先提取改期、待办与等你回复的关键项。
- **信息中心（通知 / 来电 / 录音目录）**：统一聚合系统通知、未接来电提醒与手动选定的本地录音目录摘要（绝不进行通话录音），支持按应用筛选与优先级标记。
- **敏感验证码本机拦截**：在设备上过滤识别出的验证码通知。特殊格式可能漏检，请按需开放通知权限。
- **桌面视窗小组件（Glance Widget）**。在桌面查看近期摘要，点按进入信息中心或 Nim。

### 3. 开放连接生态 · 邮箱、MCP 与跨端协同
- **应用连接器** 支持邮件、日历、待办与文档等场景，目录涵盖飞书、钉钉、Google Workspace（Gmail / 日历 / 云盘）、企业微信、Slack、Notion、GitHub 与 Linear。各服务逐一标明只读范围、需前台逐次确认的写入动作与授权状态；可参考 [tools/oauth-broker](tools/oauth-broker/README.md) 自托管无状态令牌交换代理模板，确保 APK 零密钥。
- **邮件与消息**。可以查收件箱、读正文、查日历空档。解锁时，明确要求向唯一收件人发送明确内容，且账号和通道均可用，可能直接提交一次，无需再点确认。只说「帮我写」会提供措辞。指代不清时需补充信息。结果未知时先核对发送记录，避免重复发送。
- **MCP 与 OAuth 连接器**：内置 MCP 客户端与工具注册表、OAuth PKCE 会话管理与协作连接器工作流。
- **跨设备协同**：支持 Remote PC 桥接、ProxyMail、端到端设备同步（重连后按任务指纹核对进度、防止重复创建，并经 `SyncPrivacyFilter` 过滤敏感正文与凭据），以及侧栏非官方转交 [DSH-GO](https://github.com/ccch1mneyyy/dsh-Go)。

### 4. Sunaro Live 实时语音与视频（开发中）
- **开始通话**。点语音或视频。实时模式需要单独配置百炼业务空间、区域及密钥，并开通 Qwen Omni 实时模型和实时语音识别。详答和画面摘录使用同一空间的 Qwen 文本与视觉模型。服务可能收费。通道不兼容时可以改配置或自行选普通通话，普通通话按轮回答、提问时取图。
- **边说边听**。实时视频保持全双工。语音默认可按耳机和回声消除条件自动选择，也可以说「切到全双工」「切到半双工」「切到智能双工」。全双工时，你可以在回答期间说话。识别到完整语句才会打断播报，停顿或背景声仍可能被误判。Chat 保留在主页，复杂问题同时给出口播字幕和展开详答。被打断后可说「继续写」。Nim 使用通话页。
- **画面与后台**。开启镜头或授权「共享屏幕」后，设备持续发送采样画面，助手返回语音和字幕。收起面板后共享继续。切到其他应用时镜头暂停。可从 Sunaro Live 浮层或通知返回。锁屏暂停语音并结束共享，解锁后仍存活的通话自动恢复语音，镜头和共享需手动重开。系统终止服务会结束通话。
- **智能相册与本地 AI 笔记本**：本机检索照片视频（支持 Android 14+ 部分照片授权）、修图点评与回忆随记；本地 Markdown 笔记本支持离线与 AI 协作提案。

### 5. 本地记忆与三层自进化（Dreaming）
- **跨会话记忆整理**：空闲充电时段静默提炼长期印象、偏好与周期节律，可随时查看与一键清空。
- **可控的长期记忆**：可查看 Nim 记住了什么、来源与适用任务分类，支持修改、忘记/撤销以及一键撤销全部主页共享，并保持与独立新增 AI 和角色卡隔离。
- **规则审核与回滚**。查看自动化建议及其来源，确认后应用，保留历史版本与回滚入口。

### 6. 手机硬件与物理世界联动
- **系统控制**支持多通道音量、勿扰、媒体控制和触感反馈。可在「设置 → 实时活动与悬浮球」开启悬浮球并允许在其他应用上层显示。离开 Sunaro 后，轻点悬浮球即可回到会话或选择快捷操作。通话期间由 Sunaro Live 接替。
- **可选 L2 高阶扩展**：默认隐藏，面向高阶用户提供可选 Shizuku 扩展通道。
- **智能家居**。在「Nim → 应用 → 智能家居」管理 Home Assistant、MQTT、Webhook、BLE 和 NFC。可以问「查看家居设备」（含状态、协议、ID 与同名提示）或说「打开客厅灯」，支持同名灯具消歧、离线/只读目标拒绝、确认后执行及状态回读校验。

---

## APK 下载与预发布

- **运行环境**：Android 8.0（API 26）及以上，无需 Root、无需电脑、无需 ADB。
- **只需安装 Sunaro Dev**。它是首次开源提供的开发版（Pre-Alpha）。「Sunaro Test」仅供开发者并装验证，无需额外下载。
- 在 [Releases](https://github.com/JumpTea/Sunaro/releases) 选择版本，下载 APK 并对照该版本附带的校验值核对。体验[尚未发布的改动](CHANGELOG.md)时，可按下文从源码构建。

> [!TIP]
> 无需配置任何 API 密钥即可体验：首次打开欢迎页点「直接开始」，即可试用本机消息摘要、Nim 清单、本地提前提醒、本地笔记本、离线语音与演示灯控制。
> 第一次可以在 Nim 新建一张「出门准备」清单，加入「带钥匙」「带雨伞」，勾选一项后删除测试清单。全程无需连接真实邮箱。

---

## 模型与 API 配置指引

在应用内打开 **「设置 → AI 模型接入」** 与 **「设置 → 语音通道」** 按需配置：

1. **DeepSeek 一键免钥登录（官方浏览器授权）**：直接通过系统浏览器完成授权；使用前请查阅 [DeepSeek 官方授权说明](https://github.com/deepseek-ai/deepseek-harness/blob/master/packages/account/deepseek-account/README.md)。
2. **自定义 OpenAI 兼容接口**：填入任意兼容 `/v1/chat/completions` 的接口地址、模型名与 API Key（密钥仅经 Android Keystore `AES/GCM` 加密保存于本机 `SecretStore`）。
3. **独立视觉模型（可选）**：可在视觉模型栏单独指定多模态模型（留空则复用支持看图的主模型）。
4. **语音识别（ASR）与合成（TTS）**：支持在 DeepSeek、OpenAI 兼容（含官方 Realtime TTS）与系统原生/离线中文模型之间独立组合与自动回退。

---

## 技术架构与核心依赖

Sunaro 采用 **单 Gradle 模块（`:app`）+ 强约束单向包级分层**，保持轻量原生与低内存占用（不引入 Hilt / Dagger / Retrofit / RxJava / Lottie 等重型框架）：

```mermaid
flowchart TD
    Root["Composition Root · SunaroApp / CoreAssembly"]
    UI["ui/ · Jetpack Compose 视觉、设置、对话、语音、相册与笔记"]
    Surface["surface/ · Glance 桌面视窗 + 实时活动 + 悬浮球"]
    Plugins["plugins/* · InfoTap / World (HA·MQTT·Webhook·BLE·NFC)"]
    Appearance["appearance/ · 可序列化主题与动态外观引擎"]
    Core["core/ · EmanatorCore 纯引擎（零 Compose 依赖）<br/>SignalBus · Reflex · Nim · Connectors (Mail/MCP/OAuth/RemotePC/Sync) · Live Voice/Vision · Dreaming · SecretStore"]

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

- **安全与权限红线**：不申请无障碍服务（`AccessibilityService`）、不申请 `WRITE_SECURE_SETTINGS`、绝不进行通话录音；`allowBackup="false"`，所有敏感凭据仅存 `SecretStore`（Android Keystore `AES/GCM`）。
- **双环运行机制**：高频确定性动作优先走本地反射（`SignalBus → ReflexEngine → ActuatorHub`）0-Token 响应；复杂规划与跨应用协作交由 `BrainRouter` 与 `Nim` 协同完成。

### 核心技术栈与主要依赖

| 组件 / 库 | 版本 | 开源许可 | 用途 |
|---|---|---|---|
| Kotlin & AGP | `2.2.21` / `8.13.1` | Apache-2.0 | Android 原生开发与构建 |
| Jetpack Compose BOM & Material 3 | `2025.06.01` | Apache-2.0 | 声明式原生 UI、暖调黑白、自定义主题与动效 |
| AndroidX Lifecycle / WorkManager / Glance | `2.9.1` / `2.12.0` / `1.1.1` | Apache-2.0 | 状态管理、低功耗定时摘要与桌面小组件 |
| OkHttp & OkHttp-SSE | `4.12.1` | Apache-2.0 | 网络请求、流式 SSE 与 MCP/OAuth 通信 |
| kotlinx.coroutines & serialization | `1.11.0` / `1.9.0` | Apache-2.0 | 协程异步与原子化 JSON 存储 |
| Coil 3 (`coil-compose` / `coil-video`) | `3.1.0` | Apache-2.0 | 相册图片与视频缩略图加载 |
| Vosk Android & JNA | `0.3.75` / `5.18.1` | Apache-2.0 | 离线中文语音识别兜底（SHA-256 校验模型） |
| Shizuku API & Provider | `13.1.5` | MIT | 默认隐藏的可选 L2 高阶系统扩展通道 |

---

## 开发环境与构建

**环境要求**：JDK 21、Android SDK 36、Build Tools `36.0.0`，并配置 `ANDROID_HOME`。首次构建会联网下载依赖并校验离线中文语音模型（SHA-256 校验，缓存于 `.gradle/sunaro-speech/` 后支持 `--offline` 离线构建）。Windows 请将 `sh ./gradlew` 换为 `gradlew.bat`。

| 渠道 | 应用名称 | CalVer 版本 | 应用 ID |
|---|---|---|---|
| `dev` | Sunaro Dev | `26.1-dev.28` | `io.sunaro.app` |
| `test (optional)` | Sunaro Test | `26.1-dev.28-test` | `io.sunaro.app.preview` |

源码构建版与发行包均内置两张头像和 DSH-GO 标志，首次离线打开即可显示。抽屉和详情页各自拥有固定的内置图标，与配套应用是否安装无关。详见[素材说明](ASSETS.md)。

```bash
# 1. 运行架构边界、禁引依赖与隐私守卫检查
python scripts/pr_guardrails.py

# 2. 运行全部 JVM 单元测试
sh ./gradlew :app:testDebugUnitTest

# 3. 构建普通开发包 / 并装测试包
sh ./gradlew :app:assembleDebug
sh ./gradlew :app:assembleDebug -PsunaroPreview=true
```

---

## CalVer 版本与 Roadmap

Sunaro 沿用 **CalVer 年历版本体系（`YY.MINOR-stage.BUILD`）**，按 **`Dev → Alpha → Beta → RC → Stable`** 稳步推进。完整阶段规划与验收标准详见 **[ROADMAP.md](ROADMAP.md)**。其中 26 表示 2026 年，1 是年内第一个版本系列，dev.28 是第 28 次开发迭代。

---

## 常见问题（FAQ）

<details>
<summary><strong>1. 需要 Root、电脑或付费 API Key 才能用吗？</strong></summary>

不需要。Sunaro 默认免 Root、免电脑、免 ADB。首次打开点「直接开始」，即可不填任何密钥体验本机消息摘要、Nim 清单、本地提前提醒、本地笔记本、离线语音听写与演示灯控制；需要云端对话、视觉或语音时，再按需接入 DeepSeek 或任意 OpenAI 兼容服务。
</details>

<details>
<summary><strong>2. Sunaro Dev 和 Sunaro Test可以同时安装吗？</strong></summary>

可以。两者分别使用 `io.sunaro.app` 与 `io.sunaro.app.preview`，本地会话、记忆与授权完全独立。但请避免在两个应用里同时开启相同的后台自动任务，以免重复提醒或重复触发动作。
</details>

<details>
<summary><strong>3. 通知监听和云端模型会不会泄露我的验证码或隐私？</strong></summary>

所有敏感权限均独立按需授权。已识别的验证码通知默认在本机过滤，特殊格式可能漏检。本机能力默认离线完成；仅在你主动启用云端模型、云端语音或外部连接器时，才会把选定内容发送至你自行配置的服务提供方。
</details>

<details>
<summary><strong>4. 为什么我的构建或修改版不能覆盖安装官方包？</strong></summary>

Android 要求同包名覆盖升级必须使用同一签名证书。自行源码编译或制作第三方修改版时，请遵守 [ASSETS.md](ASSETS.md) 更换独立的 `applicationId`、应用名称与图标，或在独立测试机/模拟器上调试，避免卸载原应用导致数据丢失。
</details>

---

## 参与共建与社区渠道

无论你是提交 Issue、讨论想法、贡献代码还是参与中英文文档打磨，我们都非常欢迎。参与社区交流请遵守 **[CODE_OF_CONDUCT.md](CODE_OF_CONDUCT.md)**：

- **问题反馈与需求**：使用仓库内置 **Issue Forms**（Bug 报告 / 功能请求 / 开发版反馈），提交前请先脱敏截图与日志。
- **开放讨论**：使用 **GitHub Discussions** 交流使用场景、架构设计与自动化玩法。
- **提交 PR** 请阅读 [贡献指南](CONTRIBUTING.md)。CI 执行架构检查、单测与构建。DeepSeek 辅助审查按需启用，最终由维护者把关。
- **贡献者致谢** 如希望公开署名，欢迎在 [CONTRIBUTORS.md](CONTRIBUTORS.md) 填写你选用的公开昵称。
- **安全漏洞**：请遵循 **[SECURITY.md](SECURITY.md)** 通过 GitHub Security Advisory 私密上报。

---

## 对话、角色卡与外观

- **切换 AI**。点主页顶部的名称，在「AI 与角色卡」里改名、换头像或添加兼容 OpenAI Chat Completions 的 HTTPS 接口。默认 AI 没有预设人物身份。模型图标和自选头像显示在管理面板，主页用文字显示当前 AI。
- 每个新增 AI 都有自己的文字对话和密钥。只有手填偏好可以在确认后共享、复制或迁移。直接更换默认 AI 的接口会沿用该档案的历史。
- 在新增 AI 的「独立记忆」或「共享记忆」中可开启「自动记住表达偏好」，默认关闭。开启后，成功完成的新对话中，像「以后用中文回答，先说结论」这样的要求会在本机记为标签，只传给这个 AI 的模型。可以逐条忘记或关闭并保存以清空标签。聊天原文另行保留，最近 6 轮仍可能随请求发送。
- **角色卡**。可直接选择内置的「大肥鱼」（仅 DeepSeek），或[导入自定义 JSON、PNG 卡片](docs/character-cards.md)。文字与语音沿用当前角色设定，每张卡保留自己的聊天和手填偏好。
- 新装使用暖调黑白，保留原有主题、壁纸、柔光和主题包导入导出。智能程度滑块的星轨随主题变色，欢迎页商标会跟随拖动旋转，越往右越快。停在档位上持续振动，三档逐级增强，离开档位或松手即停。实际强度取决于设备和触感设置。
- 「相逢」默认播放。首次打开和欢迎页都不弹提示。第二次从桌面打开，等主页显示完成后，提示条从左侧伸出。点「以后不播放开屏动画」即可关闭动画，点叉或忽略只收起提示。随时可在「设置 → 主题风格」调整。

---

## 开源范围、许可与致谢

| 类别 | 适用范围 | 许可与边界说明 |
|---|---|---|
| **自有核心代码** | 核心程序、通用交互、连接器、自动化引擎、构建脚本与单元测试 | 采用 **[GNU AGPL-3.0](LICENSE)**。分发编译版须依第 6 条提供对应源码，修改并提供网络远程交互须满足第 13 条要求；按现状提供，不作担保（第 15、16 条）。 |
| **作者与贡献者署名** | 通过源码声明引用 `NOTICE` 的原创内容 | 依据 AGPL-3.0 第 7(b) 条，再分发源码、修改版或安装包时，须按 **[NOTICE](NOTICE)** 保留原始创始人与适用贡献者的合理署名。 |
| **品牌与视觉资产** | Sunaro 名称、字标、Banner、应用图标、原创角色视觉、专属动画与开屏美术 | 保留相关权利，详见 **[ASSETS.md](ASSETS.md)**。公开发布第三方修改版时，须更换自有名称、图标与独立包名，明确区分于官方版本。 |
| **第三方材料与依赖** | AndroidX / Kotlin / OkHttp / Coil / Vosk / JNA（Apache-2.0）、Shizuku 与 Lobe Icons（MIT） | 归原权利人所有并遵循各自原有许可与署名，详见 [ASSETS.md](ASSETS.md)、[ThirdParty.txt](app/src/main/assets/licenses/ThirdParty.txt) 与 [Speech.txt](app/src/main/assets/licenses/Speech.txt)。 |

感谢 Chimney 和所有支持 Sunaro 的开源项目与贡献者。

Copyright © 2026 **Softea** · [GitHub @JumpTea](https://github.com/JumpTea).
