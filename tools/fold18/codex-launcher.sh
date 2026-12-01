#!/bin/sh
profile="$HOME/.local/share/codex-fold18-layout"

if [ "$(/system/bin/getprop ro.product.model 2>/dev/null)" = "2608BPX34C" ] &&
    [ -f "$profile/overlay.py" ] && [ -f "$profile/codex_native_dialogs.py" ]; then
    export CODEX_FOLD18_LAYOUT=1 GDK_SCALE=1 GDK_DPI_SCALE=1
    mkdir -p "$HOME/.local/state"
    log="$HOME/.local/state/codex-fold18-layout.log"
    if /usr/bin/python3 -B "$profile/codex_native_dialogs.py" prepare >"$log" 2>&1; then
        /usr/bin/python3 -B "$profile/codex_native_dialogs.py" watch --pid "$$" >>"$log" 2>&1 &
    fi
    /usr/bin/python3 -B "$profile/overlay.py" "$$" >>"$log" 2>&1 &
fi

exec "$(dirname "$(readlink -f "$0")")/ChatGPT" "$@"
