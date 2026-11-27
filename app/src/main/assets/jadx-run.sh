set -eu
handoff=$1
kit_hash=$2
kind=$3
export JAVA_HOME="${JAVA_HOME:-$PREFIX/lib/jvm/java-21-openjdk}"
export PATH="$JAVA_HOME/bin:$PATH"
if ! command -v java >/dev/null || ! command -v jar >/dev/null; then
    timeout 240 pkg install -y openjdk-21 > "$handoff/setup.log" 2>&1 || { echo 'OpenJDK 21 安装失败，请检查 Termux 软件源'; exit 1; }
fi
work=$(mktemp -d "$HOME/.aide-jadx.XXXXXXXX")
trap 'rm -rf -- "$work"' EXIT
cd "$work"
cp "$handoff/kit" tool.bin
echo "$kit_hash  tool.bin" | sha256sum -c - >/dev/null
if [[ "$kind" != smali ]]; then
    jar xf tool.bin lib
fi
mkdir -p home view
partial=0
deadline=$((SECONDS + 600))
for apk in "$handoff"/part-*.apk; do
    name=$(basename "$apk" .apk)
    echo "$name" > "$handoff/progress"
    remaining=$((deadline - SECONDS))
    if (( remaining <= 0 )); then partial=1; break; fi
    if [[ "$kind" == smali ]]; then
        jar tf "$apk" | grep -E '^classes([2-9]|[1-9][0-9]+)?\.dex$' > dex-list || true
        while IFS= read -r dex; do
            remaining=$((deadline - SECONDS))
            if (( remaining <= 0 )); then partial=1; break; fi
            timeout -k 5 "$remaining" java -Xmx512m -cp "$work/tool.bin" com.android.tools.smali.baksmali.Main \
                disassemble "$apk/$dex" -j 2 -o "$work/view/$name/$dex" >> "$handoff/jadx.log" 2>&1 || partial=1
        done < dex-list
    elif ! timeout -k 5 "$remaining" java -Xmx512m -XX:ActiveProcessorCount=2 "-Duser.home=$work/home" -Djava.awt.headless=true \
        -cp "$work/lib/*" jadx.cli.JadxCLI -j 2 --log-level error -d "$work/view/$name" "$apk" >> "$handoff/jadx.log" 2>&1; then
        partial=1
    fi
done
# Keep text for the IDE; source APKs already contain the original binary resources.
find view -type f ! \( -name '*.java' -o -name '*.xml' -o -name '*.json' -o -name '*.txt' -o -name '*.smali' \) -delete
if ! find view -type f -print -quit | grep -q .; then echo '未生成可查看的文件（资源分包可能不含 DEX）'; tail -c 1500 "$handoff/jadx.log"; exit 1; fi
jar cf output.zip -C view .
cp output.zip "$handoff/result.tmp"
mv "$handoff/result.tmp" "$handoff/result.zip"
echo "JADX_COMPLETE $partial"
