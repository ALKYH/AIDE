// Runs inside Android's isolated JS engine. All filesystem operations below target MEMFS.
globalThis.window = globalThis;
globalThis.console ??= {log() {}, warn() {}, error() {}};
globalThis.TextDecoder ??= class {
    decode(bytes = []) {
        let text = "";
        for (let i = 0; i < bytes.length;) {
            const lead = bytes[i++];
            if (lead < 128) { text += String.fromCharCode(lead); continue; }
            const count = lead < 224 ? 1 : lead < 240 ? 2 : 3;
            let point = lead & (127 >> (count + 1));
            if (lead < 194 || lead > 244) { text += "\ufffd"; continue; }
            let j = 0;
            while (j < count && (bytes[i] & 192) === 128) {
                point = (point << 6) | (bytes[i++] & 63);
                j++;
            }
            text += j === count && point >= [0,128,2048,65536][count] &&
                point <= 0x10ffff && !(point >= 0xd800 && point <= 0xdfff)
                ? String.fromCodePoint(point) : "\ufffd";
        }
        return text;
    }
};

async function runAgentPython() {
    const take = name => android.consumeNamedDataAsArrayBuffer(name);
    const request = JSON.parse(new TextDecoder().decode(new Uint8Array(await take("request"))));
    const entropy = new Uint8Array(await take("entropy"));
    let used = 0;
    globalThis.crypto ??= {getRandomValues(view) {
        const target = new Uint8Array(view.buffer, view.byteOffset, view.byteLength);
        if (target.length > entropy.length - used) throw new Error("随机数据已用尽");
        target.set(entropy.subarray(used, used + target.length));
        used += target.length;
        return view;
    }};
    const output = [];
    let clipped = false;
    function capture(bytes) {
        for (const byte of bytes) {
            if (output.length < 12288) output.push(byte);
            else clipped = true;
        }
    }
    const compiled = await WebAssembly.compile(await take("interpreter"));
    const mp = await loadMicroPython({compiled, heapsize: request.heap, linebuffer: false,
        stdin: () => null, stdout: capture, stderr: capture});
    const fs = mp.FS;
    fs.mkdir("/work");
    fs.mkdir("/input");
    for (const [index, name] of (request.inputs || []).entries()) {
        fs.writeFile("/input/" + name, new Uint8Array(await take("input-" + index)));
    }
    const original = new Map();
    const hex = Array.from({length: 256}, (_, i) => i.toString(16).padStart(2, "0"));
    function fromHex(s) {
        const bytes = new Uint8Array(s.length / 2);
        const nibble = code => code <= 57 ? code - 48 : code - 87;
        for (let i = 0; i < bytes.length; i++) {
            bytes[i] = nibble(s.charCodeAt(2*i)) * 16 + nibble(s.charCodeAt(2*i+1));
        }
        return bytes;
    }
    // Install into a disposable directory outside the writable snapshot.
    fs.mkdir("/packages");
    for (const [name, code] of Object.entries(request.modules || {})) {
        const path = "/packages/" + name;
        fs.mkdirTree(path.slice(0, path.lastIndexOf("/")));
        fs.writeFile(path, code);
    }
    for (const entry of request.files) {
        const path = "/work/" + entry.p;
        if (entry.b === undefined) fs.mkdir(path);
        else {
            const bytes = fromHex(entry.b);
            fs.writeFile(path, bytes);
            if (request.project) original.set(entry.p, bytes);
        }
    }
    fs.chdir("/work");
    if (!fs.analyzePath("/work/lib").exists) fs.mkdir("/work/lib");
    const files = [];
    let total = 0;
    function save(dir) {
        for (const name of fs.readdir("/work/" + dir)) {
            if (name === "." || name === "..") continue;
            const p = dir + name;
            const absolute = "/work/" + p;
            if (files.length >= 128 || p.length > 192 || p.split("/").length > 12)
                throw new Error("虚拟目录超过条目、路径或层级上限");
            const node = fs.lstat(absolute);
            if (fs.isDir(node.mode)) {
                files.push({p});
                save(p + "/");
            } else {
                if (!fs.isFile(node.mode)) throw new Error("仅普通文件和目录可保存");
                const before = original.get(p);
                if (before && before.length === node.size) {
                    const now = fs.readFile(absolute);
                    if (before.every((v,i) => v === now[i])) continue;
                }
                total += node.size;
                if (total > request.quota) throw new Error("虚拟文件超过项目配额");
                files.push({p, b: Array.from(fs.readFile(absolute), n => hex[n]).join("")});
            }
        }
    }
    let error = "";
    try {
        mp.runPython("import os, sys\nos.chdir('/work')\nsys.path.insert(0, '/work/lib')");
        const env = {...request.env, HOME: "/work", TMPDIR: "/tmp", PYTHONPATH: "/work/lib:/packages"};
        mp.globals.set("_aide_env_json", JSON.stringify(env));
        mp.runPython("import json\nos.environ = json.loads(_aide_env_json)\nos.getenv = os.environ.get\ndel _aide_env_json");
        mp.runPython("sys.path.append('/packages')");
        mp.runPython(request.code);
        for (const path of original.keys()) {
            if (!fs.analyzePath("/work/" + path).exists) throw new Error("请使用工作区删除或重命名文件");
        }
        if (request.persist) save("");
    } catch (reason) {
        error = String(reason).slice(-3000) || "Python 执行失败";
    }
    const text = new TextDecoder().decode(Uint8Array.from(output)) + (clipped ? "\n… 输出已截断" : "");
    return JSON.stringify({text, error, files: error ? [] : files});
}
runAgentPython()
