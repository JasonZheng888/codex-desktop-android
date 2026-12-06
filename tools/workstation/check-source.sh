#!/usr/bin/env bash
# Syntax and source checks only; no Cargo/Gradle compilation or APK packaging.
set -euo pipefail
repo=$(realpath "${1:?Pass_the_WSL_checkout_path}")
python3 "$repo/tools/ci/check-source-integrity.py"
python3 -m compileall -q "$repo/runtime" "$repo/tools" "$repo/config" "$repo/tests"
bash -n "$repo/runtime/guest/codex-session.sh" "$repo/tools/workstation/prepare-linux.sh"
if [[ -f "$repo/.tooling/ktfmt-0.64.jar" ]]; then
    mapfile -d '' kotlin_files < <(find "$repo/android/app/src/main/java/com/ai/codex" \
        "$repo/android/app/src/test/java/com/ai/codex" -name '*.kt' -print0)
    /usr/lib/jvm/java-21-openjdk-amd64/bin/java -jar "$repo/.tooling/ktfmt-0.64.jar" \
        --dry-run --quiet --do-not-remove-unused-imports "${kotlin_files[@]}" > "$repo/work/kotlin-syntax.log"
    printf 'Kotlin syntax parsed: %s files\n' "${#kotlin_files[@]}"
fi
