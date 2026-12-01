"""Start the 18 Fold layout overlay inside the existing v85 guest."""

import argparse
import asyncio
import itertools
import json
import os
from pathlib import Path
import subprocess
from urllib.error import URLError
from urllib.request import ProxyHandler, build_opener

import websockets
from websockets.exceptions import WebSocketException


TARGET_URL = "app://-/index.html"
DEBUG_HOST = "127.0.0.1:9223"
LAYOUT_SCRIPTS = (
    "xiaomi-18-fold-sidebar.js",
    "xiaomi-18-fold-typography.js",
    "xiaomi-18-fold-navigation.js",
    "xiaomi-18-fold-composer.js",
)
PREFERENCES = (
    "/system/bin/cmd", "activity", "broadcast", "--user", "0", "-n",
    "com.ai.codex/com.termux.x11.LoriePreferences$Receiver", "-a",
    "com.termux.x11.CHANGE_PREFERENCE",
)


def set_display_preferences(**settings):
    command = list(PREFERENCES)
    for name, value in settings.items():
        command.extend(("--es", name, value))
    completed = subprocess.run(command, capture_output=True, text=True, timeout=7)
    if completed.returncode or 'data="Done"' not in completed.stdout:
        raise OSError("Codex display preference update failed")


def main_page():
    opener = build_opener(ProxyHandler({}))
    with opener.open("http://" + DEBUG_HOST + "/json/list", timeout=3) as response:
        targets = json.load(response)
    matches = [item["webSocketDebuggerUrl"] for item in targets
               if item.get("type") == "page" and item.get("url") == TARGET_URL
               and item.get("webSocketDebuggerUrl", "").startswith("ws://" + DEBUG_HOST + "/devtools/page/")]
    if len(matches) != 1:
        raise LookupError("Codex desktop page not ready")
    return matches[0]


class Desktop:
    def __init__(self, socket):
        self.socket = socket
        self.ids = itertools.count(1)

    async def request(self, method, **parameters):
        ident = next(self.ids)
        await self.socket.send(json.dumps({"id": ident, "method": method, "params": parameters}))
        async with asyncio.timeout(4):
            while True:
                reply = json.loads(await self.socket.recv())
                if reply.get("id") == ident:
                    break
        result = reply.get("result", {})
        if "error" in reply or "exceptionDetails" in result:
            raise RuntimeError("Codex desktop layout request failed")
        return result

    async def has_mobile_layout(self):
        result = await self.request(
            "Runtime.evaluate", returnByValue=True,
            expression="""location.href !== "app://-/index.html" || Boolean(
                globalThis.__codexXiaomi18FoldSidebar &&
                globalThis.__codexXiaomi18FoldTypography &&
                globalThis.__codexXiaomi18FoldNavigation &&
                globalThis.__codexXiaomi18FoldComposer
            )""",
        )
        return result.get("result", {}).get("value")


async def watch(client_pid):
    layout = "\n".join(Path(__file__).with_name(name).read_text(encoding="utf-8")
                       for name in LAYOUT_SCRIPTS)
    layout = 'if (location.href === "app://-/index.html") {\n' + layout + '\n}'
    # Keep the editor above the Android keyboard without reloading Android
    # preferences during each IME transition.
    set_display_preferences(Reseed="true", showAdditionalKbd="false")
    while True:
        try:
            os.kill(client_pid, 0)
        except ProcessLookupError:
            return
        try:
            url = await asyncio.to_thread(main_page)
            async with websockets.connect(url, open_timeout=3) as socket:
                desktop = Desktop(socket)
                while True:
                    if not await desktop.has_mobile_layout():
                        await desktop.request("Runtime.evaluate", expression=layout)
                    await asyncio.sleep(1)
        except (URLError, OSError, TimeoutError, LookupError, RuntimeError, WebSocketException):
            await asyncio.sleep(1.5)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("client_pid", type=int)
    args = parser.parse_args()
    if args.client_pid <= 1:
        parser.error("Expected the desktop client PID")
    asyncio.run(watch(args.client_pid))
