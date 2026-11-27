#!/data/data/com.termux/files/usr/bin/bash
set -eu
handoff=$1
job=$2
project_root=$3
task=$4
kind=$5
export ANDROID_HOME="${ANDROID_HOME:-$HOME/.local/share/pocket-sdk}"
export ANDROID_SDK_ROOT="$ANDROID_HOME"
export JAVA_HOME="${JAVA_HOME:-$PREFIX/lib/jvm/java-21-openjdk}"
mkdir -p "$HOME/AIDE/jobs"
work=$(mktemp -d "$HOME/AIDE/jobs/$job.XXXXXX")
trap 'rm -rf -- "$work"' EXIT
mkdir "$work/checkout"
exec > "$handoff/log.txt" 2>&1
cp "$handoff/source.tar" "$work/source.tar"
cd "$work"
echo "$6  source.tar" | sha256sum -c -
tar -xf source.tar -C "$work/checkout"
rm -f source.tar
rm -f "$handoff/source.tar"
cd "$work/checkout/$project_root"
wrapper_dir="$PWD"
while [[ ! -f "$wrapper_dir/gradlew" && "$wrapper_dir" != "$work/checkout" ]]; do
    wrapper_dir=$(dirname "$wrapper_dir")
done
if [[ ! -f "$wrapper_dir/gradlew" || ! -f "$wrapper_dir/gradle/wrapper/gradle-wrapper.jar" ]]; then
    echo '所选工程及其上级目录缺少仓库 Gradle Wrapper。'
    exit 2
fi
version=$(sed -nE 's/.*gradle-([0-9]+\.[0-9]+)(\.[0-9]+)?-(all|bin)\.zip.*/\1/p' "$wrapper_dir/gradle/wrapper/gradle-wrapper.properties" | head -1)
if [[ "$version" =~ ^(7\.|8\.[0-4]$) && -x "$PREFIX/lib/jvm/java-17-openjdk/bin/java" ]]; then
    export JAVA_HOME="$PREFIX/lib/jvm/java-17-openjdk"
fi
export PATH="$JAVA_HOME/bin:$PATH"
echo "Gradle Wrapper $version · $task · $(uname -m) · uid=$(id -u)"
aapt=$(command -v aapt2) || { echo '请先在 Termux 环境中安装 aapt2'; exit 2; }
# Ignore prebuilt APKs and JUnit fixtures already shipped in an upstream checkout.
touch "$work/started"
set +e
extra=()
if [[ "$kind" == sandbox ]]; then
    cp -r "$handoff/kit" "$work/kit" || exit 2
    extra=(--init-script "$work/kit/sandbox.gradle" "-Daide.sandbox.kit=$work/kit" "-Daide.sandbox.suffix=$7")
fi
bash "$wrapper_dir/gradlew" "$task" "${extra[@]}" --console=plain --no-daemon --max-workers=2 -Dorg.gradle.vfs.watch=false "-Pandroid.aapt2FromMavenOverride=$aapt" -Pkotlin.compiler.execution.strategy=in-process
result=$?
set -e
cd "$work/checkout"
if [[ "$kind" == test ]]; then
    find . -type f -cnewer "$work/started" -path '*/test-results/*/TEST-*.xml' -print0 > "$work/outputs"
    while IFS= read -r -d '' report; do
        dest="$handoff/reports/${report#./}"
        mkdir -p "$(dirname "$dest")"
        cp -- "$report" "$dest"
    done < "$work/outputs"
elif [[ $result == 0 ]]; then
    find . -type f -cnewer "$work/started" -path '*/outputs/apk/*.apk' -print0 > "$work/outputs"
    while IFS= read -r -d '' apk; do
        dest="$handoff/apks/${apk#./}"
        mkdir -p "$(dirname "$dest")"
        cp -- "$apk" "$dest"
        echo "APK ${apk#./}"
    done < "$work/outputs"
fi
exit "$result"
