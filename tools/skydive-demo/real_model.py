"""Small local multimodal Responses adapter for a sequence of taps on a test device.
Start with python real_model.py PATH_TO_QWEN3_5_0_8B. No network model downloads.
The model selects a label from the live screen for each comma-separated instruction.
"""
import argparse
import base64
import io
import json
import re
import uuid
from http.server import HTTPServer, BaseHTTPRequestHandler

import torch
from PIL import Image
from transformers import AutoProcessor, AutoModelForImageTextToText


class Vision:
    def __init__(self, directory):
        self.device = "cuda" if torch.cuda.is_available() else "cpu"
        self.processor = AutoProcessor.from_pretrained(directory, local_files_only=True)
        self.model = AutoModelForImageTextToText.from_pretrained(
            directory, local_files_only=True, dtype=torch.float16 if self.device == "cuda" else torch.float32,
            attn_implementation="eager").to(self.device).eval()
        print(type(self.model).__name__, self.device, "ready", flush=True)

    @torch.inference_mode()
    def infer(self, image, task):
        chat = [dict(role="user", content=[dict(type="image", image=image), dict(type="text", text=task)])]
        inputs = self.processor.apply_chat_template(chat, tokenize=True, add_generation_prompt=True,
            enable_thinking=False, return_dict=True, return_tensors="pt").to(self.device)
        output = self.model.generate(**inputs, max_new_tokens=32, do_sample=False)
        tokens = output[0, inputs.input_ids.shape[-1]:]
        print("inferred", inputs.input_ids.shape[-1], "->", len(tokens), "tokens", flush=True)
        return self.processor.decode(tokens, skip_special_tokens=True).strip()


def message(text):
    return dict(type="message", role="assistant", id="msg_"+uuid.uuid4().hex, status="completed",
                content=[dict(type="output_text", text=text, annotations=[])])


def call(name, **args):
    uid = uuid.uuid4().hex
    return dict(type="function_call", name="skydive_"+name, arguments=json.dumps(args),
                id="fc_"+uid, call_id="call_"+uid, status="completed")


def plan(req, vision):
    names = {t.get("name") for t in req["tools"] if t.get("type") == "function"}
    if "skydive_observe" not in names or any(not n.startswith("skydive_") for n in names):
        raise ValueError("unexpected tools")
    results = [it["output"] for it in req["input"] if it.get("type") == "function_call_output"]
    user = next(it["content"] for it in reversed(req["input"]) if it.get("role") == "user")
    texts = [user] if isinstance(user, str) else [p["text"] for p in user if p.get("type") == "input_text"]
    text = texts[-1]
    # The device session now supplies the first frame as part of the user message.
    # Older clients and the synthetic API check still begin with a tool call.
    if isinstance(user, list) and len(texts) >= 2 and any(p.get("type") == "input_image" for p in user):
        try:
            initial = json.loads(texts[-1])
        except ValueError:
            initial = None
        if isinstance(initial, dict) and {"frame", "controls", "changed"} <= initial.keys():
            text = texts[-2]
            image_part = next(p for p in user if p.get("type") == "input_image")
            results.insert(0, [dict(type="input_text", text=texts[-1]), image_part])
    if not results:
        return call("observe")
    parts = results[-1]
    data = json.loads(next(p["text"] for p in parts if p["type"] == "input_text"))
    jpg = next(p["image_url"] for p in parts if p["type"] == "input_image")
    assert jpg.startswith("data:image/jpeg;base64,")
    image = Image.open(io.BytesIO(base64.b64decode(jpg.split(",", 1)[1], validate=True)))
    assert image.size == (480, 800)
    image = image.convert("RGB")
    print("frame", len(results), image.size, "changed", data["changed"], flush=True)
    steps = [s.strip() for s in re.split("[,，;；]", text.strip()) if s.strip()]
    if not 1 <= len(steps) <= 8:
        return message("请给出一至八个用逗号分隔的点击指令。")
    controls = data["controls"].splitlines()
    labels = {}
    readings = []
    for line in controls:
        found = re.fullmatch(r"(\w+) \[(\d+),(\d+),(\d+),(\d+)] (.+)", line)
        if not found:
            continue
        role, left, top, right, bottom, title = found.groups()
        if role != "button":
            readings.append(title)
        else:
            labels.setdefault(title, []).append(((int(left)+int(right))//2, (int(top)+int(bottom))//2))
    idx = len(results)-1
    if idx >= len(steps) or "skydive_tap" not in names:
        reply = vision.infer(image, "Read the main displayed value of this app after the action. "
            "Visible non-button text: "+json.dumps(readings[:12], ensure_ascii=False)+
            ". Reply with the displayed value only, no reasoning.")
        return message("模型读数 "+reply[:60]+" · "+("画面已变化" if data["changed"] else "请核对画面"))
    if len(labels) > 100 or not labels:
        return message("没有可唯一识别的按钮。")
    prediction = vision.infer(image, "You control an Android app. Choose exactly ONE visible button for the "
        "instruction. Allowed button labels: "+json.dumps(list(labels), ensure_ascii=False)+
        ".\nInstruction: "+steps[idx]+"\nOutput ONLY the exact button label, without quotes. If unsure, output NONE.")
    matches = labels.get(prediction.strip('"'), [])
    if len(matches) != 1 or prediction == "NONE":
        return message("模型未选中唯一按钮，已停止。")
    x, y = matches[0]
    print("model selected unique button at", x, y, flush=True)
    return call("tap", frame=data["frame"], x=x, y=y)


class Handler(BaseHTTPRequestHandler):
    def do_POST(self):
        if self.path != "/v1/responses" or self.headers.get("Origin"):
            self.send_error(404)
            return
        n = int(self.headers.get("Content-Length", "0"))
        if not 0 < n <= 8_000_000:
            self.send_error(413)
            return
        try:
            item = plan(json.loads(self.rfile.read(n)), self.server.vision)
        except Exception as exc:
            print("request failed", type(exc).__name__, flush=True)
            self.send_error(400)
            return
        response = dict(object="response", id="resp_"+uuid.uuid4().hex, status="in_progress", output=[])
        events = [
            dict(type="response.created", response=response),
            dict(type="response.output_item.added", output_index=0, item=item),
            dict(type="response.output_item.done", output_index=0, item=item),
            dict(type="response.completed", response=dict(response, status="completed", output=[item]))
        ]
        body = "".join("event: "+e["type"]+"\ndata: "+json.dumps(e)+"\n\n" for e in events).encode()
        self.send_response(200)
        self.send_header("Content-Type", "text/event-stream")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("directory")
    with HTTPServer(("127.0.0.1", 19879), Handler) as server:
        server.vision = Vision(parser.parse_args().directory)
        server.serve_forever()
