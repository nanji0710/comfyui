#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""自动发版脚本：递增版本号、写 version.json（更新日志写入 version.json，不再修改 README）。

由 .github/workflows/release.yml 在 push 到 main 时调用。只使用 Python 标准库。
输出（写入 $GITHUB_OUTPUT）：version / code / tag / apk_name / reuse。

规则：
- 每次 push 到 main 默认递增 patch（可通过 workflow_dispatch 的 bump 输入指定 minor/major）。
- 版本基准取以下两者的较大值：仓库里的 versionName、已有的最新 v* tag，
  防止重跑或漏改时生成重复/倒退的版本号。
- 如果仓库里的 versionName 已经高于最新已发布 tag（人工预先指定了版本号），
  则直接按该版本发布、不再递增，并保留 version.json 里已有的 updateLog；
  发布并打上该 tag 后，后续 push 恢复正常的 patch 递增。
- versionCode 取 build.gradle.kts 与 version.json 的较大值再加 1，保证 App 能收到更新提示。
- 更新日志取上一个版本 tag 之后到当前 HEAD 的非合并提交（排除 release 提交）：
  优先读取提交正文里的 `- ` / `* ` 分点作为更新日志；没有分点正文时，再把提交标题按
  中文顿号 / 分号拆成多条，确保每一条更新日志是独立、清晰的一点。
