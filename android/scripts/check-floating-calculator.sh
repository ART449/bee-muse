#!/usr/bin/env bash
# Linux x86_64, Android SDK and KVM. All device commands address a new disposable AVD.
set -euo pipefail
: "${ANDROID_HOME:?Set ANDROID_HOME to the Android SDK}"
android_dir=$(cd "$(dirname "$0")/.." && pwd)
proof_dir=${1:?Pass an output directory for the emulator evidence}
mkdir -p "$proof_dir"
proof_dir=$(cd "$proof_dir" && pwd)
work=$(mktemp -d)
export ANDROID_AVD_HOME="$work/avds"
mkdir "$ANDROID_AVD_HOME"
avd="BeeOverlay-$BASHPID"
image='system-images;android-36;google_apis;x86_64'
port=$(python3 - <<'PY'
import socket
for port in range(5554, 5586, 2):
    with socket.socket() as console, socket.socket() as adb:
        try:
            console.bind(('127.0.0.1', port))
            adb.bind(('127.0.0.1', port + 1))
        except OSError:
            continue
        print(port)
        break
else:
    raise SystemExit("No free emulator port pair")
PY
)
serial="emulator-$port"
device=(adb -s "$serial")
emulator_pid=''
ours=false
cleanup() {
    local status=$?
    if [[ "$ours" == true ]]; then
        "${device[@]}" logcat -d -s BeeMuseOverlayProof AndroidRuntime TestRunner > "$proof_dir/logcat.txt" || true
        if [[ $status != 0 ]]; then
            "${device[@]}" exec-out screencap -p > "$proof_dir/fallo.png" || true
            if "${device[@]}" shell run-as com.iartlabs.beemuse test -f files/overlay-proof/fallo-en-la-prueba.png; then
                "${device[@]}" exec-out run-as com.iartlabs.beemuse cat files/overlay-proof/fallo-en-la-prueba.png \
                    > "$proof_dir/fallo-en-la-prueba.png" || true
            fi
        fi
    fi
    if [[ -n "$emulator_pid" ]]; then
        kill "$emulator_pid" 2>/dev/null || true
        wait "$emulator_pid" 2>/dev/null || true
    fi
    rm -rf -- "$work"
}
trap cleanup EXIT

calculator="$work/calculator.apk"
curl -fsSL --retry 3 -o "$calculator" https://github.com/FossifyOrg/Calculator/releases/download/1.4.0/calculator-10-foss-release.apk
printf '%s  %s\n' '7c5443c22d6d62c67dfe80df33ea9161ff0fa440f92590bcb45d7008b57613ed' "$calculator" | sha256sum -c -
[[ -r /dev/kvm && -w /dev/kvm ]]
printf 'no\n' | avdmanager create avd -n "$avd" -k "$image" -d pixel_5
"$ANDROID_HOME/emulator/emulator" -avd "$avd" -port "$port" -no-window -no-audio -no-boot-anim \
    -no-snapshot -accel on -gpu swiftshader_indirect -cores 2 -memory 2048 \
    -camera-back none -camera-front none > "$proof_dir/emulator.log" 2>&1 &
emulator_pid=$!
deadline=$((SECONDS + 420))
until [[ "$(timeout 5 "${device[@]}" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r' || true)" == 1 ]]; do
    if (( SECONDS >= deadline )) || ! kill -0 "$emulator_pid" 2>/dev/null; then
        tail -40 "$proof_dir/emulator.log"
        exit 1
    fi
    sleep 2
done
actual_avd=$("${device[@]}" emu avd name | tr -d '\r' | head -1)
[[ "$actual_avd" == "$avd" ]]
ours=true
"${device[@]}" shell wm dismiss-keyguard
"${device[@]}" install -r "$calculator"
"${device[@]}" install -r "$android_dir/app/build/outputs/apk/debug/app-debug.apk"
"${device[@]}" install -r -t "$android_dir/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk"
"${device[@]}" shell am instrument -w -r -e class com.iartlabs.beemuse.FloatingCalculatorTest \
    com.iartlabs.beemuse.test/androidx.test.runner.AndroidJUnitRunner | tee "$proof_dir/instrumentation.txt"
grep -Eq '^OK \(1 test\)' "$proof_dir/instrumentation.txt"
for name in 01-calculadora-cero.png 02-orden-sobre-calculadora.png 03-calculadora-siete.png resultado.json; do
    "${device[@]}" exec-out run-as com.iartlabs.beemuse cat "files/overlay-proof/$name" > "$proof_dir/$name"
    test -s "$proof_dir/$name"
done
python3 - "$proof_dir/resultado.json" <<'PY'
import json, sys
with open(sys.argv[1], encoding="utf-8") as file:
    result = json.load(file)
assert (result["package"], result["readout_id"], result["before"], result["after"]) == (
    "org.fossify.math", "org.fossify.math:id/result", "0", "7")
print(result["receipt"]["result"])
PY
