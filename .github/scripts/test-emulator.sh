#!/usr/bin/env bash
set -euo pipefail

# Every command targets the disposable emulator selected by the caller.
[[ ${ANDROID_SERIAL:?Select the test emulator} =~ ^emulator-[0-9]+$ ]]
device=(adb -s "$ANDROID_SERIAL")
[[ $("${device[@]}" shell getprop ro.kernel.qemu | tr -d '\r') == 1 ]]
[[ $("${device[@]}" shell id -u | tr -d '\r') == 2000 ]]

package=com.ritelt.regionoverride.debug
namespace=com.riteldevelopment.carriertestoverride
apk_dir=${1:-app/build/outputs/apk}
"${device[@]}" install -r -t "$apk_dir/debug/app-debug.apk"
"${device[@]}" install -r -t "$apk_dir/androidTest/debug/app-debug-androidTest.apk"

apk_path() {
    "${device[@]}" shell pm path "$1" | tr -d '\r' | sed -n 's/^package://p'
}
app_apk=$(apk_path "$package")
test_apk=$(apk_path "$package.test")
[[ -n $app_apk && -n $test_apk ]]

probe() {
    local result
    if ! result=$("${device[@]}" shell "CLASSPATH=$app_apk:$test_apk app_process / $namespace.ShellLeaseProbe $1 $2" | tr -d '\r'); then
        "${device[@]}" logcat -b crash -t 60 -d
        return 1
    fi
    echo "$result"
    grep -Fxq "Lease probe passed: $1 $2" <<< "$result"
}

# Simulated caller UIDs from two Android users. No subscription or carrier service is contacted.
probe acquire 10123
probe conflict 1010123
probe release 1010123
probe check 10123
probe release 10123
probe acquire 1010123
probe release 1010123

result=$("${device[@]}" shell am instrument -w "$package.test/androidx.test.runner.AndroidJUnitRunner" | tr -d '\r')
echo "$result"
grep -Eq '^OK \([1-9][0-9]* tests?\)$' <<< "$result"

"${device[@]}" shell am force-stop --user 0 "$package"
launch=$("${device[@]}" shell am start --user 0 -W -a android.intent.action.MAIN \
    -c android.intent.category.LAUNCHER -n "$package/$namespace.MainActivity" | tr -d '\r')
echo "$launch"
grep -Fxq 'Status: ok' <<< "$launch"
grep -Fxq 'LaunchState: COLD' <<< "$launch"
"${device[@]}" shell pidof "$package:ui"
