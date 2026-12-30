"""Trusted bootstrap. Android UID isolation, not filesystem emulation, protects AIDE."""
import sys
import importlib.util
import importlib.machinery


class NativeLoader(importlib.machinery.ExtensionFileLoader):
    def create_module(self, spec):
        # Bionic can fail a randomized mapping under RLIMIT_AS. Retry only a
        # failed reservation, before a module has loaded. Never replay user code.
        for attempt in range(3):
            try:
                return super().create_module(spec)
            except ImportError as exc:
                if (attempt == 2 or "dlopen failed: couldn't reserve" not in str(exc)
                        or "bytes of address space" not in str(exc)):
                    raise


class NativeModules:
    names = frozenset(_modules.decode().split())

    @classmethod
    def find_spec(cls, fullname, path=None, target=None):
        if fullname in cls.names:
            filename = f"{_dir}/libpyext_{fullname}.so"
            loader = NativeLoader(fullname, filename)
            return importlib.util.spec_from_file_location(fullname, filename, loader=loader)


sys.meta_path.insert(0, NativeModules)
import json
import traceback
import io


class Output(io.StringIO):
    def write(self, text):
        super().write(text[:max(0, 14000 - self.tell())])
        return len(text)



# v3 messages use the inherited private socket. Save the original primitives
# before pyfakefs redirects Python file descriptors to the virtual namespace.
def file_channel(fd):
    from posix import read, write
    from struct import pack, unpack

    def send(data):
        left = memoryview(data)
        while left:
            sent = write(fd, left)
            if not sent:
                raise EOFError("AIDE file service disconnected")
            left = left[sent:]

    def receive(count):
        buf = io.BytesIO()
        while count:
            chunk = read(fd, min(count, 256 * 1024))
            if not chunk:
                raise EOFError("AIDE file service disconnected")
            buf.write(chunk)
            count -= len(chunk)
        return buf.getvalue()

    def request(op, path, data=b""):
        name = path.encode("utf-8")
        send(pack(">iii", -op, len(name), len(data)) + name)
        send(data)
        n, = unpack(">i", receive(4))
        if n < 0 or n > 32 << 20:
            raise ValueError("Invalid AIDE file frame")
        return receive(n)

    return request


# The directory index resolves individual names on demand. Enumerating a
# directory transfers metadata, never the contents of every file beneath it.
# The host validates every operation independently, including the final writes.
def mount_workspace(fs, options, request):
    import os
    import stat
    from pyfakefs.fake_file import FakeFile, FakeDirectory
    original = {}
    created = set()

    class MountedFile(FakeFile):
        loaded = False
        dirty = False

        @property
        def byte_contents(self):
            if not self.loaded:
                self._byte_contents = request(3, self.source)
                self.loaded = True
            return self._byte_contents

        def set_contents(self, contents, encoding=None):
            # Also acquire a version for truncate-only writes.
            if not self.loaded:
                _ = self.byte_contents
            changed = super().set_contents(contents, encoding)
            self.dirty |= changed
            return changed

        @FakeFile.size.setter
        def size(self, value):
            if not self.loaded:
                _ = self.byte_contents
            self.dirty |= self.st_size != value
            FakeFile.size.fset(self, value)

        def is_large_file(self):
            return False

    class Entries(dict):
        def __init__(self, directory, prefix):
            self.directory = directory
            self.prefix = prefix
            self.listed = False
            self.checked = set()

        def install(self, name, row):
            self.checked.add(name)
            if not row:
                return
            source = self.prefix + "/" + name
            if row[0]:
                obj = FakeDirectory(name, filesystem=fs)
                obj._entries = Entries(obj, source)
            else:
                obj = MountedFile(name, filesystem=fs)
                obj.source = source
                obj.st_size = row[1]
            obj.st_mtime = row[2] / 1000
            self.directory.add_entry(obj)
            original[source] = obj

        def lookup(self, name):
            if not self.listed and name not in self.checked:
                self.install(name, json.loads(request(1, self.prefix + "/" + name)))

        def __contains__(self, name):
            self.lookup(name)
            return super().__contains__(name)

        def __getitem__(self, name):
            self.lookup(name)
            return super().__getitem__(name)

        def load(self):
            if self.listed:
                return
            rows = json.loads(request(2, self.prefix))
            self.listed = True
            for name, row in rows.items():
                if name not in self.checked:
                    self.install(name, row)

        def keys(self):
            self.load()
            return super().keys()

        def __iter__(self):
            self.load()
            return super().__iter__()

    def ensure(path):
        # An empty alias alone should not create directories on the device.
        if not os.path.exists(path):
            fs.create_dir(path)
            created.add(path)

    fs.create_dir("/input")
    incoming = fs.resolve("/input")
    incoming._entries = Entries(incoming, "/input")
    if not options.get("project"):
        return None
    root = fs.resolve("/work")
    root._entries = Entries(root, "/work")
    if options.get("projectAlias"):
        fs.create_dir("/projects")
        fs.create_symlink("/projects/current", "/work")
    else:
        fs.create_symlink("/storage", "/work")
    if options.get("outputAlias"):
        ensure("/work/output")
        fs.create_symlink("/output", "/work/output")
    home = options.get("homeAlias")
    if home:
        if home != "/work":
            ensure("/work/.aide")
            ensure(home)
        fs.create_symlink("/home", home)
        os.environ["HOME"] = "/home"

    def publish():
        surviving = set()

        def visit(directory, prefix):
            # Bypass lazy enumeration. Export only materialized entries.
            for name, obj in dict.items(directory.entries):
                path = prefix + "/" + name
                old = original.get(path)
                surviving.add(path)
                if stat.S_ISDIR(obj.st_mode):
                    if old and old is not obj:
                        raise ValueError("Renaming workspace directories is unsupported")
                    if not old and path not in created:
                        request(6, path)
                    visit(obj, path)
                elif stat.S_ISREG(obj.st_mode):
                    if old is obj and not obj.dirty:
                        continue
                    request(4, path, obj.byte_contents)
                else:
                    raise ValueError("Only regular workspace files are supported")

        visit(root, "/work")
        for path, obj in sorted(original.items(), reverse=True):
            if path.startswith("/work/") and path not in surviving:
                request(7 if stat.S_ISDIR(obj.st_mode) else 5, path)

    return publish


