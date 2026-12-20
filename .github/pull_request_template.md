## 变更摘要 · Summary

<!-- 请简述本 PR 解决的问题、关联 Issue（如 Fixes #123）及改动范围 -->

## 变更类型 · Type of Change

- [ ] Bug 修复 (`type:bug`)
- [ ] 新功能 (`type:feature`)
- [ ] 架构 / 重构 (`type:refactor`)
- [ ] 文档 / 翻译 (`type:docs`)
- [ ] 测试 / CI (`area:build-ci`)

## 验证方式 · Verification

- [ ] 已运行 `python scripts/pr_guardrails.py`（架构边界、禁引依赖、权限红线、隐私检查通过）
- [ ] 已运行 `sh ./gradlew :app:testDebugUnitTest`（JVM 单元测试全部通过）
- [ ] 已运行 `sh ./gradlew :app:assembleDebug`（Debug 构建通过）
- [ ] 若涉及 UI 变更，已核对深浅主题与窄屏可读性

## 合规与安全核对清单 · Compliance & Security Checklist

- [ ] **轻量化红线**：未引入 Hilt / Dagger / Retrofit / RxJava / Lottie / 内置大模型等禁止依赖
- [ ] **单向依赖边界**：遵守 `core ← appearance / plugins / surface / ui` 单向依赖，无横向插件耦合
- [ ] **权限与隐私红线**：未引入 `AccessibilityService`、`WRITE_SECURE_SETTINGS` 或通话录音；不含任何真实密钥、邮箱、手机号或本机路径
- [ ] **开源许可与素材边界**：原创核心代码遵循 GNU AGPL-3.0 与 `NOTICE` 署名规范，未混入未经授权的第三方图片/音频/文本素材
- [ ] **贡献者致谢**：（可选）欢迎同步更新 `CONTRIBUTORS.md` 记录你的署名

- [ ] Release build checked with `sh ./gradlew :app:assembleRelease`
- [ ] I removed private data, tokens and identifying logs.
