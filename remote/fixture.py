"""Disposable integration fixture for macOS CI. Only the model provider is simulated."""
import json
import os
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
import subprocess
import sys
import tempfile
import threading
import time

from bridge import Bridge, make_server

TOKEN = "test-only-on-ephemeral-worktree"


class Model(BaseHTTPRequestHandler):
    def respond(self, result):
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.end_headers()
        self.wfile.write(json.dumps(result).encode())

    def do_GET(self):
        if self.path != "/v1/models" or self.headers.get("Authorization") != "Bearer fixture-key":
            return self.send_error(401)
        self.respond({"data": [{"id": "fixture-model"}, {"id": "fixture-other"}]})

    def do_POST(self):
        request = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
        messages = request["messages"]
        if self.path != "/v1/chat/completions":
            return self.send_error(404)
        if request["model"] == "fixture-other" and self.headers.get("Authorization") != "Bearer fixture-key":
            return self.send_error(401)
        if not request["stream"]:
            summary = [len(messages), request.get("temperature"), request.get("max_tokens"),
                       [item["function"]["name"] for item in request.get("tools", [])]]
            return self.respond({"choices": [{"message": {"content": json.dumps(summary)}, "finish_reason": "stop"}]})
        self.send_response(200)
        self.send_header("Content-Type", "text/event-stream")
        self.end_headers()

        def send(delta):
            payload = {"choices": [{"delta": delta}]}
            self.wfile.write(b"data: " + json.dumps(payload).encode() + b"\n\n")
            self.wfile.flush()

        last = messages[-1]["content"]
        if messages[-1]["role"] == "tool":
            send({"content": "tool result: " + last})
        elif last == "partial-test":
            send({"content": "partial"})
            return
        elif last.startswith("direct-read"):
            send({"tool_calls": [{"index": 0, "id": "read-a", "function": {
                "name": "read_", "arguments": '{"path":'}}]})
            send({"tool_calls": [{"index": 0, "function": {
                "name": "file", "arguments": '"Main.kt"}'}}]})
        elif last.startswith("tool-test"):
            send({"tool_calls": [{"index": 0, "id": "test-id", "function": {
                "name": "run_task", "arguments": '{"task":"test"}'}}]})
        elif last.startswith("create-test"):
            send({"tool_calls": [{"index": 0, "id": "create-id", "function": {
                "name": "create_file", "arguments": '{"path":"Created.kt","text":"class Created"}'}}]})
        elif last.startswith("ask-test"):
            send({"tool_calls": [
                {"index": 0, "id": "plan-id", "function": {
                    "name": "update_plan", "arguments": json.dumps({"steps": "in_progress · choose"})}},
                {"index": 1, "id": "ask-id", "function": {
                    "name": "ask_user", "arguments": '{"question":"Which file?"}'}}]})
        elif last.startswith("edit-test"):
            send({"tool_calls": [{"index": 0, "id": "edit-id", "function": {
                "name": "replace_text", "arguments": '{"path":"Main.kt","before":"hello","after":"changed"}'}}]})
        else:
            send({"content": "first "})
            time.sleep(.65)
            send({"content": "answer " + str(len(messages))})
        self.wfile.write(b"data: [DONE]\n\n")


def create(root, shell_token=None, model_port=0):
    def git(*argv):
        subprocess.run(["git", *argv], cwd=root, capture_output=True, check=True)
    git("init", "-b", "main")
    git("config", "user.name", "Test")
    git("config", "user.email", "aide@example.invalid")
    (root / "Main.kt").write_text('fun main() = println("hello")\n', encoding="utf-8")
    git("add", ".")
    git("commit", "-m", "initial")
    git("init", "--bare", str(root.parent / "origin.git"))
    git("remote", "add", "origin", str(root.parent / "origin.git"))
    model = ThreadingHTTPServer(("127.0.0.1", model_port), Model)
    threading.Thread(target=model.serve_forever, daemon=True).start()
    return Bridge(root, dict(project="fixture", models=["fixture-model"],
        endpoint=f"http://127.0.0.1:{model.server_port}/v1/chat/completions",
        tasks={"java": ["java", "Hello.java"],
               "test": [sys.executable, "-c", "print('TEST_OK')"],
               "fail": [sys.executable, "-c", "print('FAIL');raise SystemExit(3)"],
               "long": [sys.executable, "-c", "import time;print('started',flush=True);time.sleep(30)"]}), shell_token)


if __name__ == "__main__":
    with tempfile.TemporaryDirectory() as directory:
        root = Path(directory) / "workspace"
        root.mkdir()
        test = "--test" in sys.argv
        shell_key = "test-terminal-only-ephemeral-session" if test else os.environ.get("AIDE_SHELL_TOKEN")
        server = make_server(create(root, shell_key, 18766), os.environ.get("AIDE_TOKEN", TOKEN) if not test else TOKEN, 18765)
        print("Disposable project and model endpoint ready", flush=True)
        if "--test" in sys.argv:
            threading.Thread(target=server.serve_forever, daemon=True).start()
            try:
                subprocess.run(["./gradlew", "-PiosOnly", "-PbridgeTest",
                                ":shared:iosSimulatorArm64Test"], check=True)
            finally:
                server.shutdown()
                server.server_close()
        else:
            server.serve_forever()
