set -euo pipefail
# Called with a fixed category from the AIDE settings screen.
home=$(cd -P -- "$HOME" && pwd -P)
case "$target" in scan|sdk|managed|shared) ;; *) exit 2 ;; esac
if [[ "$target" != scan ]]; then
    exec 9>>"$home/.aide-environment.lock"
    flock -xn 9 || { echo '有 AIDE 环境任务正在运行，请稍后重试。' >&2; exit 2; }
    if pgrep -f '[o]rg.gradle.launcher|[G]radleWrapperMain|[S]dkManagerCli' >/dev/null; then
        echo '请先结束 Termux 中的 Gradle 或 SDK Manager 任务。' >&2; exit 2
    fi
fi

measure() {
    local group=$1 path kb total=0
    shift
    [[ "$target" == scan || "$target" == "$group" ]] || return 0
    for path in "$@"; do
        [[ -e "$path" || -L "$path" ]] || continue
        # Never traverse a redirected cache root or a symlink in its ancestry.
        [[ -d "$path" && "$(realpath -e -- "$path")" == "$path" && "$path" == "$home/"* ]] || {
            echo "$group 中存在重定向或异常目录，已跳过操作。" >&2; return 1
        }
        kb=$(du -skx -- "$path")
        total=$((total + ${kb%%[[:space:]]*} * 1024))
    done
    printf '%s %s\n' "$group" "$total"
    if [[ "$target" == "$group" ]]; then
        for path in "$@"; do
            [[ -d "$path" ]] || continue
            [[ "$(realpath -e -- "$path")" == "$path" && "$path" == "$home/"* ]] || return 1
            rm -rf --one-file-system -- "$path"
        done
    fi
}
sdk="$home/.local/share/pocket-sdk"
managed="$home/.local/share/aide-gradle"
measure sdk "$sdk/cmdline-tools/latest" "$sdk/platforms/android-36" "$sdk/platforms/android-37.2" "$sdk/build-tools/36.0.0" "$sdk/build-tools/37.0.0" "$sdk/platform-tools"
measure managed "$managed/caches" "$managed/wrapper/dists"
measure shared "$home/.gradle/caches" "$home/.gradle/wrapper/dists"
