#!/usr/bin/env python3
"""Narrow deployment agent for the private Yuni3 host.

Only accepts signed requests for the allow-listed GHCR repositories and runs
the fixed local release script. It never accepts commands or paths from clients.
"""
import hashlib
import hmac
import json
import os
import re
import subprocess
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

BASE = Path("/srv/yuni-deployer")
SECRET_FILE = BASE / "agent.secret"
STATE_FILE = BASE / "state.json"
RELEASE_SCRIPT = Path("/srv/docker/yuni/release.sh")
ALLOWED = {
    "host_image": re.compile(r"^ghcr\.io/yuier01/yuni3@sha256:[0-9a-f]{64}$"),
    "adapter_image": re.compile(r"^ghcr\.io/yuier01/yuni3-adapter-onebot@sha256:[0-9a-f]{64}$"),
}
DEPLOY_LOCK = threading.Lock()


def log(message):
    print(time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime()), message, flush=True)


def load_secret():
    value = SECRET_FILE.read_text(encoding="utf-8").strip()
    if len(value) < 32:
        raise RuntimeError("agent.secret is missing or too short")
    return value.encode()


def load_state():
    try:
        return json.loads(STATE_FILE.read_text(encoding="utf-8"))
    except (OSError, ValueError):
        return {}


def save_state(state):
    temp = STATE_FILE.with_suffix(".tmp")
    temp.write_text(json.dumps(state, ensure_ascii=False, indent=2), encoding="utf-8")
    os.replace(temp, STATE_FILE)


def validate(payload):
    if payload.get("repository") != "yuier01/Yuni3":
        raise ValueError("repository is not allow-listed")
    if not re.fullmatch(r"[0-9a-f]{40}", str(payload.get("source_sha", ""))):
        raise ValueError("invalid source_sha")
    if not re.fullmatch(r"[1-9][0-9]{0,17}", str(payload.get("run_id", ""))):
        raise ValueError("invalid run_id")
    if not re.fullmatch(r"[1-9][0-9]{0,5}", str(payload.get("run_attempt", ""))):
        raise ValueError("invalid run_attempt")
    for field, pattern in ALLOWED.items():
        if not pattern.fullmatch(str(payload.get(field, ""))):
            raise ValueError("invalid " + field)


def deploy(payload):
    validate(payload)
    with DEPLOY_LOCK:
        state = load_state()
        run_id = int(payload["run_id"])
        if (state.get("host_image") == payload["host_image"]
                and state.get("adapter_image") == payload["adapter_image"]
                and state.get("source_sha") == payload["source_sha"]):
            return 200, {"status": "already-deployed", **payload}
        if run_id < int(state.get("run_id", 0)):
            return 409, {"status": "stale-run", "current_run_id": state.get("run_id")}
        log("deploy start sha=%s run=%s" % (payload["source_sha"], payload["run_id"]))
        result = subprocess.run(
            [str(RELEASE_SCRIPT), payload["host_image"], payload["adapter_image"]],
            stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
            text=True, timeout=900, check=False)
        output_file = BASE / "last-release.log"
        output_file.write_text(result.stdout or "", encoding="utf-8")
        if result.returncode != 0:
            log("deploy failed exit=%s" % result.returncode)
            return 502, {"status": "failed", "exit_code": result.returncode,
                         "tail": (result.stdout or "")[-1500:]}
        state = dict(payload)
        state["deployed_at"] = time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime())
        save_state(state)
        log("deploy success sha=%s" % payload["source_sha"])
        return 200, {"status": "deployed", **state}


class Handler(BaseHTTPRequestHandler):
    server_version = "YuniDeployAgent/1"

    def do_GET(self):
        if self.path == "/health":
            self.respond(200, {"status": "ok", "service": "yuni-deploy-agent"})
        else:
            self.respond(404, {"status": "not-found"})

    def do_POST(self):
        if self.path != "/deploy":
            self.respond(404, {"status": "not-found"})
            return
        try:
            length = int(self.headers.get("Content-Length", "0"))
            if length <= 0 or length > 32768:
                raise ValueError("invalid body size")
            raw = self.rfile.read(length)
            supplied = self.headers.get("X-Yuni-Signature", "")
            expected = hmac.new(load_secret(), raw, hashlib.sha256).hexdigest()
            if not hmac.compare_digest(supplied, expected):
                self.respond(401, {"status": "invalid-signature"})
                return
            payload = json.loads(raw)
            timestamp = int(payload.get("timestamp", "0"))
            if abs(int(time.time()) - timestamp) > 900:
                self.respond(401, {"status": "expired"})
                return
            status, body = deploy(payload)
            self.respond(status, body)
        except (ValueError, KeyError, json.JSONDecodeError) as error:
            self.respond(400, {"status": "bad-request", "message": str(error)})
        except subprocess.TimeoutExpired:
            self.respond(504, {"status": "timeout"})
        except Exception as error:  # never leak internals or secrets
            log("agent error: %r" % (error,))
            self.respond(500, {"status": "internal-error"})

    def respond(self, status, body):
        raw = json.dumps(body, ensure_ascii=False).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(raw)))
        self.end_headers()
        self.wfile.write(raw)

    def log_message(self, fmt, *args):
        log("http " + fmt % args)


if __name__ == "__main__":
    BASE.mkdir(parents=True, exist_ok=True)
    os.chmod(BASE, 0o700)
    ThreadingHTTPServer(("127.0.0.1", 19090), Handler).serve_forever()
