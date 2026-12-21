import json
import os
import base64
from pathlib import Path
import secrets
import tempfile
import threading
import time
import unittest
from urllib import request, error

from bridge import make_server
from terminal import Terminals
from fixture import create, TOKEN


class TestBridge(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tmp = tempfile.TemporaryDirectory()
        root = Path(cls.tmp.name) / "repo"
        root.mkdir()
        cls.bridge = create(root)
        cls.http = make_server(cls.bridge, TOKEN, 0)
        threading.Thread(target=cls.http.serve_forever, daemon=True).start()

    @classmethod
    def tearDownClass(cls):
        cls.http.shutdown()
        cls.http.server_close()
        cls.tmp.cleanup()

    def post(self, op, token=TOKEN, **data):
        req = request.Request(f"http://127.0.0.1:{self.http.server_port}/v1/{op}",
                              json.dumps(data).encode(), {"Authorization": "Bearer " + token})
        try:
            with request.urlopen(req, timeout=10) as response:
                return json.load(response)
        except error.HTTPError as exc:
            exc.close()
            raise

    def wait(self, ticket):
        for _ in range(900):
            job = self.post("poll", id=ticket)
            if job["state"] != "running":
                return job
            time.sleep(.05)
        self.fail("job timeout")

    def test_shell_requires_explicit_opt_in(self):
        self.assertFalse(self.post("info")["terminal"])
        with self.assertRaises(error.HTTPError):
            self.post("terminalOpen", key=TOKEN, cols=80, rows=24)

    @unittest.skipUnless(os.name == "posix", "requires POSIX PTY")
    def test_terminal_lifetime(self):
        key = secrets.token_urlsafe(32)
        service = Terminals(self.bridge.ws.root, key)
        self.addCleanup(service.close)
        with self.assertRaises(ValueError):
            service.dispatch("terminalOpen", dict(key=TOKEN))
        ticket = service.dispatch("terminalOpen", dict(key=key, cols=80, rows=24))
        with self.assertRaises(ValueError):
            service.dispatch("terminalWrite", dict(id="wrong", bytes="YQ=="))
        with self.assertRaises(ValueError):
            service.dispatch("terminalOpen", dict(key=key, cols=80, rows=24))
        service.dispatch("terminalWrite", dict(ticket, bytes=base64.b64encode(b"test -t 0 && echo PTY-$((5+7))\n").decode()))
        output = b""
        deadline = time.monotonic() + 10
        while time.monotonic() < deadline:
            reply = service.dispatch("terminalRead", ticket)
            output += base64.b64decode(reply.get("bytes", ""))
            if b"PTY-12" in output or not reply or reply.get("end"):
                break
        self.assertIn(b"PTY-12", output)
        service.dispatch("terminalClose", ticket)
        self.assertIsNotNone(service.current.proc.poll())
        with self.assertRaises(ValueError):
            service.dispatch("terminalWrite", dict(ticket, bytes="YQ=="))

    def test_capabilities_and_files(self):
        with self.assertRaises(error.HTTPError) as denied:
            self.post("info", token="wrong")
        self.assertEqual(denied.exception.code, 401)
        for path in ("../outside", ".git/config", "/etc/passwd", ".env", "a/../../escape", "x\\.git"):
            with self.assertRaises(error.HTTPError):
                self.post("save", path=path, text="bad")
        path = "Main.kt"
        source = self.post("read", path=path)["text"]
        self.post("save", path=path, text="edited", previous=source)
        with self.assertRaises(error.HTTPError):
            self.post("save", path=path, text="overwrite", previous=source)
        self.post("save", path=path, text=source, previous="edited")
        self.post("save", path="new.txt", text="sample")
        with self.assertRaises(error.HTTPError):
            self.post("removeCreated", path="new.txt", previous="wrong")
        self.post("removeCreated", path="new.txt", previous="sample")
        self.assertNotIn("new.txt", self.post("files")["files"])

    def test_git(self):
        name = "src/示例.kt"
        self.post("save", path=name, text="fun example() {}")
        self.assertIn("+fun example", self.post("diff", path=name)["text"])
        self.post("git", action="stage", value=name)
        self.assertEqual("新增", self.post("status")["changes"][0]["index"])
        self.post("git", action="commit", value="add example")
        self.post("git", action="push", value="origin")
        self.post("git", action="branch", value="work")
        self.post("save", path="Wip.kt", text="draft")
        stash = self.post("git", action="stash", value="test")["stashes"][0][0]
        self.post("git", action="switch", value="main")
        self.post("git", action="apply", value=stash)
        self.assertEqual("draft", self.post("read", path="Wip.kt")["text"])

    def test_jobs(self):
        with self.assertRaises(error.HTTPError):
            self.post("task", id=secrets.token_hex(16), task="arbitrary")
        for task, result in [("test", "done"), ("fail", "failed"), ("long", "stopped")]:
            ticket = secrets.token_hex(16)
            self.post("task", id=ticket, task=task)
            if task == "long":
                self.post("cancel", id=ticket)
            self.assertEqual(self.wait(ticket)["state"], result)

    def test_remote_build(self):
        self.post("save", path="Hello.java", text='class Hello { public static void main(String[] a) { System.out.println("RUN_OK"); }}')
        ticket = secrets.token_hex(16)
        self.post("task", id=ticket, task="java")
        self.assertIn("RUN_OK", self.wait(ticket)["text"])

    def test_chat_configuration(self):
        ticket = secrets.token_hex(16)
        self.post("chat", id=ticket, model="fixture-model", stream=False, allowed=["read_file"],
                  temperature=0.2, max_tokens=512, messages=[{"role": "user", "content": "hi"}])
        self.assertEqual(json.loads(self.wait(ticket)["text"]), [2, 0.2, 512, ["read_file"]])
        ticket = secrets.token_hex(16)
        self.post("chat", id=ticket, model="fixture-model", messages=[{"role": "user", "content": "partial-test"}])
        self.assertEqual(self.wait(ticket)["state"], "failed")

    def test_streaming(self):
        ticket = secrets.token_hex(16)
        self.post("chat", id=ticket, model="fixture-model", messages=[{"role": "user", "content": "hi"}])
        self.assertEqual(self.wait(ticket)["text"], "first answer 2")


if __name__ == "__main__":
    unittest.main()
