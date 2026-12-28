# Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
"""Deterministic Sunaro PR guardrails derived from workspace engineering, architecture, design & privacy specs."""
from __future__ import annotations

import pathlib
import re
import sys
import xml.etree.ElementTree as ET
from collections import Counter

ROOT = pathlib.Path(__file__).resolve().parent.parent

# 1. TECHNICAL_STANDARDS.md — banned heavy dependencies
BANNED_DEPS = [
    ("hilt", re.compile(r"(?i)\b(?:com\.google\.dagger:hilt|dagger\.hilt)\b")),
    ("dagger", re.compile(r"(?i)\bcom\.google\.dagger:dagger\b")),
    ("retrofit", re.compile(r"(?i)\bcom\.squareup\.retrofit2\b")),
    ("rxjava", re.compile(r"(?i)\bio\.reactivex(?:\.rxjava[23])?\b")),
    ("lottie", re.compile(r"(?i)\bcom\.airbnb\.android:lottie\b")),
    ("ollama", re.compile(r"(?i)\bollama\b")),
]

# 2. TECHNICAL_STANDARDS.md & ARCHITECTURE.md — banned permissions
BANNED_PERMISSIONS = [
    "android.permission.BIND_ACCESSIBILITY_SERVICE",
    "android.permission.WRITE_SECURE_SETTINGS",
]

# 3. sunaro-privacy.md — forbidden internal/handoff files & raw secret patterns
FORBIDDEN_PATH_PATTERNS = [
    re.compile(r"(?i)(?:^|/)\.?(?:windsurf|codex|cursor)/"),
    re.compile(r"(?i)\.local\.md$"),
    re.compile(r"(?i)(?:^|/)HANDOFF\.md$"),
    re.compile(r"(?i)\.(?:jks|keystore|p12|pem|key)$"),
]

SECRET_PATTERNS = [
    ("private-key-pem", re.compile(r"-----BEGIN (?:RSA |EC |OPENSSH |DSA )?PRIVATE KEY-----")),
    ("openai-like-key", re.compile(r"\bsk-[A-Za-z0-9_-]{24,}\b")),
    ("github-pat", re.compile(r"\b(?:ghp|gho|ghu|ghs|ghr)_[A-Za-z0-9]{30,}\b")),
    ("win-user-path", re.compile(r"(?i)[A-Z]:\\Users\\[^\\\s\"']+")),
]

IMPORT_RE = re.compile(r"^\s*import\s+io\.sunaro\.app\.([a-zA-Z0-9_]+)(?:\.([a-zA-Z0-9_]+))?", re.M)
LEGACY_BRAND_IN_STRING_RE = re.compile(r"<string\b[^>]*>[^<]*\bJoi\b[^<]*</string>")


def check_dependencies(errors: list[str]) -> None:
    for rel in ["gradle/libs.versions.toml", "app/build.gradle.kts"]:
        p = ROOT / rel
        if not p.is_file():
            continue
        txt = p.read_text(encoding="utf-8", errors="ignore")
        for name, rx in BANNED_DEPS:
            if rx.search(txt):
                errors.append(f"[deps] Banned dependency '{name}' found in {rel}")


def check_manifest(errors: list[str]) -> None:
    manifest = ROOT / "app/src/main/AndroidManifest.xml"
    if not manifest.is_file():
        return
    txt = manifest.read_text(encoding="utf-8", errors="ignore")
    for perm in BANNED_PERMISSIONS:
        if perm in txt:
            errors.append(f"[manifest] Banned permission '{perm}' found in AndroidManifest.xml")
    if 'android:allowBackup="true"' in txt:
        errors.append("[manifest] android:allowBackup must remain false")


def check_architecture_and_design(errors: list[str]) -> None:
    src_root = ROOT / "app/src/main/java/io/sunaro/app"
    if src_root.is_dir():
        rules = {
            "core": {"ui", "plugins", "surface", "appearance"},
            "appearance": {"core", "ui", "plugins", "surface"},
            "surface": {"ui", "plugins"},
            "ui": {"plugins", "surface"},
        }
        for kt in sorted(src_root.rglob("*.kt")):
            rel = kt.relative_to(src_root).as_posix()
            parts = rel.split("/")
            if len(parts) < 2:
                continue
            layer = parts[0]
            txt = kt.read_text(encoding="utf-8", errors="ignore")
            for m in IMPORT_RE.finditer(txt):
                target_layer, target_sub = m.group(1), m.group(2)
                if layer in rules and target_layer in rules[layer]:
                    errors.append(f"[arch] {rel} illegally imports '{target_layer}' (forbidden for '{layer}')")
                elif layer == "plugins":
                    plugin_name = parts[1] if len(parts) > 2 else ""
                    if target_layer in {"ui", "surface", "appearance"}:
                        errors.append(f"[arch] {rel} illegally imports '{target_layer}' from plugins")
                    elif target_layer == "plugins" and plugin_name and target_sub and target_sub != plugin_name:
                        errors.append(f"[arch] {rel} has forbidden cross-plugin import 'plugins.{target_sub}'")
            # dusk_daylight_design_spec.md §2.3 — forbid FontFamily.Monospace in standard UI
            # Allowlisted: SimpleMarkdownView (Markdown code blocks) & HoloCalibrationPanel (optional retro HUD)
            if (
                layer == "ui"
                and "FontFamily.Monospace" in txt
                and rel not in {"ui/components/SimpleMarkdownView.kt", "ui/home/HoloCalibrationPanel.kt"}
            ):
                errors.append(f"[design] {rel} uses FontFamily.Monospace (violates Dusk/Daylight typography spec)")

    # DESIGN_PHILOSOPHY.md §1 — forbid legacy brand codename in user-facing XML strings
    values_dir = ROOT / "app/src/main/res/values"
    if values_dir.is_dir():
        for xml in sorted(values_dir.glob("*.xml")):
            txt = xml.read_text(encoding="utf-8", errors="ignore")
            if LEGACY_BRAND_IN_STRING_RE.search(txt):
                errors.append(f"[design] Legacy codename 'Joi' found in user-facing string in res/values/{xml.name}")


