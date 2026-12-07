"""Reject an incomplete public source export without building or contacting a device.

Checks build modules, named APK source inputs, guest integration inputs and
Termux runtime integration. Generated native libraries, client binaries and device
qualification evidence are deliberately separate build inputs, not source.
"""
import ast
import hashlib
import json
from pathlib import Path
import re
import sys


ROOT = Path(__file__).resolve().parents[2]
REQUIRED = (
    "android/app/build.gradle",
    "version.properties",
    "runtime/termux/packages.lock.json",
    "tools/termux/package_runtime.py",
    "tools/termux/relocate_packages.py",
    "tools/termux/cli_bridge.py",
    "tools/termux/linker_compat.c",
    "android/app/src/main/java/com/ai/codex/termux/TermuxRuntime.java",
    "android/app/src/main/java/com/ai/codex/termux/SharedGitEnvironment.java",
    "android/app/src/main/java/com/ai/codex/termux/TermuxCliBridge.java",
    "android/app/src/main/AndroidManifest.xml",
    "android/app/src/main/java/com/termux/x11/CodexRuntimeService.java",
    "android/install-native/CMakeLists.txt",
    "android/install-native/install-files.c",
    "android/shell-loader/build.gradle",
    "tools/recovery/android-signing.gradle",
    "tools/provision-keyring.py",
    "config/pulseaudio/codex-pulse.pa",
    "plugins/codex-android/.codex-plugin/plugin.json",
    "plugins/codex-android/.mcp.json",
    "plugins/codex-android/scripts/server.py",
    "plugins/codex-android/scripts/phone_relay.py",
    "plugins/codex-android/skills/phone/SKILL.md",
    "tools/runtime/install_phone_mcp.py",
    "android/app/src/main/java/com/ai/codex/phone/PhoneControl.kt",
    "android/app/src/main/java/com/ai/codex/phone/PhoneSettingsActivity.kt",
    "third-party/dsh-go-phone/LICENSE",
    "third-party/dsh-go-phone/THIRD_PARTY_NOTICES.md",
    "third-party/dsh-go-phone/UPSTREAM.json",
    "plugins/codex-android/skills/android/SKILL.md",
    "vendor/termux-x11/lorie/build.gradle",
    "vendor/proot/src/GNUmakefile",
    "tools/gpu/termux-x11-upstream.json",
)


def main():
    errors = []
    checked = set()

    def require(relative, base=ROOT):
        path = (base / relative).resolve()
        path.relative_to(ROOT)
        checked.add(path)
        if not path.is_file() or not path.stat().st_size:
            errors.append("Missing or empty source: " + path.relative_to(ROOT).as_posix())

    for relative in REQUIRED:
        require(relative)
    settings = (ROOT / "android/settings.gradle").read_text(encoding="utf-8")
    for relative in re.findall(r"projectDir\s*=\s*file\('([^']+)'\)", settings):
        require(relative + "/build.gradle", ROOT / "android")

    app = (ROOT / "android/app/build.gradle").read_text(encoding="utf-8")
    # Gradle includes silently ignore absent inputs; verify explicit source names.
    for relative in re.findall(r"'((?:tools|config|plugins)/[^'*]+)'", app):
        require(relative)
    for relative in re.findall(r"rootProject\.file\('\.\./([^']+)'\)", app):
        if relative.startswith("android/native/"):
            continue  # Documented generated inputs, never copied from a device.
        path = ROOT / relative
        if path.is_dir():
            if not any(item.is_file() for item in path.rglob("*")):
                errors.append("Empty source directory: " + relative)
        else:
            require(relative)

    guest = ast.parse((ROOT / "tools/install/guest_bundle.py").read_text(encoding="utf-8"))
    source_map = next(node.value for node in guest.body if isinstance(node, ast.Assign)
                      and any(isinstance(target, ast.Name) and target.id == "SOURCES" for target in node.targets))
    for relative in ast.literal_eval(source_map):
        require(relative)

    if errors:
        print("\n".join(errors), file=sys.stderr)
        return 1
    print(f"Source integrity verified: {len(checked)} required files, Gradle modules, guest inputs and embedded Termux integration.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
