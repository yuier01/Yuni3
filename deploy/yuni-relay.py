#!/usr/bin/env python3
"""Public webhook relay: validates GitHub callback arguments and signs one
small request for the private deployment agent over the reverse SSH tunnel."""
import hashlib
import hmac
import json
import re
import sys
import time
import urllib.error
import urllib.request
from pathlib import Path

SECRET_FILE = Path("/srv/yuni-deployer/agent.secret")
REPOSITORY = "yuier01/Yuni3"


def main():
    if len(sys.argv) != 7:
        print("usage: yuni-relay.py repository source_sha run_id run_attempt host_image adapter_image", file=sys.stderr)
        return 64
    repository, sha, run_id, attempt, host_image, adapter_image = sys.argv[1:]
    if repository != REPOSITORY or not re.fullmatch(r"[0-9a-f]{40}", sha):
        print("invalid repository or source SHA", file=sys.stderr)
        return 65
    if not re.fullmatch(r"[1-9][0-9]{0,17}", run_id) or not re.fullmatch(r"[1-9][0-9]{0,5}", attempt):
        print("invalid run identifier", file=sys.stderr)
        return 65
    if not re.fullmatch(r"ghcr\.io/yuier01/yuni3@sha256:[0-9a-f]{64}", host_image):
        print("invalid host image", file=sys.stderr)
        return 65
    if not re.fullmatch(r"ghcr\.io/yuier01/yuni3-adapter-onebot@sha256:[0-9a-f]{64}", adapter_image):
        print("invalid adapter image", file=sys.stderr)
        return 65
    payload = {
        "repository": repository, "source_sha": sha, "run_id": run_id,
        "run_attempt": attempt, "host_image": host_image,
        "adapter_image": adapter_image, "timestamp": str(int(time.time())),
    }
    raw = json.dumps(payload, separators=(",", ":")).encode()
    secret = SECRET_FILE.read_text(encoding="utf-8").strip().encode()
    signature = hmac.new(secret, raw, hashlib.sha256).hexdigest()
    request = urllib.request.Request(
        "http://127.0.0.1:19091/deploy", data=raw, method="POST",
        headers={"Content-Type": "application/json", "X-Yuni-Signature": signature})
    try:
        with urllib.request.urlopen(request, timeout=900) as response:
            body = response.read().decode("utf-8", "replace")
            print(body)
            return 0 if 200 <= response.status < 300 else 1
    except urllib.error.HTTPError as error:
        print(error.read().decode("utf-8", "replace"), file=sys.stderr)
        return 1
    except Exception as error:
        print("relay failed: %s" % error, file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())
