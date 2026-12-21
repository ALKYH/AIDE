"""Server-side adapter for one trusted worktree. Never accepts a client-selected root."""
import difflib
import os
from pathlib import Path
import re
import subprocess
import tempfile
import threading

MAX_FILE = 256 * 1024
LABELS = {"M": "修改", "D": "删除", "R": "重命名", "A": "新增", "T": "修改",
          "C": "新增", "?": "未跟踪", "U": "冲突"}


def require(condition, message):
    if not condition:
        raise ValueError(message)


def clean_env():
    return {k: os.environ[k] for k in ("PATH", "HOME", "LANG", "TMPDIR", "SYSTEMROOT",
            "JAVA_HOME", "ANDROID_HOME", "USERPROFILE", "TEMP", "TMP") if k in os.environ}


class Workspace:
    def __init__(self, root):
        self.root = Path(root).resolve(strict=True)
        self.lock = threading.RLock()
        require((self.root / ".git").exists(), "请先在服务端初始化或克隆仓库")
        require(Path(self.git("rev-parse", "--show-toplevel").strip()).resolve() == self.root, "工作区根目录无效")

    def git(self, *args, codes=(0,)):
        env = dict(clean_env(), GIT_TERMINAL_PROMPT="0",
                   GIT_PAGER="cat", GIT_ALLOW_PROTOCOL="https:ssh:file")
        if args[0] in ("add", "reset", "diff"):
            env["GIT_LITERAL_PATHSPECS"] = "1"
        result = subprocess.run(["git", "-c", "core.hooksPath=" + os.devnull,
                                 "-c", "core.fsmonitor=false", *args],
                                cwd=self.root, env=env, stdin=subprocess.DEVNULL,
                                capture_output=True, timeout=45)
        if result.returncode not in codes:
            text = result.stderr.decode(errors="replace").strip()
            raise ValueError(re.sub(r"(?:https?|ssh)://\S+", "[remote]", text)[:500] or "Git 操作失败")
        return result.stdout.decode(errors="replace")

    def path(self, name):
        parts = name.split("/")
        require(0 < len(name) <= 1024 and "\\" not in name and ":" not in name and
                not any(ord(c) < 32 for c in name), "文件名无效")
        path = self.root
        for part in parts:
            require(part not in ("", ".", "..") and part.lower() != ".git" and
                    not part.lower().startswith(".env"), "路径不可用")
            path = path / part
            require(not path.is_symlink(), "不支持符号链接")
        require(path.resolve().is_relative_to(self.root), "路径越界")
        return path

    def files(self):
        entries = self.git("ls-files", "-z", "--cached", "--others", "--exclude-standard")
        names = []
        for name in sorted(set(entries.split("\0")) - {""}):
            try:
                path = self.path(name)
                if path.is_file() and path.stat().st_size <= MAX_FILE:
                    names.append(name)
            except (ValueError, OSError):
                continue
        return names

    def read(self, name):
        path = self.path(name)
        require(path.is_file(), "文件不存在")
        with path.open("rb") as f:
            data = f.read(MAX_FILE + 1)
        require(len(data) <= MAX_FILE and b"\0" not in data, "仅支持 256 KiB 以内的文本文件")
        return data.decode("utf-8")

    def save(self, name, text, previous):
        path = self.path(name)
        data = text.encode()
        require(len(data) <= MAX_FILE and b"\0" not in data, "文件过大或包含二进制数据")
        if previous is None:
            path.parent.mkdir(parents=True, exist_ok=True)
            with path.open("xb") as f:
                f.write(data)
            return
        with tempfile.NamedTemporaryFile(dir=path.parent, delete=False) as f:
            tmp = Path(f.name)
        try:
            tmp.write_bytes(data)
            require(self.read(name) == previous, "磁盘内容已变更，请重新打开文件")
            tmp.chmod(path.stat().st_mode & 0o777)
            tmp.replace(path)
        finally:
            tmp.unlink(missing_ok=True)

    def changes(self):
        fields = iter(self.git("status", "--porcelain=v1", "-z", "-uall").split("\0"))
        rows = []
        for field in fields:
            if not field:
                continue
            x, y, name = field[0], field[1], field[3:]
            old = next(fields) if x in "RC" or y in "RC" else ""
            if x == "?":
                x = " "
            if "U" in (x, y) or field[:2] in ("AA", "DD"):
                x, y = " ", "U"
            rows.append(dict(path=name, index=LABELS.get(x), worktree=LABELS.get(y),
                             indexFrom=old if x in "RC" else "", worktreeFrom=old if y in "RC" else ""))
        return rows

    def status(self):
        history = self.git("log", "--branches", "--remotes", "--topo-order", "-60",
                           "-z", "--format=%H%x00%P%x00%an%x00%at%x00%D%x00%s").split("\0")
        commits = [history[i:i+6] for i in range(0, len(history)-1, 6)]
        stashes = [s.split("\t", 1) for s in self.git("stash", "list", "--format=%H%x09%gs").splitlines()]
        return dict(branch=self.git("branch", "--show-current").strip() or "HEAD",
                    branches=self.git("branch", "--format=%(refname:short)").splitlines(),
                    remotes=self.git("remote").splitlines(), changes=self.changes(),
                    commits=commits, stashes=stashes)

    def patch(self, data):
        if data.get("commit"):
            sha = data["commit"]
            require(re.fullmatch("[a-f0-9]{40,64}", sha), "提交编号无效")
            return self.git("show", "--no-ext-diff", "--no-textconv", "--format=fuller", sha, "--")[:200000]
        name = data["path"]
        self.path(name)
        change = next((c for c in self.changes() if c["path"] == name), None)
        require(change, "变更已失效，请刷新")
        staged = data.get("layer") == "index"
        if not staged and change["worktree"] == "未跟踪":
            return "".join(difflib.unified_diff([], self.read(name).splitlines(True),
                                                "/dev/null", "b/" + name))[:200000]
        old = change["indexFrom" if staged else "worktreeFrom"]
        return self.git("diff", "--no-ext-diff", "--no-textconv", *(["--cached"] if staged else []),
                        "--", name, *([old] if old else []))[:200000]

    def mutate(self, action, value):
        require(isinstance(value, str) and 0 < len(value) <= 4096 and "\0" not in value, "参数无效")
        if action in ("stage", "unstage"):
            self.path(value)
            row = next((r for r in self.changes() if r["path"] == value), None)
            require(row, "变更已失效")
            old = row["indexFrom" if action == "unstage" else "worktreeFrom"]
            args = ["add", "-A"] if action == "stage" else ["reset", "-q"]
            self.git(*args, "--", value, *([old] if old else []))
        elif action == "commit":
            require(value.strip(), "请输入提交说明")
            self.git("commit", "-m", value)
        elif action in ("switch", "branch"):
            require(not self.changes(), "请先提交或储藏变更")
            require(not value.startswith("-"), "分支无效")
            self.git("check-ref-format", "refs/heads/" + value)
            self.git("switch", *(["-c"] if action == "branch" else ["--no-guess"]), value)
        elif action == "stash":
            require(self.changes(), "没有可储藏的变更")
            self.git("stash", "push", "-u", "-m", value)
        elif action == "apply":
            require(not self.changes(), "请先提交或储藏变更")
            require(value in self.git("stash", "list", "--format=%H").splitlines(), "储藏已失效")
            self.git("stash", "apply", value)
        elif action in ("fetch", "push", "pull"):
            require(not value.startswith("-") and value in self.git("remote").splitlines(), "远程无效")
            branch = self.git("branch", "--show-current").strip()
            require(branch, "请先切换到分支")
            if action == "pull":
                require(not self.changes(), "请先提交或储藏变更")
                self.git("pull", "--ff-only", value, branch)
            elif action == "push":
                self.git("push", value, f"refs/heads/{branch}:refs/heads/{branch}")
            else:
                self.git("fetch", value)
        else:
            raise ValueError("不支持的 Git 操作")
