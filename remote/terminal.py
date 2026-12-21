"""Opt-in, single-user PTY for the interactive IDE, separate from model tools."""
import base64
import hmac
import os
import secrets
import select
import signal
import struct
import subprocess
import sys
import threading
import time

from workspace import clean_env, require

if os.name == "posix":
    import fcntl
    import termios


def size(data):
    rows, cols = int(data["rows"]), int(data["cols"])
    require(1 <= rows <= 500 and 1 <= cols <= 1000, "终端尺寸无效")
    return struct.pack("HHHH", rows, cols, 0, 0)


# Set the controlling terminal in a fresh interpreter. Do not fork Python code
# or use preexec_fn inside an HTTP worker thread.
_CHILD = """
import fcntl, os, termios
fcntl.ioctl(0, termios.TIOCSCTTY, 0)
os.execv('/bin/bash', ['bash', '--noprofile', '--norc', '-i'])
"""


class Session:
    def __init__(self, root, geometry):
        self.id = secrets.token_urlsafe(32)
        self.lock = threading.Lock()
        self.reading = threading.Lock()
        self.last_seen = self.last_input = time.monotonic()
        self.closed = False
        self.master, slave = os.openpty()
        try:
            fcntl.ioctl(slave, termios.TIOCSWINSZ, geometry)
            os.set_blocking(self.master, False)
            env = dict(clean_env(), TERM="xterm-256color", COLORTERM="truecolor",
                       BASH_SILENCE_DEPRECATION_WARNING="1", HISTFILE="/dev/null", PS1=r"\W \$ ")
            self.proc = subprocess.Popen([sys.executable, "-I", "-c", _CHILD],
                cwd=root, env=env, stdin=slave, stdout=slave, stderr=slave, start_new_session=True)
        except BaseException:
            os.close(self.master)
            raise
        finally:
            os.close(slave)
        threading.Thread(target=self.watch, daemon=True).start()

    def watch(self):
        while True:
            with self.lock:
                if self.closed:
                    return
                now = time.monotonic()
                if now - self.last_seen > 60 or now - self.last_input > 1800:
                    break
            time.sleep(1)
        self.close()

    def close(self):
        with self.lock:
            if self.closed:
                return
            self.closed = True
            # Hang up the foreground job and the login process even when they
            # are in different job-control groups.
            try:
                group = os.tcgetpgrp(self.master)
                if group > 1 and group != os.getpgrp():
                    os.killpg(group, signal.SIGHUP)
            except OSError:
                pass
            os.close(self.master)
            if self.proc.poll() is None:
                self.proc.terminate()
        try:
            self.proc.wait(timeout=1)
        except subprocess.TimeoutExpired:
            self.proc.kill()
            self.proc.wait()

    def receive(self):
        require(self.reading.acquire(blocking=False), "已有终端读取请求")
        try:
            deadline = time.monotonic() + 8
            while time.monotonic() < deadline:
                with self.lock:
                    if self.closed:
                        return {"end": True}
                    self.last_seen = time.monotonic()
                    # Duplicate under the lock so a concurrently closed descriptor
                    # can never be reused by another request during select().
                    fd = os.dup(self.master)
                try:
                    if not select.select([fd], [], [], .25)[0]:
                        continue
                    try:
                        chunk = os.read(fd, 32768)
                    except BlockingIOError:
                        continue
                    except OSError:
                        chunk = b""
                    if chunk:
                        return {"bytes": base64.b64encode(chunk).decode()}
                    break
                finally:
                    os.close(fd)
            else:
                return {}
            self.close()
            return {"end": True, "exit": self.proc.returncode}
        finally:
            self.reading.release()

    def write(self, data):
        with self.lock:
            require(not self.closed, "会话已结束")
            self.last_seen = time.monotonic()
            if "cols" in data:
                fcntl.ioctl(self.master, termios.TIOCSWINSZ, size(data))
                return
            value = base64.b64decode(data["bytes"], validate=True)
            require(0 < len(value) <= 16384, "输入长度无效")
            self.last_input = self.last_seen
            deadline = self.last_seen + 3
            while value:
                remaining = deadline - time.monotonic()
                require(remaining > 0 and select.select([], [self.master], [], remaining)[1], "终端输入超时")
                value = value[os.write(self.master, value):]


class Terminals:
    def __init__(self, root, token):
        self.root = root
        self.token = token
        if token:
            require(os.name == "posix" and os.access("/bin/bash", os.X_OK), "终端需要 POSIX 和 /bin/bash")
            require(len(token) >= 32 and token.isascii() and token.isprintable(), "终端令牌至少需要 32 位 ASCII")
        self.current = None
        self.lock = threading.Lock()

    def dispatch(self, op, data):
        require(self.token, "主机未开启交互式终端")
        with self.lock:
            session = self.current
            if op == "terminalOpen":
                require(hmac.compare_digest(self.token.encode(), data["key"].encode()), "终端令牌无效")
                require(session is None or session.closed, "已有终端会话，请先断开或等待过期")
                self.current = Session(self.root, size(data))
                return {"id": self.current.id}
            require(session and hmac.compare_digest(session.id.encode(), data["id"].encode()), "终端会话已过期")
        if op == "terminalRead":
            return session.receive()
        if op == "terminalWrite":
            session.write(data)
        elif op == "terminalClose":
            session.close()
        else:
            raise ValueError("未知终端操作")
        return {}

    def close(self):
        with self.lock:
            if self.current:
                self.current.close()
