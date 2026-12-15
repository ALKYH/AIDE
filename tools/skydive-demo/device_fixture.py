"""Optional protocol test. Use ONLY on the plain Sky Test demo.
No model is involved. Listens locally in place of real_model.py for this test.
"""
import json
import re
from http.server import HTTPServer
import responses_fixture as rpc


def action(name, args):
    print("request", name, flush=True)
    return dict(type="function_call", name="skydive_"+name, arguments=json.dumps(args),
                id="fc_"+str(action.step), call_id="call_"+str(action.step), status="completed")


def plan(req):
    outputs = [item["output"] for item in req["input"] if item.get("type") == "function_call_output"]
    action.step = len(outputs)
    if not outputs:
        return action("observe", {})
    parts = outputs[-1]
    data = json.loads(next(p["text"] for p in parts if p["type"] == "input_text"))
    assert any(p["type"] == "input_image" for p in parts)
    frame, controls = data["frame"], data["controls"]
    assert all(" "+s+"\n" in controls.lower() for s in ["apply","secure","count"])
    print("observed", len(outputs), "changed", data["changed"], flush=True)

    def tap(label):
        match = re.search(r"\[(\d+),(\d+),(\d+),(\d+)] "+re.escape(label)+r"\n", controls, re.IGNORECASE)
        assert match
        left, top, right, bottom = map(int, match.groups())
        return action("tap", dict(frame=frame, x=(left+right)//2, y=(top+bottom)//2))

    if len(outputs) == 1:
        assert "Sky Test · Ready" in controls
        return tap("[input]")
    if len(outputs) == 2:
        return action("type", dict(frame=frame, text="AIDE42"))
    if len(outputs) == 3:
        return tap("Apply")
    if len(outputs) == 4 and controls.startswith("Keyboard covers"):
        assert "Text = AIDE42" in controls
        print("detected IME, dismiss", flush=True)
        return action("back", dict(frame=frame))
    if len(outputs) in (4, 5) and "Text = AIDE42" in controls:
        assert not controls.startswith("Keyboard covers")
        print("verified text", flush=True)
        return action("swipe", dict(frame=frame, x=217, y=425, endX=217, endY=215))
    if "Scroll = " in controls and len(outputs) in (5, 6):
        assert re.search(r"Scroll = [1-9]\d*", controls)
        print("verified scroll", flush=True)
        return action("back", dict(frame=frame))
    if len(outputs) in (6, 7) and "Back received" in controls:
        assert "Back received" in controls
        print("verified back", flush=True)
        return tap("Secure")
    raise AssertionError("Secure content must never reach the provider")


if __name__ == "__main__":
    rpc.plan = plan
    with HTTPServer(("127.0.0.1", 19879), rpc.Handler) as server:
        server.serve_forever()
