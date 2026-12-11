"""Rollingstone platform operator client for rollingstone-tenant-service; run through tenant-api.sh.

Standard library only. Signs in with Authorization Code + PKCE (S256) through a loopback redirect (RFC 8252), keeps the
access token in memory, and calls the platform API. Local development only (ADR-0001).

Implements: docs/plan/PHASE-3A-SAAS-FOUNDATION.md §3.1 "Script"; DEV-12; FEDRAMP §4; WMS §19 "Request controls"
"""

import base64
import hashlib
import http.server
import json
import os
import secrets
import sys
import threading
import urllib.error
import urllib.parse
import urllib.request
import uuid
import webbrowser

KEYCLOAK = os.environ.get("ROLLINGSTONE_KEYCLOAK_URL", "http://localhost:8080").rstrip("/")
TENANT_API = os.environ.get("ROLLINGSTONE_TENANT_URL", "http://localhost:8092").rstrip("/") + "/v1/platform/tenants"
PORT = int(os.environ.get("ROLLINGSTONE_PLATFORM_CLI_PORT", "4299"))
REALM = f"{KEYCLOAK}/realms/rollingstone-platform/protocol/openid-connect"
CLIENT_ID = "rollingstone-platform-cli"
REDIRECT_URI = f"http://127.0.0.1:{PORT}/callback"
LOGIN_TIMEOUT_SECONDS = 300


def fail(message):
    print(f"tenant-api: {message}", file=sys.stderr)
    sys.exit(1)


def b64url(data):
    return base64.urlsafe_b64encode(data).rstrip(b"=").decode()


def sign_in():
    """Returns an access token for the signed-in platform operator. The token is never printed."""
    state = secrets.token_urlsafe(32)
    verifier = secrets.token_urlsafe(64)
    challenge = b64url(hashlib.sha256(verifier.encode()).digest())
    result = {}
    done = threading.Event()

    class Callback(http.server.BaseHTTPRequestHandler):
        def do_GET(self):
            url = urllib.parse.urlsplit(self.path)
            if url.path != "/callback":
                self.send_error(404)
                return
            query = urllib.parse.parse_qs(url.query)
            if query.get("state", [None])[0] != state:
                result["error"] = "the sign-in response did not carry this login's state; ignored"
            elif "error" in query:
                result["error"] = "sign-in refused: " + query["error"][0]
            else:
                result["code"] = query.get("code", [None])[0]
            self.send_response(200)
            self.send_header("Content-Type", "text/plain; charset=utf-8")
            self.send_header("Cache-Control", "no-store")
            self.end_headers()
            self.wfile.write(b"Rollingstone: you can close this tab and return to the terminal.\n")
            done.set()

        def log_message(self, *args):  # no request log: the query string carries the code
            pass

    try:
        server = http.server.HTTPServer(("127.0.0.1", PORT), Callback)
    except OSError as ex:
        fail(f"cannot listen on 127.0.0.1:{PORT} for the sign-in redirect ({ex.strerror})")
    threading.Thread(target=server.serve_forever, daemon=True).start()
    authorize = REALM + "/auth?" + urllib.parse.urlencode({
        "client_id": CLIENT_ID, "response_type": "code", "scope": "openid", "redirect_uri": REDIRECT_URI,
        "state": state, "code_challenge": challenge, "code_challenge_method": "S256"})
    print("tenant-api: sign in as a platform operator in your browser. If it does not open, visit:", file=sys.stderr)
    print(f"  {authorize}", file=sys.stderr)
    webbrowser.open(authorize)
    finished = done.wait(LOGIN_TIMEOUT_SECONDS)
    server.shutdown()
    if not finished:
        fail("no sign-in within five minutes")
    if "error" in result or not result.get("code"):
        fail(result.get("error", "the sign-in response had no code"))
    form = urllib.parse.urlencode({
        "grant_type": "authorization_code", "code": result["code"], "redirect_uri": REDIRECT_URI,
        "client_id": CLIENT_ID, "code_verifier": verifier}).encode()
    status, _, body = request("POST", REALM + "/token", None, form, "application/x-www-form-urlencoded")
    if status != 200:
        fail(f"token request answered {status}: {body.get('error_description') or body.get('error')}")
    token = body["access_token"]
    claims = json.loads(base64.urlsafe_b64decode(token.split(".")[1] + "=" * (-len(token.split(".")[1]) % 4)))
    roles = claims.get("realm_access", {}).get("roles", [])
    print(f"tenant-api: signed in as {claims.get('preferred_username')} (issuer {claims.get('iss')}, roles {roles})",
          file=sys.stderr)
    return token