def run(req):
    import os
    import tempfile
    # Resolve XML's native dependencies before expanding wheels into the VFS.
    if _wheels:
        import pyexpat
        import _elementtree
    channel = file_channel(_channel) if _channel >= 0 else None
    from pyfakefs.fake_filesystem_unittest import Patcher

    # No device-specific environment or package search paths.
    os.environ = {"HOME": "/work", "TMPDIR": "/tmp", **req["env"]}
    os.environ["AIDE_FILE_API"] = "3" if channel else "1"
    tempfile.tempdir = "/tmp"
    import zipimport
    from types import SimpleNamespace
    # Reading an APK source line via patched open() would recursively invoke
    # pyfakefs's caller inspection. Keep only zipimport's original readers.
    code_io = SimpleNamespace(open=io.open, open_code=lambda path, read=io.open: read(path, "rb"),
                              BytesIO=io.BytesIO, TextIOWrapper=io.TextIOWrapper)
    patcher = Patcher(allow_root_user=False)
    patcher.setUp()
    zipimport._io = code_io
    import os
    fs = patcher.fs
    fs.create_dir("/work")
    fs.create_dir("/packages")
    for entry in req["files"]:
        path = "/work/" + entry["p"]
        if "b" in entry:
            fs.create_file(path, contents=bytes.fromhex(entry["b"]))
        else:
            fs.create_dir(path)
    for name, source in req["modules"].items():
        fs.create_file("/packages/" + name, contents=source)
    if not channel or not req["project"]:
        os.makedirs("/work/lib", exist_ok=True)
    publish = mount_workspace(fs, req, channel) if channel else None
    os.chdir("/work")
    import zipfile
    for archive in _wheels:
        with zipfile.ZipFile(io.BytesIO(archive)) as package:
            for name in package.namelist():
                if name.endswith(".py"):
                    fs.create_file("/packages/" + name, contents=package.read(name))

    class VirtualModules:
        @staticmethod
        def find_spec(fullname, path=None, target=None):
            name = fullname.replace(".", "/")
            for folder in ("/packages", "/work/lib", "/work"):
                for suffix in ("/__init__.py", ".py"):
                    file = folder + "/" + name + suffix
                    if os.path.isfile(file):
                        class Loader(importlib.machinery.SourceFileLoader):
                            def get_data(self, filename):
                                with open(filename, "rb") as stream:
                                    return stream.read()
                        return importlib.util.spec_from_file_location(fullname, file, loader=Loader(fullname, file))
    sys.meta_path.append(VirtualModules)
    sys.path.extend(["/packages", "/work/lib", "/work"])
    exec(compile(req["code"], "<aide>", "exec"), {"__name__": "__main__"})
    if publish:
        publish()
        return []
    if not req["persist"]:
        return []
    files = []
    remaining = req["quota"]
    for root, dirs, names in os.walk("/work"):
        for name in sorted(dirs + names):
            path = os.path.join(root, name)
            if os.path.islink(path) or len(files) >= 128:
                raise ValueError("Unsupported link or file count")
            entry = {"p": path[len("/work/"):]}
            if name in names:
                with open(path, "rb") as stream:
                    data = stream.read(remaining + 1)
                remaining -= len(data)
                if remaining < 0:
                    raise ValueError("Virtual file quota exceeded")
                entry["b"] = data.hex()
            files.append(entry)
    return files


output = sys.stdout = sys.stderr = Output()
try:
    result = {"files": run(json.loads(_payload)), "error": ""}
except BaseException:
    error = traceback.format_exc(limit=8)[-3000:]
    result = {"files": [], "error": error}
result["text"] = output.getvalue()
_reply = json.dumps(result, ensure_ascii=False).encode("utf-8", "replace")
