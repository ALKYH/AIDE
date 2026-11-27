base="${ANDROID_HOME:-$HOME/.local/share/pocket-sdk}"
jdk="${JAVA_HOME:-$PREFIX/lib/jvm/java-21-openjdk}"
missing=""
detail() { printf 'AIDE_TOOL %s · %s\n' "$1" "$2"; }
if version=$("$jdk/bin/javac" -version 2>&1); then detail JDK "$version"; else detail JDK 未安装; missing="OpenJDK"; fi
if version=$(aapt2 version 2>/dev/null); then detail aapt2 "$version"; else detail aapt2 未安装; missing="$missing aapt2"; fi
if [ -r "$base/platforms/android-$1/android.jar" ]; then detail SDK "Android $1"; else detail SDK "缺少 Android $1"; missing="$missing SDK"; fi
detail SDK目录 "$base"
if [ -d "$base/build-tools/37.0.0" ]; then detail Build-Tools 37.0.0; else detail Build-Tools "缺少 37.0.0"; missing="$missing Build-Tools"; fi
if [ -w /sdcard/Download ]; then detail 共享下载目录 可写; else detail 共享下载目录 不可写; missing="$missing 共享存储权限"; fi
gradle_cache="${GRADLE_USER_HOME:-$HOME/.gradle}"
versions=""
for launcher in "$gradle_cache"/wrapper/dists/*/*/gradle-*/bin/gradle; do
    [ -f "$launcher" ] || continue
    dist="${launcher%/bin/gradle}"; version="${dist##*/gradle-}"
    case " $versions " in *" $version "*) ;; *) versions="${versions:+$versions }$version";; esac
done
detail "Gradle Wrapper 缓存" "${versions:-尚无已解压的版本}"
detail 架构 "$(uname -m)"
printf 'AIDE_ENV=%s\n' "$missing"
