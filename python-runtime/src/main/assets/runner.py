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


def run(req):
    import os
    import tempfile
    # Resolve XML's native dependencies before expanding wheels into the VFS.
    if _wheels:
        import pyexpat
        import _elementtree
    from pyfakefs.fake_filesystem_unittest import Patcher

    # No device-specific environment or package search paths.
    os.environ = {"HOME": "/work", "TMPDIR": "/tmp", **req["env"]}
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
    os.makedirs("/work/lib", exist_ok=True)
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
