#!/data/data/com.termux/files/usr/bin/bash
set -euo pipefail
cd "$(dirname "$0")"
sdk="$(cat .pocket-sdk)"
case "$sdk" in 36|37.2) ;; *) echo "Unsupported SDK: $sdk" >&2; exit 2;; esac
export ANDROID_HOME="${ANDROID_HOME:-$HOME/.local/share/pocket-sdk}"
export JAVA_HOME="${JAVA_HOME:-$PREFIX/lib/jvm/java-21-openjdk}"
if [[ "${1:-}" = setup ]]; then
  apt-get update
  DEBIAN_FRONTEND=noninteractive apt-get install -y -o Dpkg::Options::=--force-confold openssl libc++ openjdk-21 aapt2 unzip curl
  aapt2 version
  mkdir -p "$ANDROID_HOME/cmdline-tools"
  if [[ ! -f "$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" ]]; then
    stage="$(mktemp -d "$ANDROID_HOME/cmdline-tools/install.XXXXXX")"
    trap 'rm -rf -- "$stage"' EXIT
    curl -fL --retry 2 https://dl.google.com/android/repository/commandlinetools-linux-15859902_latest.zip -o "$stage/tools.zip"
    echo "4e4c464f145a7512b57d088ac6c278c03c9eea610886b35a5e0804e74eedf583  $stage/tools.zip" | sha256sum -c -
    unzip -q "$stage/tools.zip" -d "$stage"
    mv -T "$stage/cmdline-tools" "$ANDROID_HOME/cmdline-tools/latest"
    rm "$stage/tools.zip"
    rmdir "$stage"
    trap - EXIT
  fi
  bash "$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" --sdk_root="$ANDROID_HOME" "platforms;android-$sdk" "build-tools;36.0.0" "build-tools;37.0.0"
  exit
fi
if [[ ! -x "$JAVA_HOME/bin/java" || ! -f "$ANDROID_HOME/platforms/android-$sdk/android.jar" ]] || ! command -v aapt2 >/dev/null; then
  echo "缺少构建工具。请在本工程目录运行 bash build-phone.sh setup，查看并接受 SDK 许可。" >&2
  exit 3
fi
case "${1:-debug}" in
  debug) task=:app:assembleDebug;;
  release) task=:app:assembleRelease;;
  *) echo "Use debug, release, or setup" >&2; exit 2;;
esac
bash gradlew --no-daemon --console=plain -Dorg.gradle.vfs.watch=false -Pandroid.aapt2FromMavenOverride="$(command -v aapt2)" "$task"