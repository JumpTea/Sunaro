# Sunaro 26.1 Dev 27 · Security & Fuzz-Hardening

**Pre-Alpha · GitHub Pre-release**

Sunaro is a native Android mobile intelligence hub. This pre-release hardens core parsers, storage/privacy boundaries, cryptographic helpers, and connector state machines through repository-wide fuzz testing and adversarial regression suites.

## Highlights

- **Repository-wide fuzz hardening**: Fixed 100+ edge-case bugs across 265 Kotlin source files, covering path traversal and RTL control filtering (`JsonStore`, `RemotePcPolicy`), local OTP/notification privacy filtering, sync AAD/routing guards, OAuth expiry checks, `NaN`/`Infinity` float crashes, `Long`/timestamp arithmetic overflows, ReDoS regex/loop hotspots, UTF-16 surrogate-safe truncation, and IMAP/MQTT/SSE parser boundaries.
- **Expanded regression suite**: Added 70 JUnit 4 fuzz and adversarial test suites (496 new fuzz tests), with all 1,674 JVM unit tests passing.
- **Up-to-date dependencies**: Built on the latest `main` dependency updates (`okhttp 4.12.1`, `coroutines 1.11.0`, `work-runtime-ktx 2.12.0`, `graphics-shapes 1.1.0`).

## Install Sunaro Dev

Use Android 8.0 or later. Verify `Sunaro-26.1-dev.27.apk` against `SHA256SUMS.txt` before installing. Source tag: `v26.1-dev.27`. You only need Sunaro Dev. Sunaro Test is an optional, isolated build for contributors.

## Try it safely

Create a Nim checklist, complete one item and remove the list. You can do this without an API key. Use test accounts for connected actions. Device compatibility, message delivery and background behavior still need broader testing. Avoid running the same automation in both apps.

Share your Android version, steps to reproduce and expected behavior in a redacted issue. Keep personal messages, credentials and account details out of reports.

[简体中文](README.zh-CN.md) · [English](README.md) · [License](LICENSE)
