# 参与贡献 · Contributing to Sunaro

## First contribution

Fork the repository and branch from main. Keep the change focused. Include a regression test for fixes and redacted screenshots for UI changes. Run the checks below with JDK 21 and Android SDK 36. Never include credentials or real account data. Report vulnerabilities privately through [Security](SECURITY.md).

CI runs tests and builds. With maintainer approval, a public PR diff labeled `review:deepseek` may be submitted to DeepSeek. AI feedback is advisory. Maintainers control merging. For a first contribution, test the checklist example on a fresh install or improve the setup guide.


感谢你关注并愿意共建 **Sunaro**！无论你是 Android 开发者、AI 工程爱好者、设计师，还是愿意分享真实使用体验的早期用户，我们都非常欢迎你的参与。

---

## 贡献方式

1. **反馈问题（Bug Report）**：通过 GitHub Issues 提交，附带应用版本（如 `27.1-alpha.1`）、Android 版本、设备型号、复现步骤与预期/实际结果。
2. **提出想法（Feature Request & Discussions）**：在 Issues 提交功能需求，或在 GitHub Discussions 交流使用场景、设计构想与使用经验。
3. **提交代码与文档（Pull Request）**：修复 Bug、补全单元测试、改进中英文文档或按照架构规范扩展连接器/能力。

---

## 工程规范与架构红线（PR 自动审查依据）

面向 `main` 的 PR 自动执行架构检查、单测和构建。维护者先检查公开差异是否适合发送给第三方，再按需添加 `review:deepseek`。启用此功能需配置 `ENABLE_DEEPSEEK_REVIEW=true`，在 `ai-review` 环境设置必需审核人和 `DEEPSEEK_API_KEY`。每次更新均须重新审核环境请求。报告仅作参考。

合并前请为 main 设置必需 CI 检查、代码所有者审核及新提交后撤销旧审批。由维护者按 PR 开启 GitHub 原生自动合并，标签本身不授权合并。

### 1. 轻量化与技术栈约束
- 保持单模块 Kotlin + Jetpack Compose + Material 3 架构。
- **禁止引入重型依赖**：不引入 Hilt、Dagger、Retrofit、RxJava、Lottie、内置大模型运行时或 Ollama。
- 确定性动作优先本机 0-Token 完成，不阻塞首页首帧，禁止后台常驻轮询。

### 2. 单向依赖边界
- `core/`（纯引擎，零 Compose 依赖）严禁依赖 `ui/`、`plugins/`、`surface/`、`appearance/`。
- `plugins.<x>/` 只能依赖 `core/`，严禁依赖 `ui/`、`surface/`、`appearance/` 或横向依赖其他 `plugins.<y>/`。
- `surface/` 只能依赖 `core/`、`appearance/`，严禁依赖 `ui/`、`plugins/`。
- `ui/` 只能依赖 `core/`、`appearance/`，严禁依赖 `plugins/`、`surface/`。
- `appearance/` 目标仅依赖 `core.store`（不继续扩大历史跨域引用）。

### 3. 安全、隐私与权限红线
- **严禁申请**：`AccessibilityService`（无障碍服务）、`WRITE_SECURE_SETTINGS`、私有热点反射或实时通话录音。
- **严禁提交**：任何真实 API 密钥、签名 Keystore、密码、个人邮箱/手机号、本机用户路径或未脱敏的真实聊天/通知截图。
- 凭据统一通过 `SecretStore`（Android Keystore AES/GCM）存储；外部敏感动作必须保留明确授权与二次确认。

### 4. 开源许可与素材边界
- 新建的自有核心代码文件请遵循 **GNU AGPL-3.0** 并保留合理版权/署名注释（参照 `NOTICE`）。
- 未经明确授权，请勿提交第三方受版权保护的图片、图标、音频或角色文本；引用第三方开源组件须兼容 AGPL-3.0 并补充许可声明。详见 [ASSETS.md](ASSETS.md)。

---

## 本地验证命令

提交 PR 前请在本地执行并通过以下检查（Windows 将 `sh ./gradlew` 替换为 `gradlew.bat`）：

```bash
# 1. 运行项目架构与规范守卫脚本
python scripts/pr_guardrails.py

# 2. 运行全部 JVM 单元测试
sh ./gradlew :app:testDebugUnitTest

# 3. 验证 Debug 包构建通过
sh ./gradlew :app:assembleDebug
```

---

## PR 提交流程

1. Fork 本仓库并从 `main` 切出语义化分支（如 `feat/xxx`、`fix/xxx`、`docs/xxx`）。
2. 每个 PR 聚焦一个清晰目标；修复问题时尽量补充可复现的单元测试。
3. 如实填写 PR 模板中的验证清单与影响范围。
4. 等待 GitHub Actions 自动化构建、规范守卫检查与审核通过后合入，欢迎同步在 [CONTRIBUTORS.md](CONTRIBUTORS.md) 登记署名。
