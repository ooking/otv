#!/usr/bin/env bash
# Local Android TV only. Never use the default adb target.
set -euo pipefail
cd "$(dirname "$0")"
source shell/_common.sh
usage() {
    echo '用法: ./dev.sh [tv|quick|youtube|player [视频ID]|channels|guide|stop] [--no-build] [--no-log]'
}
fail() { echo "$*" >&2; exit 1; }
page=tv
video=
build=yes
logs=yes
case "${1:-}" in
    tv|quick|youtube|player|channels|guide|stop) page="$1"; shift ;;
    help|-h|--help) usage; exit 0 ;;
esac
while (( $# )); do
    case "$1" in
        --no-build) build=no ;;
        --no-log) logs=no ;;
        *) [[ "$page" == player && -z "$video" && "$1" =~ ^[A-Za-z0-9_-]{11}$ ]] || { usage; exit 2; }
           video="$1" ;;
    esac
    shift
done

sdk="${OTV_EMULATOR_SDK:-/opt/homebrew/share/android-commandlinetools}"
adb_bin="$(command -v adb || true)"
[[ -x "$adb_bin" ]] || adb_bin="$sdk/platform-tools/adb"
[[ -x "$adb_bin" ]] || fail '找不到 adb，请安装 Android Platform Tools'
avd=OTV_API31
port=5580
serial="emulator-$port"
package=com.xiaomitv.dtmb.debug
target() { "$adb_bin" -s "$serial" "$@"; }
is_otv() { [[ "$(target emu avd name 2>/dev/null | tr -d '\r' | head -1)" == "$avd" ]]; }
if [[ "$page" == stop ]]; then
    is_otv || fail "未找到 $serial 上的 $avd"
    target emu kill
    exit
fi
apk=app/build/outputs/apk/debug/app-debug.apk
if [[ "$build" == yes ]]; then
    setup_java_env
    ./gradlew :app:assembleDebug
fi
[[ -f "$apk" ]] || fail '没有 Debug APK，请去掉 --no-build'
if ! is_otv; then
    if "$adb_bin" devices | awk -v id="$serial" '$1==id {found=1} END {exit !found}'; then
        fail "$serial 已被占用，未尝试安装"
    fi
    ini="${ANDROID_AVD_HOME:-$HOME/.android/avd}/$avd.ini"
    [[ -x "$sdk/emulator/emulator" && -f "$ini" ]] || fail "请先配置 $avd 和 OTV_EMULATOR_SDK，参见 docs/getting-started.md"
    avd_dir="$(sed -n 's/^path=//p' "$ini")"
    [[ -f "$avd_dir/config.ini" ]] || fail "找不到 $avd_dir，请检查数据盘是否已挂载"
    mkdir -p build
    echo "正在启动 $avd，模拟器日志位于 build/otv-emulator.log"
    ANDROID_HOME="$sdk" ANDROID_SDK_ROOT="$sdk" nohup "$sdk/emulator/emulator" \
        -avd "$avd" -port "$port" -no-snapshot -no-boot-anim -no-metrics -gpu auto \
        >build/otv-emulator.log 2>&1 </dev/null &
    emulator_pid=$!
fi
for ((i=0; i<150; i++)); do
    if [[ "$(target shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" == 1 ]]; then break; fi
    if [[ -n "${emulator_pid:-}" ]] && ! kill -0 "$emulator_pid" 2>/dev/null; then
        tail -20 build/otv-emulator.log >&2
        fail '模拟器启动失败'
    fi
    sleep 2
done
(( i < 150 )) || fail '等待启动超时，请查看 build/otv-emulator.log'
is_otv || fail "无法确认 $serial 为 $avd，已停止"
target install -r "$apk"
args=(-W -S -n "$package/com.xiaomitv.dtmb.DebugTvActivity" --es page "$page")
if [[ -n "$video" ]]; then args+=(--es video "$video"); fi
target shell am start "${args[@]}"
if [[ "$logs" == yes ]]; then
    pid="$(target shell pidof -s "$package" | tr -d '\r')"
    [[ "$pid" =~ ^[0-9]+$ ]] || fail '应用未启动，请查看 adb -s emulator-5580 logcat -b crash'
    echo '按 Ctrl+C 退出日志，模拟器保持运行。'
    target logcat --pid="$pid" -v time
fi