def request(method, url, token, data=None, content_type="application/json", headers=None):
    """Returns (status, headers, JSON body or {})."""
    req = urllib.request.Request(url, data=data, method=method)
    req.add_header("Accept", "application/json, application/problem+json")
    if data is not None:
        req.add_header("Content-Type", content_type)
    if token:
        req.add_header("Authorization", "Bearer " + token)
    for name, value in (headers or {}).items():
        req.add_header(name, value)
    try:
        with urllib.request.urlopen(req, timeout=120) as response:
            return response.status, response.headers, parse(response.read())
    except urllib.error.HTTPError as ex:
        return ex.code, ex.headers, parse(ex.read())
    except urllib.error.URLError as ex:
        fail(f"cannot reach {url}: {ex.reason}")


def parse(raw):
    try:
        return json.loads(raw) if raw else {}
    except ValueError:
        return {"detail": raw.decode(errors="replace")[:200]}


def tenant_url(key):
    return TENANT_API + "/" + urllib.parse.quote(key, safe="")


def show_tenant(view):
    print(f"tenant {view.get('tenantKey')}: {view.get('status')} (tier {view.get('tier')}, cell {view.get('cell')},"
          f" version {view.get('version')})")
    if view.get("issuer"):
        print(f"  issuer {view['issuer']}")
    run = view.get("provisioning") or {}
    if run:
        print(f"  provisioning attempt {run.get('attempt')}: {run.get('status')}"
              + (", realm removed" if run.get("realmRemoved") else ""))
        for step in run.get("steps", []):
            line = f"    {step.get('step'):<22} {step.get('status'):<7} attempts {step.get('attempts')}"
            if step.get("detail"):
                line += f"  {step['detail']}"
            print(line)


def show_problem(status, body):
    print(f"tenant-api: {status} {body.get('title', '')}: {body.get('detail', '')}", file=sys.stderr)
    if body.get("failedStep"):
        print(f"  failed step {body['failedStep']}, attempt {body.get('attempt')}", file=sys.stderr)
    sys.exit(1)


def provision(key, name):
    token = sign_in()
    body = json.dumps({"tenantKey": key, "displayName": name}).encode()
    status, _, result = request("POST", TENANT_API, token, body, headers={"Idempotency-Key": str(uuid.uuid4())})
    if status not in (200, 201, 202):
        show_problem(status, result)
    if result.get("outcome") == "UPDATED":
        print("Updated: the provisioning steps added since this tenant was provisioned have run.")
    else:
        print({201: "Provisioned.", 200: "Already provisioned: nothing changed.",
               202: "Active, but a later step failed: run the same command again to resume."}[status])
    show_tenant(result.get("tenant", {}))
    administrator = result.get("administrator")
    if administrator:
        print()
        print(f"First tenant administrator: {administrator['username']} in realm rollingstone-{key}")
        print(f"Temporary password (shown once, stored nowhere): {administrator['temporaryPassword']}")
        print("At first sign-in Keycloak asks for a new password and a passkey.")


def status(key):
    token = sign_in()
    code, _, result = request("GET", tenant_url(key), token)
    if code != 200:
        show_problem(code, result)
    show_tenant(result)


def suspend(key, confirmed):
    if not confirmed:
        typed = input(f"Suspend tenant {key}? Every service stops trusting its tokens. Type the tenant key to confirm: ")
        if typed.strip() != key:
            fail("not confirmed; nothing changed")
    token = sign_in()
    code, headers, result = request("GET", tenant_url(key), token)
    if code != 200:
        show_problem(code, result)
    code, _, result = request("POST", tenant_url(key) + "/suspend", token, headers={"If-Match": headers["ETag"]})
    if code != 200:
        show_problem(code, result)
    print("Suspended.")
    show_tenant(result)


def main(args):
    usage = "usage: tenant-api.sh provision KEY \"Display name\" | status KEY | suspend KEY [--yes]"
    if len(args) == 3 and args[0] == "provision":
        provision(args[1], args[2])
    elif len(args) == 2 and args[0] == "status":
        status(args[1])
    elif len(args) in (2, 3) and args[0] == "suspend" and (len(args) == 2 or args[2] == "--yes"):
        suspend(args[1], len(args) == 3)
    else:
        fail(usage)


if __name__ == "__main__":
    main(sys.argv[1:])