"""
import json
import os
import re
import subprocess
import sys
from datetime import datetime, timedelta, timezone

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
GRADLE = os.path.join(ROOT, "android", "app", "build.gradle.kts")
VERSION_JSON = os.path.join(ROOT, "version.json")
REPO_URL = "https://github.com/nanji0710/comfyui"


def run(cmd, **kwargs):
    return subprocess.run(cmd, cwd=ROOT, text=True, encoding="utf-8", errors="replace",
                          capture_output=True, check=True, **kwargs).stdout


def parse_version(text):
    m = re.match(r"^v?(\d+)\.(\d+)(?:\.(\d+))?(?:\.(\d+))?$", text.strip())
    if not m:
        raise SystemExit(f"无法解析版本号: {text!r}")
    parts = [int(m.group(1)), int(m.group(2)), int(m.group(3) or 0)]
    return tuple(parts)


def fmt_version(parts):
    return f"{parts[0]}.{parts[1]}.{parts[2]}"


def bump(parts, kind):
    major, minor, patch = parts
    if kind == "major":
        return (major + 1, 0, 0)
    if kind == "minor":
        return (major, minor + 1, 0)
    return (major, minor, patch + 1)


def latest_version_tag():
    tags = run(["git", "tag", "--list", "v*"]).splitlines()
    best = None
    for tag in tags:
        tag = tag.strip()
        try:
            ver = parse_version(tag)
        except SystemExit:
            continue
        if best is None or ver > best[1]:
            best = (tag, ver)
    return best


def read_text(path):
    with open(path, "r", encoding="utf-8-sig", newline="") as f:
        return f.read()


def write_text(path, text):
    with open(path, "w", encoding="utf-8", newline="") as f:
        f.write(text)


def update_gradle(text, version, code):
    new_text, n1 = re.subn(r"versionCode\s*=\s*\d+", f"versionCode = {code}", text)
    new_text, n2 = re.subn(r'versionName\s*=\s*"[^"]+"', f'versionName = "{version}"', new_text)
    if n1 != 1 or n2 != 1:
        raise SystemExit(f"build.gradle.kts 版本字段替换数量异常: versionCode={n1}, versionName={n2}")
    return new_text


def clean_changelog_item(text):
    item = re.sub(r"^\s*(?:[-*•]\s+|\d+[.、)）]\s*)", "", str(text or "")).strip()
    return re.sub(r"\s+", " ", item)


def split_changelog_subject(subject):
    subject = clean_changelog_item(subject)
    if not subject:
        return []
    parts = [part.strip() for part in re.split(r"[、；;]+", subject) if part.strip()]
    return parts or [subject]


def collect_changelog(base_tag):
    if base_tag:
        log = run([
            "git", "log", f"{base_tag}..HEAD", "--no-merges",
            "--pretty=format:%s%x1f%b%x1e",
        ])
    else:
        log = run([
            "git", "log", "-20", "--no-merges",
            "--pretty=format:%s%x1f%b%x1e",
        ])
    bullets = []
    seen = set()

    def add(item):
        item = clean_changelog_item(item)
        if not item or item in seen:
            return
        seen.add(item)
        bullets.append(item)

    for record in log.split("\x1e"):
        record = record.strip("\r\n")
        if not record:
            continue
        subject, _, body = record.partition("\x1f")
        subject = subject.strip()
        if not subject:
            continue
        if "[skip ci]" in subject.lower():
            continue
        if re.match(r"^(Docs?:|chore\()", subject, re.I):
            continue
        if re.match(r"^Release \d+\.\d+\.\d+", subject, re.I):
            continue
        if subject.lower().startswith("merge "):
            continue
        body_items = []
        for line in body.splitlines():
            if re.match(r"^\s*[-*•]\s+", line):
                item = clean_changelog_item(line)
                if item:
                    body_items.append(item)
        if body_items:
            for item in body_items:
                add(item)
        else:
            for item in split_changelog_subject(subject):
                add(item)
    if not bullets:
        bullets = ["常规更新与稳定性优化"]
    return bullets


def _safe_output_value(value):
    text = str(value)
    if any(ord(ch) < 32 or ord(ch) == 127 for ch in text):
        raise SystemExit(f"发布输出包含非法控制字符: {value!r}")
    return text


def write_outputs(values):
    clean = {k: _safe_output_value(v) for k, v in values.items()}
    path = os.environ.get("GITHUB_OUTPUT")
    if path:
        with open(path, "a", encoding="utf-8") as f:
            for k, v in clean.items():
                f.write(f"{k}={v}\n")
    for k, v in values.items():
        print(f"{k}={v}")
    print("release outputs:", values)


def main():
    version_text = read_text(VERSION_JSON)
    version_obj = json.loads(version_text)
    gradle_text = read_text(GRADLE)

    name_json = str(version_obj.get("versionName", "")).strip()
    code_json = int(version_obj.get("versionCode", 0))

    m_code = re.search(r"versionCode\s*=\s*(\d+)", gradle_text)
    m_name = re.search(r'versionName\s*=\s*"([^"]+)"', gradle_text)
    if not m_code or not m_name:
        raise SystemExit("build.gradle.kts 里找不到 versionCode / versionName")
    name_gradle = m_name.group(1).strip()
    code_gradle = int(m_code.group(1))

    if name_json != name_gradle or code_json != code_gradle:
        raise SystemExit(
            "版本号不一致：version.json 是 "
            f"{name_json}/{code_json}，build.gradle.kts 是 {name_gradle}/{code_gradle}"
        )

    reuse = os.environ.get("REUSE_VERSION", "").strip() == "1"
    if reuse:
        parse_version(name_json)
        version = name_json
        code = code_json
        tag = f"v{version}"
        print(f"复用当前版本 {version} ({code})：HEAD 已经打过标签 {tag}")
        write_outputs({
            "version": version,
            "code": str(code),
            "tag": tag,
            "apk_name": f"ComfyWorkbench-{version}.apk",
            "reuse": "1",
        })
        return

    bump_kind = (os.environ.get("BUMP") or "patch").strip().lower()
    if bump_kind not in ("patch", "minor", "major"):
        raise SystemExit(f"未知 bump 类型: {bump_kind}")

    current = parse_version(name_json)
    tagged = latest_version_tag()
    base = current
    base_tag = None
    tag_ver = None
    if tagged:
        base_tag, tag_ver = tagged
        if tag_ver > base:
            base = tag_ver

    # 人工预定版本：仓库版本号领先于最新已发布 tag，直接按仓库版本发布，不自动 +1。
    preset_version = tag_ver is not None and current > tag_ver
    today = datetime.now(timezone(timedelta(hours=8))).strftime("%Y-%m-%d")
    if preset_version:
        version = name_json
        code = code_json
        tag = f"v{version}"
        date = str(version_obj.get("updateDate") or "").strip() or today
        existing_log = str(version_obj.get("updateLog") or "").strip()
        first_line = existing_log.splitlines()[0].strip() if existing_log else ""
        if existing_log and first_line.startswith(f"v{version}"):
            update_log = existing_log
        else:
            bullets = collect_changelog(base_tag)
            bullets = [b for b in bullets if not re.match(r"^(Merge |chore\(release\)|Release \d)", b)]
            if not bullets:
                bullets = ["常规更新与稳定性优化"]
            update_log = f"v{version} 更新\n" + "\n".join(f"- {b}" for b in bullets)
        print(f"检测到人工指定版本 {version}（高于最新 tag {base_tag}）：直接发布，不再递增版本号")
    else:
        version_tuple = bump(base, bump_kind)
        version = fmt_version(version_tuple)
        code = max(code_json, code_gradle) + 1
        tag = f"v{version}"
        date = today

        bullets = collect_changelog(base_tag)
        # 明确列出应排除的 release/合并提交后，仍过滤一遍常见噪音
        bullets = [b for b in bullets if not re.match(r"^(Merge |chore\(release\)|Release \d)", b)]
        if not bullets:
            bullets = ["常规更新与稳定性优化"]

        update_log = f"v{version} 更新\n" + "\n".join(f"- {b}" for b in bullets)
    apk_url = f"{REPO_URL}/releases/download/{tag}/ComfyWorkbench-{version}.apk"

    version_obj.pop("apkSha256", None)
    version_obj.update({
        "versionName": version,
        "versionCode": code,
        "updateDate": date,
        "updateLog": update_log,
        "apkDownloadUrl": apk_url,
    })
    write_text(VERSION_JSON, json.dumps(version_obj, ensure_ascii=False, indent=2) + "\n")
    write_text(GRADLE, update_gradle(gradle_text, version, code))

    print(f"准备发布版本: {version} / versionCode {code} / tag {tag}")
    print("更新日志:")
    print(update_log)
    write_outputs({
        "version": version,
        "code": str(code),
        "tag": tag,
        "apk_name": f"ComfyWorkbench-{version}.apk",
        "reuse": "0",
    })


if __name__ == "__main__":
    main()
