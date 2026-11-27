set -eu
handoff=$1
action=$2
input_hash=$3
tool_hash=$4
exec 3>&1
exec >"$handoff/rebuild.log" 2>&1
export JAVA_HOME="${JAVA_HOME:-$PREFIX/lib/jvm/java-21-openjdk}"
export PATH="$JAVA_HOME/bin:$PATH"
packages=()
command -v java >/dev/null || packages+=(openjdk-21)
command -v aapt2 >/dev/null || packages+=(aapt2)
if (( ${#packages[@]} )); then timeout 240 pkg install -y "${packages[@]}"; fi
work=$(mktemp -d "$HOME/.aide-rebuild.XXXXXXXX")
trap 'rm -rf -- "$work"' EXIT
cd "$work"
cp "$handoff/apktool.jar" tool.jar
cp "$handoff/input" input
printf '%s  %s\n' "$tool_hash" tool.jar "$input_hash" input | sha256sum -c -
tool=(java -Xmx640m -XX:ActiveProcessorCount=2 -Djava.awt.headless=true -jar "$work/tool.jar")
if [[ "$action" == decode ]]; then
    timeout -k 5 600 "${tool[@]}" d -j 2 -p "$work/framework" -o project input
    test -f project/apktool.yml
    test -f project/AndroidManifest.xml
    jar cMf result -C project .
else
    mkdir project
    (cd project && jar xf ../input)
    if [[ "$5" == 1 ]]; then
        sed -i -e '/^  packageId: 0$/d' -e '/^  packageName: *$/d' project/apktool.yml
    fi
    timeout -k 5 600 "${tool[@]}" b -j 2 -p "$work/framework" --aapt "$(command -v aapt2)" -o "$work/result" project
fi
hash=$(sha256sum result)
cp result "$handoff/result"
printf 'APKTOOL_OK %s\n' "${hash%% *}" >&3
