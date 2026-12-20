# Repository setup

**About**
Sunaro is a native Android mobile intelligence hub. Nim, its personal agent, connects email, calendars and notes in one conversation. Local-first tools, configurable AI and optional automation. Pre-Alpha.

**Topics**
`android` `kotlin` `jetpack-compose` `personal-agent` `app-connectors` `automation` `local-first` `voice-assistant`

## Before opening contributions

- Confirm the public repository path in README links, issue forms and security links. Enable Issues, Discussions and private vulnerability reporting. Import labels from labels.json and verify CODEOWNERS.
- Protect main against force pushes and deletion. Require up-to-date CI checks for Architecture & Privacy Guardrails and JVM Unit Tests & Android Builds. Require owner review for external changes, dismiss stale approvals and review workflow changes separately. Use native auto-merge only after these rules are active.
- Keep workflow tokens read-only by default. Never run contributor builds with release or review secrets. For optional DeepSeek review, restrict the ai-review environment to main and require approval of every public diff before sharing it. Store DEEPSEEK_API_KEY in that environment. Enable ENABLE_DEEPSEEK_REVIEW only after testing. Without protected approvals, leave it disabled.
- Rehearse a passing PR, an intentionally failing test, label removal and a new commit after approval. Confirm each required check on the current commit. Verify a fork cannot sign builds or merge.

## Draft a development release

1. Audit the exact source tree, attribution, history, metadata and assets. Confirm the release tag points to the reviewed main commit. Protect release tags against changes.
2. Restrict the release environment to protected version tags and require a maintainer approval. Configure environment secrets SUNARO_KEYSTORE_B64, SUNARO_KEYSTORE_PASSWORD, SUNARO_KEY_ALIAS and SUNARO_KEY_PASSWORD only if the signing policy permits hosted signing. Set SUNARO_CERT_SHA256 to the approved certificate digest in hex without separators. Otherwise sign offline and leave the hosted draft job disabled.
3. Run the draft workflow on the reviewed version tag. Confirm the signer, package ID, version code and SHA-256. Check a fresh install, upgrade with existing data, denial of permissions, cancellation, offline handling and side-by-side use. Never distribute debug builds.
4. Review the draft and its attachments manually. After publication, check the signed download and source links while signed out. Recheck the downloaded digest.

## Offline release packaging

Use an external ARTWORK_RES directory containing only drawable-nodpi/ic_sunaro_author_avatar.jpg and drawable-nodpi/ic_dshgo_author_avatar.jpg. Review the distribution rights and image metadata. Keep originals out of Git. Source-only builds use bundled fallback icons. For later manual draft runs, set SUNARO_ARTWORK_RELEASE and SUNARO_ARTWORK_APK_SHA256 to a previously approved version tag and signed APK digest. The first distribution is built offline.

Build without signing credentials and use the standard full-ABI release output. Run the same packaging checks as CI before signing. The packaging script replaces fixed-length upstream build-directory prefixes in Vosk and JNA. It rejects unexpected paths or library layouts. Use Android Build Tools 36.0.0.

```sh
sh ./gradlew :app:testDebugUnitTest :app:assembleRelease "-PsunaroArtworkRes=$ARTWORK_RES"
python3 scripts/verify_release_artwork.py app/build/outputs/apk/release/app-release-unsigned.apk "$ARTWORK_RES"
python3 scripts/prepare_dev_apk.py app/build/outputs/apk/release/app-release-unsigned.apk sanitized.apk
zipalign -P 16 4 sanitized.apk aligned.apk
sh ./gradlew :app:checkArchivedFeatures -ParchivedApk="$PWD/aligned.apk"
```

Sign the aligned file offline, verify the certificate against the previous release, and compute the checksum of the signed APK.
