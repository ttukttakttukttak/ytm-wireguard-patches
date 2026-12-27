#!/usr/bin/env python3
"""Prepend a Morphe Manager-compatible release entry to CHANGELOG.md.

Morphe Manager parses semantic-release style headings:
  # [2.8.0](<compare-or-tag-url>) (2026-12-26)
  ## [2.9.0-dev.3](<compare-or-tag-url>) (2026-12-27)
  ### ✨ New Features
  ### 🐛 Bug Fixes
  * **YouTube Music - WireGuard built-in proxy:** <description>
"""

import os
import pathlib
import re
import subprocess
import sys

CONVENTIONAL_RE = re.compile(
    r"^(feat|fix|perf|refactor|style)(?:\([^)]*\))?!?:\s*(.+)$", re.I
)
VERSION_HEADER_RE = re.compile(r"^#{1,2}\s+\[?v?([^\s\]\)]+)\]?")


def run_git(*args: str) -> str:
    res = subprocess.run(
        ["git", *args],
        capture_output=True,
        text=True,
        check=False,
    )
    return res.stdout.strip() if res.returncode == 0 else ""


def find_previous_tag(current_tag: str) -> str:
    tags = [
        t
        for t in run_git("tag", "--sort=-creatordate").splitlines()
        if t and t != current_tag
    ]
    return tags[0] if tags else ""


def collect_changes(prev_tag: str, source_ref: str) -> tuple[list[str], list[str]]:
    rev_range = f"{prev_tag}..{source_ref}" if prev_tag else source_ref
    log_out = run_git("log", "--no-merges", "--format=%s", rev_range)
    features: list[str] = []
    fixes: list[str] = []
    seen: set[str] = set()

    for line in log_out.splitlines():
        msg = line.strip()
        if not msg or "[skip ci]" in msg or "patches-bundle.json" in msg:
            continue
        m = CONVENTIONAL_RE.match(msg)
        if not m:
            continue
        kind = m.group(1).lower()
        desc = m.group(2).strip()
        if not desc or desc.lower() in seen:
            continue
        seen.add(desc.lower())
        entry = f"* **YouTube Music - WireGuard built-in proxy:** {desc}"
        if kind == "fix":
            fixes.append(entry)
        else:
            features.append(entry)

    return features, fixes


def has_version(changelog_text: str, version: str) -> bool:
    for line in changelog_text.splitlines():
        m = VERSION_HEADER_RE.match(line.strip())
        if m and m.group(1) == version:
            return True
    return False


def main() -> int:
    changelog_path = pathlib.Path(os.environ.get("CHANGELOG_PATH", "CHANGELOG.md"))
    server_url = os.environ.get("GITHUB_SERVER_URL", "").rstrip("/")
    repo = os.environ.get("REPO", "")
    release_tag = os.environ["RELEASE_TAG"]
    morphe_tag = os.environ["MORPHE_TAG"]
    version = os.environ["VERSION"]
    created_at = os.environ["CREATED_AT"]
    source_ref = os.environ.get("SOURCE_REF", "HEAD")

    date_str = created_at[:10]
    existing = changelog_path.read_text(encoding="utf-8") if changelog_path.exists() else ""

    if has_version(existing, version):
        print(f"CHANGELOG.md already contains entry for {version}; skipping prepend.")
        return 0

    prev_tag = find_previous_tag(release_tag)
    is_minor_or_major = "-" not in version and version.endswith(".0")
    heading_prefix = "#" if is_minor_or_major else "##"

    if server_url and repo:
        if prev_tag:
            link = f"{server_url}/{repo}/compare/{prev_tag}...{release_tag}"
        else:
            link = f"{server_url}/{repo}/releases/tag/{release_tag}"
        header = f"{heading_prefix} [{version}]({link}) ({date_str})"
    else:
        header = f"{heading_prefix} {version} ({date_str})"

    features, fixes = collect_changes(prev_tag, source_ref)
    if not features and not fixes:
        features.append(
            f"* **YouTube Music - WireGuard built-in proxy:** Updated upstream base to MorpheApp/morphe-patches {morphe_tag}"
        )

    lines = [header, ""]
    if features:
        lines.append("### ✨ New Features")
        lines.append("")
        lines.extend(features)
        lines.append("")
    if fixes:
        lines.append("### 🐛 Bug Fixes")
        lines.append("")
        lines.extend(fixes)
        lines.append("")

    new_block = "\n".join(lines).rstrip() + "\n"
    updated = f"{new_block}\n{existing.lstrip()}" if existing.strip() else new_block
    changelog_path.write_text(updated, encoding="utf-8")
    print(
        f"Prepended {version} ({len(features)} features, {len(fixes)} fixes) to {changelog_path}"
    )
    return 0


if __name__ == "__main__":
    sys.exit(main())
