"""Deploy or revert the Xiaomi 18 Fold layout on community Codex Android v85."""

import argparse
import hashlib
from pathlib import Path
import re
import shlex
import shutil
import subprocess


ROOT = Path(__file__).resolve().parents[2]
PACKAGE = "com.ai.codex"
MODEL = "2608BPX34C"
BASE_APK_SHA256 = "d07eec662cfac91486468610b7eea6f16cc96f1ea1c9ba841652c44cf695cf74"
LAUNCHER = "files/debian/usr/lib/chatgpt/codex-launcher"
PROFILE = "files/debian/home/codex/.local/share/codex-fold18-layout"
ORIGINAL = b'#!/bin/sh\nexec "$(dirname "$(readlink -f "$0")")/ChatGPT" "$@"\n'
RECEIVER = PACKAGE + "/com.termux.x11.LoriePreferences$Receiver"


class Device:
    def __init__(self, adb, serial):
        self.adb = adb
        candidates = []
        for row in self.run("devices").decode().splitlines()[1:]:
            fields = row.split()
            if len(fields) != 2 or fields[1] != "device" or serial and serial != fields[0]:
                continue
            candidate = fields[0]
            model = self.run("-s", candidate, "shell", "getprop ro.product.model").strip().decode()
            if model == MODEL:
                candidates.append(candidate)
        if len(candidates) != 1:
            raise ValueError("需要恰好一台已授权的 18 Fold")
        self.serial = candidates[0]
        package = self.shell("dumpsys package com.ai.codex").decode()
        if not re.search(r"\bversionCode=85\b", package) or not re.search(
            r"(?m)^\s*versionName=0\.2\.0-v85-full\s*$", package
        ):
            raise ValueError("此适配只适用于 0.2.0-v85-full")

    def run(self, *args, data=None):
        result = subprocess.run([self.adb, *args], input=data, capture_output=True, timeout=35)
        if result.returncode:
            message = (result.stderr or result.stdout).decode(errors="replace").strip()
            raise OSError(message or f"ADB exited with code {result.returncode}")
        return result.stdout

    def shell(self, command, data=None):
        return self.run("-s", self.serial, "shell", "-T", command, data=data)

    def guest(self, command, data=None):
        return self.shell(shlex.join(("run-as", PACKAGE, "sh", "-c", command)), data=data)

    def read(self, path):
        path = shlex.quote(path)
        command = shlex.join(("run-as", PACKAGE, "sh", "-c",
                              f"test -f {path} && test ! -L {path} && cat {path}"))
        value = self.run("-s", self.serial, "exec-out", command)
        if not value:
            raise OSError("无法读取预期的 Codex 文件")
        return value

    def check_apk(self):
        paths = self.shell("pm path com.ai.codex").decode().splitlines()
        if len(paths) != 1 or not paths[0].startswith("package:"):
            raise OSError("无法确定 v85 主 APK")
        path = shlex.quote(paths[0].removeprefix("package:").strip())
        if self.shell(f"sha256sum {path}").decode().split()[0] != BASE_APK_SHA256:
            raise ValueError("手机安装包与已验证的 v85 原包不符")

    def publish(self, path, data, mode=0o600):
        path = shlex.quote(path)
        digest = hashlib.sha256(data).hexdigest()
        self.guest(
            f"umask 077; temporary=$(mktemp {path}.next.XXXXXX) || exit 1; "
            "trap 'rm -f -- \"$temporary\"' EXIT; "
            f'cat > "$temporary" && test "$(sha256sum "$temporary" | cut -d " " -f 1)" = {digest} '
            f'&& chmod {mode:o} "$temporary" && mv -f -- "$temporary" {path}',
            data=data,
        )
        if self.read(path) != data:
            raise IOError("写入后的文件校验失败")

    def restore_preferences(self):
        args = ["am", "broadcast", "--user", "0", "-n", RECEIVER, "-a",
                "com.termux.x11.CHANGE_PREFERENCE"]
        for name, value in (("showAdditionalKbd", "false"), ("Reseed", "false")):
            args.extend(("--es", name, value))
        result = self.shell(shlex.join(args))
        if b'data="Done"' not in result:
            raise OSError("键盘设置恢复未确认")

    def restart(self):
        self.shell("am force-stop com.ai.codex")
        self.shell("am start -W -a android.intent.action.MAIN -n com.ai.codex/.CodexActivity")


def bytes_of(path):
    return path.read_bytes().replace(b"\r\n", b"\n")


def layout_files():
    scripts = {name: bytes_of(ROOT / "runtime/guest" / name) for name in (
        "xiaomi-18-fold-sidebar.js",
        "xiaomi-18-fold-typography.js",
        "xiaomi-18-fold-navigation.js",
        "xiaomi-18-fold-composer.js",
    )}
    scripts["codex_native_dialogs.py"] = bytes_of(ROOT / "tools/runtime/codex_native_dialogs.py")
    scripts["overlay.py"] = bytes_of(ROOT / "tools/fold18/overlay.py")
    return scripts


def install(device, current, updated):
    if current not in (ORIGINAL, updated):
        raise ValueError("启动文件与已知 v85 原版或这份适配不符")
    scripts = layout_files()
    device.check_apk()
    device.guest(f'root=$(readlink -f files/debian); share=$(readlink -f {PROFILE.rsplit("/", 1)[0]}); '
                 'test "$share" = "$root/home/codex/.local/share" && '
                 f'umask 077 && mkdir -p {PROFILE} && test -d {PROFILE} && test ! -L {PROFILE}')
    for name, data in scripts.items():
        device.publish(f"{PROFILE}/{name}", data)
    device.publish(LAUNCHER, updated, 0o755)
    print("适配文件已安装并校验。退出并重开 Codex 后生效。")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("action", choices=("status", "install", "rollback"))
    parser.add_argument("--adb", default=shutil.which("adb"))
    parser.add_argument("--serial")
    parser.add_argument("--restart", action="store_true", help="立即重启 Codex，结束该应用正在运行的任务")
    args = parser.parse_args()
    if not args.adb:
        parser.error("未找到 ADB，请将其加入 PATH 或用 --adb 指定")
    device = Device(str(args.adb), args.serial)
    updated = bytes_of(ROOT / "tools/fold18/codex-launcher.sh")
    current = device.read(LAUNCHER)
    if args.action == "status":
        if current == updated:
            try:
                matches = all(device.read(f"{PROFILE}/{name}") == data
                              for name, data in layout_files().items())
            except OSError:
                matches = False
            print("已部署当前适配" if matches else "已有适配，版本与当前源码不同")
        else:
            print("v85 原版" if current == ORIGINAL else "未知启动器")
        return
    if args.action == "install":
        install(device, current, updated)
    else:
        if current not in (ORIGINAL, updated):
            raise ValueError("启动文件与已知版本不符")
        device.publish(LAUNCHER, ORIGINAL, 0o755)
        print("已恢复原版启动文件。退出并重开 Codex 后生效。")
    if args.restart:
        device.restart()
    if args.action == "rollback":
        device.restore_preferences()


if __name__ == "__main__":
    main()