FORMAT_SPEC = re.compile(r"%(?:[1-9]\d*\$)?[-#+ 0,(<]*\d*(?:\.\d+)?(?:[tT][a-zA-Z]|[bBhHsScCdoxXeEfgGaAn%])")


def placeholders(value: str) -> Counter[str]:
    # Only explicitly indexed arguments can safely move to another position.
    tokens = FORMAT_SPEC.findall(value)
    if any("<" in token for token in tokens):
        # A relative conversion reuses the previous argument.
        return Counter(f"{i}:{token}" for i, token in enumerate(tokens))
    implicit = iter(range(len(tokens)))
    return Counter(
        token if "$" in token or token.endswith(("%", "n")) else f"{next(implicit)}:{token}"
        for token in tokens
    )


def check_translations(errors: list[str]) -> None:
    res = ROOT / "app/src/main/res"
    english = {}
    seen = set()
    for path in sorted((res / "values-en").glob("*.xml")):
        try:
            root = ET.parse(path).getroot()
        except (ET.ParseError, OSError, ValueError, LookupError) as exc:
            errors.append(f"[xml] values-en/{path.name}: {exc}")
            continue
        if root.tag != "resources":
            errors.append(f"[xml] Expected resources in values-en/{path.name}")
        strings = {}
        for entry in root:
            value = "".join(entry.itertext())
            if re.search(r"\bJoi\b", value):
                errors.append(f"[design] Legacy codename in values-en/{path.name}")
            if entry.tag == "string":
                key = entry.get("name")
                if not key or key in seen:
                    errors.append(f"[xml] Missing or duplicate string name {key} in values-en/{path.name}")
                seen.add(key)
                strings[key] = value
        english[path.name] = strings

    defaults = res / "values"
    for path in [defaults / "wave_strings.xml", *sorted(defaults.glob("strings_ui_*.xml"))]:
        try:
            root = ET.parse(path).getroot()
        except (ET.ParseError, OSError, ValueError, LookupError) as exc:
            errors.append(f"[xml] values/{path.name}: {exc}")
            continue
        translations = english.get(path.name)
        if translations is None:
            errors.append(f"[i18n] Missing or invalid values-en/{path.name}")
            continue
        for entry in root.findall("string"):
            key = entry.get("name")
            source = "".join(entry.itertext())
            target = translations.get(key, "")
            if not target.strip().strip('"').strip():
                errors.append(f"[i18n] Missing or empty values-en/{path.name}#{key}")
            elif placeholders(source) != placeholders(target) or (
                placeholders(source) and "%" in FORMAT_SPEC.sub("", target)
            ):
                errors.append(f"[i18n] Format mismatch in values-en/{path.name}#{key}")


def check_privacy_and_xml(errors: list[str]) -> None:
    skip_dirs = {".git", ".gradle", "build", "__pycache__"}
    check_ext = {".kt", ".kts", ".xml", ".py", ".ps1", ".md", ".yml", ".yaml", ".json", ".properties"}
    for p in sorted(ROOT.rglob("*")):
        if not p.is_file():
            continue
        if set(p.parts) & skip_dirs:
            continue
        rel = p.relative_to(ROOT).as_posix()
        for rx in FORBIDDEN_PATH_PATTERNS:
            if rx.search(rel):
                errors.append(f"[privacy] Forbidden internal/secret file path in repo: {rel}")
        if p.suffix.lower() not in check_ext or rel == "scripts/pr_guardrails.py":
            continue
        raw = p.read_bytes()
        if p.suffix.lower() == ".xml" and raw.startswith(b"\xef\xbb\xbf"):
            body = raw[3:].lstrip()
            if not body.startswith(b"<?xml"):
                errors.append(f"[xml] BOM before non-xml-prolog in {rel}")
        txt = raw.decode("utf-8", errors="ignore")
        for name, rx in SECRET_PATTERNS:
            if rx.search(txt):
                errors.append(f"[privacy] Potential '{name}' match in {rel}")


def main() -> int:
    errors: list[str] = []
    check_dependencies(errors)
    check_manifest(errors)
    check_architecture_and_design(errors)
    check_translations(errors)
    check_privacy_and_xml(errors)
    if errors:
        print("Sunaro PR guardrails FAILED:")
        for e in errors:
            print("  -", e)
        return 1
    print("Sunaro PR guardrails PASSED (deps, manifest, architecture, design system, privacy, XML & zh/en parity).")
    return 0


if __name__ == "__main__":
    sys.exit(main())
