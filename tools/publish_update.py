#!/usr/bin/env python3
"""Publish collected DanyFy Beta release APKs to the in-app update portal."""

import argparse
import fcntl
import hashlib
import html
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
from urllib.parse import urljoin
from urllib.request import Request, urlopen
import zipfile


REPO = Path(__file__).resolve().parent.parent
WEB_ROOT = Path("/var/www/danyfy-builds")
BUILD_TOOLS = Path("/opt/android-sdk/build-tools/36.0.0")
VERSION_PROPS = Path("base/app/version.properties")
APK_ABIS = {
    "Universal": {"arm64-v8a", "armeabi-v7a"},
    "ARMv8": {"arm64-v8a"},
    "ARMv7": {"armeabi-v7a"},
    "TV": {"arm64-v8a", "armeabi-v7a"},
}
APK_LINKS = {"apkUrlArm64": "ARMv8", "apkUrlArm32": "ARMv7", "apkUrlUniversal": "Universal"}
UNIVERSAL_ALIAS = "DanyFy-Beta-Universal.apk"


def checksum(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def tool_output(tool, *args):
    return subprocess.run(
        [str(tool), *map(str, args)], check=True, stdout=subprocess.PIPE, text=True
    ).stdout


def signer(apk, tools):
    details = tool_output(tools / "apksigner", "verify", "--min-sdk-version", 29, "--print-certs", apk)
    certs = re.findall(r"Signer #\d+ certificate SHA-256 digest: ([0-9a-f]+)", details)
    if not certs:
        raise ValueError(f"No verified signer for {apk.name}")
    return tuple(certs)


def stage_apks(output, apk_dir, prefix, code, version, previous_apk, tools):
    release_signer = signer(previous_apk, tools)
    for variant, abis in APK_ABIS.items():
        label = variant.lower() if variant == "Universal" else variant
        apk = output / f"{prefix}-{variant}.apk"
        shutil.copyfile(apk_dir / f"{prefix}-{label}.apk", apk)
        badging = tool_output(tools / "aapt2", "dump", "badging", apk).splitlines()[0]
        if f"name='com.danyfy.beta' versionCode='{code}' versionName='{version}'" not in badging:
            raise ValueError(f"Unexpected package or version in {apk.name}")
        if signer(apk, tools) != release_signer:
            raise ValueError(f"{apk.name} cannot upgrade the installed beta because its signer differs")
        with zipfile.ZipFile(apk) as archive:
            native_abis = {
                name.split("/")[1] for name in archive.namelist()
                if name.startswith("lib/") and name.endswith("/libdanyfy_rust.so")
            }
        if native_abis != abis:
            raise ValueError(f"Unexpected audio architectures in {apk.name}: {sorted(native_abis)}")


def source_paths(source_tree):
    candidates = subprocess.check_output(
        ["git", "-C", str(REPO), "ls-files", "-z", "--cached", "--others", "--exclude-standard"]
    ).split(b"\0")
    paths = sorted({Path(os.fsdecode(raw)) for raw in candidates if raw and (REPO / os.fsdecode(raw)).is_file()})
    if not {Path("LICENSE"), VERSION_PROPS, Path("base/gradle/wrapper/gradle-wrapper.jar")} <= set(paths):
        raise ValueError("The source file list is incomplete")
    private_names = {".git", ".claude", ".codex", ".aws", ".ssh", ".env", "keystore", "local.properties", "settings.json"}
    private_suffixes = {".pem", ".key", ".p12", ".jks", ".keystore", ".apk", ".zip"}
    for path in paths:
        source = source_tree / path
        if (private_names.intersection(path.parts) or path.name.startswith(".env.")
                or path.suffix.lower() in private_suffixes):
            raise ValueError(f"Private or generated file in source list: {path}")
        if source.is_symlink() or not source.is_file() or not source.resolve().is_relative_to(source_tree):
            raise ValueError(f"Missing or linked source file: {path}")
    return paths


def stage_archives(output, source_tree, web, prefix, code, metadata):
    sources = source_paths(source_tree)
    with zipfile.ZipFile(output / f"{prefix}-src.zip", "w", zipfile.ZIP_DEFLATED) as archive:
        for path in sources:
            name = f"{prefix}-src/{path.as_posix()}"
            if path == VERSION_PROPS:
                archive.writestr(zipfile.ZipInfo(name), f"versionCode={code}\n", zipfile.ZIP_DEFLATED)
            elif path == Path("version.json"):
                archive.writestr(zipfile.ZipInfo(name), metadata, zipfile.ZIP_DEFLATED)
            else:
                archive.write(source_tree / path, name)

    with zipfile.ZipFile(output / f"{prefix}-extensions.zip", "w", zipfile.ZIP_DEFLATED) as archive:
        for path in sources:
            if path.parts[0] == "extensions-src":
                archive.write(source_tree / path, f"{prefix}-extensions/{path.as_posix()}")
        for asset in sorted((web / "extensions").iterdir()):
            if asset.is_file() and not asset.is_symlink() and asset.suffix in {".zip", ".png", ".json", ".webp", ".jpg"}:
                archive.write(asset, f"{prefix}-extensions/store/{asset.name}")


def replace_once(page, before, after):
    if page.count(before) != 1:
        raise ValueError(f"The download page is missing a unique {before!r} entry")
    return page.replace(before, after, 1)


def release_page(page, downloads, staged, old_version, version, old_code, code, notes):
    old_prefix = f"DanyFy-Beta-{old_version}"
    prefix = f"DanyFy-Beta-{version}"
    checked_assets = ("Universal.apk", "ARMv8.apk", "ARMv7.apk", "src.zip", "extensions.zip")
    if f"<h2>DanyFy Beta {version}</h2>" in page:
        # A previous attempt may have installed the page just before writing the feed.
        for suffix in checked_assets:
            asset = staged / f"{prefix}-{suffix}"
            if f'data-copy="{checksum(asset)}"' not in page:
                raise ValueError(f"The current page lists a different checksum for {asset.name}")
        return page
    start = page.index("<span>Previous Backups (Source &amp; Extensions)</span>")
    end = page.index("</details>", start)
    history = page[start:end]
    if f"{old_prefix}-src.zip" not in history:
        previous = downloads / f"{old_prefix}-src.zip"
        item = f'''            <div class="checksum-item">
              <div class="checksum-row">
                <a class="checksum-name" href="/downloads/{previous.name}" download="{previous.name}" style="color:var(--accent);text-decoration:none;">{previous.name} ({previous.stat().st_size:,} bytes)</a>
                <a class="copy-btn" href="/downloads/{old_prefix}-extensions.zip" download="{old_prefix}-extensions.zip" style="text-decoration:none;">Extensions .zip</a>
              </div>
              <div class="checksum-hash">SHA-256 src: {checksum(previous)}</div>
            </div>
'''
        insert = history.index('            <div class="checksum-item">')
        history = history[:insert] + item + history[insert:]

    def update_version(fragment):
        pattern = rf"(?<![\d.]){re.escape(old_version)}(?![\d.])"
        return re.sub(pattern, version, fragment).replace(f"· #{old_code}", f"· #{code}")

    page = update_version(page[:start]) + history + update_version(page[end:])
    notes_html = "\n" + "\n".join(f"          <li>{html.escape(note)}</li>" for note in notes) + "\n        "
    page, count = re.subn(r'(?<=<ul class="notes">).*?(?=</ul>)', lambda _: notes_html, page, flags=re.S)
    if count != 1:
        raise ValueError("The download page is missing its release notes")
    for suffix in checked_assets:
        old = downloads / f"{old_prefix}-{suffix}"
        new = staged / f"{prefix}-{suffix}"
        page = replace_once(page, f"{new.name} ({old.stat().st_size:,} bytes)", f"{new.name} ({new.stat().st_size:,} bytes)")
        old_hash, new_hash = checksum(old), checksum(new)
        page = replace_once(page, f'data-copy="{old_hash}"', f'data-copy="{new_hash}"')
        page = replace_once(page, f'<div class="checksum-hash">{old_hash}</div>', f'<div class="checksum-hash">{new_hash}</div>')
    for label, suffix, divisor, unit, opening in (
        ("Universal APK", "Universal.apk", 1024**2, "MB", "<span>"),
        ("Full Source Backup", "src.zip", 1024**2, "MB", f'<span class="addon-ver">v{version} · '),
        ("Extensions Bundle Backup", "extensions.zip", 1024, "KB", f'<span class="addon-ver">v{version} · '),
    ):
        display = (staged / f"{prefix}-{suffix}").stat().st_size / divisor
        pattern = rf"(<span>{label}</span>\s*{re.escape(opening)})[^<]+"
        page, count = re.subn(pattern, lambda match: f"{match[1]}{display:.1f} {unit}", page)
        if count != 1:
            raise ValueError(f"The download page is missing the {label} size")
    return page


def replace_file(destination, content, source=None):
    with tempfile.NamedTemporaryFile(prefix=".update-", dir=destination.parent, delete=False) as output:
        temporary = Path(output.name)
        try:
            if source is None:
                output.write(content)
            else:
                with source.open("rb") as stream:
                    shutil.copyfileobj(stream, output)
            os.fchmod(output.fileno(), 0o644)
            output.flush()
            os.fsync(output.fileno())
            temporary.replace(destination)
        finally:
            temporary.unlink(missing_ok=True)


def verify_live(web, meta, assets):
    public_root = meta["pageUrl"]
    for relative in ("version.json", "", *(f"downloads/{name}" for name in assets)):
        request = Request(urljoin(public_root, relative), headers={"Cache-Control": "no-cache"})
        with urlopen(request, timeout=20) as response:
            if relative.startswith("downloads/"):
                received = hashlib.file_digest(response, "sha256").hexdigest()
                if received != checksum(web / relative):
                    raise ValueError(f"Public checksum mismatch for {relative}")
            elif response.read() != (web / (relative or "index.html")).read_bytes():
                raise ValueError(f"The public site returned different content for {relative or 'index.html'}")
    print(f"Verified the live update feed and {len(assets)} public downloads at {public_root}")


def publish(args):
    web = args.web_root.resolve()
    source = args.source_tree.resolve()
    apk_dir = args.apk_dir or source / "base/app/build/release-apks"
    code = args.version_code
    version = f"1.0.{code}"
    prefix = f"DanyFy-Beta-{version}"
    downloads = web / "downloads"
    apk_names = [f"{prefix}-{variant}.apk" for variant in APK_ABIS]
    archived_names = [f"{prefix}-src.zip", f"{prefix}-extensions.zip"]
    assets = [*apk_names, *archived_names, UNIVERSAL_ALIAS]

    with (web.parent / ".danyfy-update.lock").open("a") as lock:
        fcntl.flock(lock, fcntl.LOCK_EX)
        live = web / "version.json"
        older = json.loads(live.read_bytes())
        old_code, old_version = older["versionCode"], older["version"]
        if code < old_code:
            raise ValueError(f"The portal already serves a newer build, {old_version}")
        if code == old_code:
            for variant, name in zip(APK_ABIS, apk_names):
                local = variant.lower() if variant == "Universal" else variant
                if checksum(apk_dir / f"{prefix}-{local}.apk") != checksum(downloads / name):
                    raise ValueError(f"The portal already serves different APK bytes for {version}")
            metadata = live.read_bytes()
            meta = older
        else:
            old_prefix = f"DanyFy-Beta-{old_version}"
            meta = dict(older, version=version, versionCode=code, notes="\n" + "\n".join(f"- {note}" for note in args.note))
            for key, variant in APK_LINKS.items():
                meta[key] = urljoin(meta["pageUrl"], f"downloads/{prefix}-{variant}.apk")
            metadata = (json.dumps(meta, indent=2) + "\n").encode()
            with tempfile.TemporaryDirectory(prefix=f"danyfy-{code}-") as staging:
                staged = Path(staging)
                stage_apks(staged, apk_dir, prefix, code, version, downloads / f"{old_prefix}-Universal.apk", args.build_tools)
                stage_archives(staged, source, web, prefix, code, metadata)
                page = release_page((web / "index.html").read_text(), downloads, staged, old_version, version, old_code, code, args.note)
                for name in [*apk_names, *archived_names]:
                    if (downloads / name).exists() and checksum(downloads / name) != checksum(staged / name):
                        raise ValueError(f"A different download already uses {name}")
                for name in [*apk_names, *archived_names]:
                    replace_file(downloads / name, None, source=staged / name)
                replace_file(downloads / UNIVERSAL_ALIAS, None, source=staged / apk_names[0])
                replace_file(web / "index.html", page.encode())
                # The updater sees the new version only after all its downloads are in place.
                replace_file(live, metadata)
        verify_live(web, meta, assets)
        replace_file(REPO / "version.json", metadata)
        version_file = REPO / VERSION_PROPS
        stored = int(version_file.read_text().strip().split("=", 1)[1])
        if stored <= code:
            replace_file(version_file, f"versionCode={code + 1}\n".encode())
        print(f"Published DanyFy Beta {version} to the in-app updater")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("version_code", type=int)
    parser.add_argument("--note", action="append", required=True, help="A release note, repeatable")
    parser.add_argument("--source-tree", type=Path, default=REPO, help="Source tree used for the release build")
    parser.add_argument("--apk-dir", type=Path, help="Override the location of collectApks outputs")
    parser.add_argument("--web-root", type=Path, default=WEB_ROOT)
    parser.add_argument("--build-tools", type=Path, default=BUILD_TOOLS)
    args = parser.parse_args()
    try:
        publish(args)
    except (OSError, ValueError, subprocess.CalledProcessError) as error:
        raise SystemExit(str(error)) from None


if __name__ == "__main__":
    main()
