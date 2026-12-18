#!/usr/bin/env python3
"""ShengTan A2UI Agent Bridge (stdlib only).

OpenAI-compatible /v1/chat/completions endpoint that emits ShengTan `a2ui/1` envelopes.
It is the protocol reference and local test double for the DSH Agent adapter; replace
`respond()` with the DSH runtime bridge when wiring the real model.
"""
import argparse, json, time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

CATALOG = "https://f300.aiptt.local/catalogs/voice/v1/catalog.json"

def envelope(speak, messages):
    return json.dumps({"f300": "a2ui/1", "speak": speak, "messages": messages}, ensure_ascii=False)

def respond(prompt: str) -> str:
    if "草稿" in prompt or "礼貌" in prompt:
        surface = {"version": "1.0", "createSurface": {"surfaceId": f"draft-{int(time.time()*1000)}", "catalogId": CATALOG, "components": [
            {"id": "root", "component": "DraftProposal", "title": "草稿建议", "note": "我帮你拟了更礼貌的版本，确认后再写入草稿。", "text": "王经理，您好！今天的会议我可能会晚到十分钟，非常抱歉，我会尽快赶到。", "actions": ["write", "replace"]},
            {"id": "write", "component": "Button", "child": "wt", "variant": "primary", "action": {"event": {"name": "insert_draft", "context": {"mode": "append"}}}},
            {"id": "wt", "component": "Text", "text": "写入草稿"},
            {"id": "replace", "component": "Button", "child": "rt", "variant": "default", "action": {"event": {"name": "insert_draft", "context": {"mode": "replace"}}}},
            {"id": "rt", "component": "Text", "text": "替换选区"},
        ]}}
        return envelope("我拟好了一段更礼貌的草稿，确认后写入。", [surface])
    surface = {"version": "1.0", "createSurface": {"surfaceId": f"reply-{int(time.time()*1000)}", "catalogId": CATALOG, "components": [
        {"id": "root", "component": "VoiceReply", "label": "声谈 · DSH Bridge", "meta": "A2UI · 本地测试", "tone": "calm", "text": prompt if len(prompt) <= 120 else "我收到了你的消息：" + prompt[:60] + "…", "duration": "0:08", "playing": False, "playLabel": "重播", "playAction": {"event": {"name": "replay_reply"}}}
    ]}}
    return envelope(surface["createSurface"]["components"][0]["text"], [surface])

class Handler(BaseHTTPRequestHandler):
    server_version = "ShengTanAgentBridge/1.0"
    def log_message(self, fmt, *args):
        print("[agent] " + fmt % args, flush=True)
    def _send(self, code, obj):
        data = json.dumps(obj, ensure_ascii=False).encode()
        self.send_response(code); self.send_header("Content-Type", "application/json; charset=utf-8"); self.send_header("Content-Length", str(len(data))); self.end_headers(); self.wfile.write(data)
    def do_GET(self):
        if self.path.startswith("/v1/models"):
            self._send(200, {"object": "list", "data": [{"id": "dsh-bridge", "object": "model", "owned_by": "shengtan"}]})
        elif self.path == "/health":
            self._send(200, {"status": "ok", "protocol": "a2ui/1"})
        else:
            self._send(404, {"error": {"message": "not found"}})
    def do_POST(self):
        if not self.path.startswith("/v1/chat/completions"):
            self._send(404, {"error": {"message": "not found"}}); return
        try:
            length = int(self.headers.get("Content-Length", "0")); body = json.loads(self.rfile.read(length) or b"{}")
            msgs = body.get("messages", []); prompt = next((m.get("content", "") for m in reversed(msgs) if m.get("role") == "user"), "")
            if not isinstance(prompt, str): prompt = str(prompt)
            content = respond(prompt.strip())
            self._send(200, {"id": "chatcmpl-" + str(int(time.time()*1000)), "object": "chat.completion", "created": int(time.time()), "model": body.get("model") or "dsh-bridge", "choices": [{"index": 0, "message": {"role": "assistant", "content": content}, "finish_reason": "stop"}], "usage": {"prompt_tokens": 1, "completion_tokens": 1, "total_tokens": 2}})
        except Exception as e:
            self._send(400, {"error": {"message": str(e)}})

if __name__ == "__main__":
    p = argparse.ArgumentParser(); p.add_argument("--host", default="127.0.0.1"); p.add_argument("--port", type=int, default=11435); a = p.parse_args()
    print(f"ShengTan A2UI Agent Bridge on http://{a.host}:{a.port}/v1", flush=True)
    ThreadingHTTPServer((a.host, a.port), Handler).serve_forever()
