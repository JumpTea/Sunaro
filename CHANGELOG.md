# Changelog · 更新日志

Sunaro 采用 **CalVer 年历版本体系（`YY.MINOR-stage.BUILD`）**，当前处于 Alpha 阶段（`Pre-Alpha → Alpha → Beta → RC → Stable`）。

## `27.1-alpha.1` — Alpha（实时音视频、工作区连接器与多 AI 体验）

- 首页顶部切换 Chat 和 Nim。语音和视频各自一键进入，附件与听写归入「＋」，历史、计划和消息摘要进入侧栏。新会话可按授权显示一张项目建议，点击后在当前会话展开。
- Sunaro Live 可连接独立配置的实时音视频服务，支持整句打断、同步字幕、复杂问题展开详答、共享屏幕与跨应用通话。锁屏暂停语音并结束共享，解锁后仅恢复语音。普通通话按轮响应。
- Chat 和 Nim 可按权限使用邮件、消息和待办等工具。明确的直接发送请求可提交一次。Nim 可主动跟踪普通聊天中有来源的项目，私人记忆独立保存。
- 新装采用暖调黑白，保留原有主题、星轨滑块与柔光。黑底白标为唯一桌面图标。「相逢」默认播放。第二次从桌面进入主页时，左侧滑出一次「以后不播放开屏动画」，欢迎页不弹提示。智能程度三档分别提供持续触感。
- 主页通过文字标题切换 AI，默认无人物设定。新增模型档案可独立设置名称、头像、凭据和记忆共享范围。保留内置大肥鱼，支持本地导入 JSON 与 PNG 角色卡。
- 智能家居加入 Nim 应用连接器。精简感知、权限与后台采集，按需请求相关权限。

## `26.1-dev.28` — Android startup fix（启动修复）

修复 Dev 27 在初始化通知过滤器时的闪退，保留对全角数字和 Unicode 空格分隔验证码的过滤。

## `26.1-dev.27` — Security & Fuzz-Hardening（全库模糊测试与安全加固）

### 核心变更
- **全库安全与边界加固**：覆盖 265 个 Kotlin 源码文件，修复 `JsonStore` / `RemotePcPolicy` 路径穿越与 RTL 双向控制符拦截、本机验证码与通知隐私过滤、端到端同步 AAD 与路由保护、OAuth 过期与回调校验、多模块 `NaN`/`Infinity` 浮点崩溃、`Long`/时间戳溢出、ReDoS 正则与循环热点、UTF-16 代理对安全截断，以及 IMAP / MQTT / SSE 解析与协程取消传播问题。
- **模糊与对抗测试套件**：新增 70 套 JUnit 4 模糊测试与专项对抗测试套件（496 项模糊测试），全量 JVM 单元测试达到 1,674 项全部通过。

## `26.1-dev.26` — First Open-Source Release（首次开源）

### 核心亮点
- **移动端智能中枢 × Personal Agent**：整合消息摘要、信息中心（通知/来电/本地录音目录 + 验证码本机拦截）、Glance 桌面视窗与 Nim 主动个人智能体。
- **Nim 个人智能体**：项目工作板、分级主动度、本地提前提醒计算、多轮公开研究与来源核验、报告差异对比导出、每日简报。
- **开放连接生态**：直连邮箱（QQ / 163 / IMAP / SMTP）与日历忙闲、MCP 客户端与注册表、OAuth PKCE 会话管理、协作连接器工作流、Remote PC 桥接、ProxyMail 与端到端设备同步、DSH-GO 侧栏非官方转交。
- **Sunaro Live 与多模态体验**：硬件回声消除全双工实时语音、DeepSeek / OpenAI 兼容 / 系统原生语音与 SHA-256 校验离线中文语音兜底、Live Vision 实时相机理解、智能相册与本地 Markdown AI 笔记本。
- **本地记忆与物理世界**：跨会话记忆整理（Dreaming）、自适应规则提案与快照回滚、Home Assistant / MQTT (TLS) / Webhook / BLE / NFC 适配器与可选 Shizuku L2 桥接。
- **开源治理与双渠道支持**：支持 `io.sunaro.app`（Sunaro Dev）与 `io.sunaro.app.preview`（Sunaro Test）同机并装；新增设置页统一卡片式作者信息、应用内「关于 Sunaro 与贡献者」页面与完整开源许可查看器（AGPL-3.0 / NOTICE / ThirdParty / Speech / Apache-2.0）。
