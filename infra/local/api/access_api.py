"""Rollingstone tenant administrator client for rollingstone-access-service; run through access-api.sh.

Standard library only. Signs in to the tenant's realm with Authorization Code + PKCE (S256) on rollingstone-web, keeps
the access token in memory, and calls the access API. Local development only (ADR-0001).

Implements: docs/plan/PHASE-3A-SAAS-FOUNDATION.md §3.2, §5; ADR-0006; WMS §15, §19 "Request controls"; FEDRAMP §4
"""

import base64
import hashlib
import http.server
import json
import os
import re
import secrets
import sys
import threading
import urllib.error
import urllib.parse
import urllib.request
import webbrowser

KEYCLOAK = os.environ.get("ROLLINGSTONE_KEYCLOAK_URL", "http://localhost:8080").rstrip("/")
ACCESS_API = os.environ.get("ROLLINGSTONE_ACCESS_URL", "http://localhost:8094").rstrip("/") + "/v1/access"
CLIENT_ID = "rollingstone-web"
PORT = 4200
REDIRECT_URI = f"http://localhost:{PORT}/callback"
LOGIN_TIMEOUT_SECONDS = 300
TENANT_KEY = re.compile(r"^[a-z0-9][a-z0-9-]{0,62}$")
# The name in messages; facility_api.py reuses sign_in, request and fail under its own name.
PROGRAM = "access-api"


def fail(message):
    print(f"{PROGRAM}: {message}", file=sys.stderr)
    sys.exit(1)


def b64url(data):
    return base64.urlsafe_b64encode(data).rstrip(b"=").decode()


def sign_in(tenant):
    """Returns an access token for the signed-in tenant administrator. The token is never printed."""
    realm = f"{KEYCLOAK}/realms/rollingstone-{tenant}/protocol/openid-connect"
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
        fail(f"cannot listen on 127.0.0.1:{PORT} for the sign-in redirect ({ex.strerror}); is something else on it?")
    threading.Thread(target=server.serve_forever, daemon=True).start()
    authorize = realm + "/auth?" + urllib.parse.urlencode({
        "client_id": CLIENT_ID, "response_type": "code", "scope": "openid", "redirect_uri": REDIRECT_URI,
        "state": state, "code_challenge": challenge, "code_challenge_method": "S256"})
    print(f"{PROGRAM}: sign in to {tenant} in your browser. If it does not open, visit:",
          file=sys.stderr)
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
    status, _, body = request("POST", realm + "/token", None, form, "application/x-www-form-urlencoded")
    if status != 200:
        fail(f"token request answered {status}: {body.get('error_description') or body.get('error')}")
    token = body["access_token"]
    payload = token.split(".")[1]
    claims = json.loads(base64.urlsafe_b64decode(payload + "=" * (-len(payload) % 4)))
    roles = claims.get("realm_access", {}).get("roles", [])
    print(f"{PROGRAM}: signed in as {claims.get('preferred_username')} (tenant {claims.get('tenant')}, roles {roles})",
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
        with urllib.request.urlopen(req, timeout=60) as response:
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


def problem(status, body):
    hint = {401: " (is the tenant active, and did you sign in to the right realm?)",
            403: " (tenant administrators only; nobody changes their own access)"}.get(status, "")
    fail(f"{status} {body.get('title', '')}: {body.get('detail', '')}{hint}")


def call(method, path, token, body=None, headers=None, ok=(200,)):
    data = None if body is None else json.dumps(body).encode()
    status, response_headers, result = request(method, ACCESS_API + path, token, data, headers=headers)
    if status not in ok:
        problem(status, result)
    return response_headers, result


def user_id(token, username):
    _, users = call("GET", "/users?" + urllib.parse.urlencode({"search": username, "max": 100}), token)
    matches = [user for user in users if user["username"] == username]
    if not matches:
        fail(f"no user {username} in this realm")
    return matches[0]["id"]


def parse_scope(text):
    parts = text.split("/")
    if len(parts) > 3 or not all(parts):
        fail(f"scope {text}: use ALL, FACILITY, FACILITY/ZONE or FACILITY/ZONE/OWNER")
    scope = {"facility": parts[0]}
    if len(parts) > 1:
        scope["zone"] = parts[1]
    if len(parts) > 2:
        scope["owner"] = parts[2]
    return scope


def show(token, username):
    headers, user = call("GET", "/users/" + user_id(token, username), token)
    access = user["access"]
    scopes = ", ".join("/".join(v for v in (s["facility"], s.get("zone"), s.get("owner")) if v)
                       for s in access["scopes"]) or "none (denied everywhere)"
    print(f"{user['username']} ({'enabled' if user['enabled'] else 'disabled in Keycloak'}), id {user['id']}")
    print(f"  roles:  {', '.join(sorted(user['roles']))}")
    print(f"  status: {access['status']}, scopes: {scopes}, version {access['version']} (ETag {headers['ETag']})")


def main(args):
    usage = ("usage: access-api.sh TENANT users [SEARCH] | roles | show USER | history USER | grant USER ROLE |"
             " revoke USER ROLE | scopes USER SCOPE... | disable USER [--yes]")
    if len(args) < 2 or not TENANT_KEY.match(args[0]):
        fail(usage)
    tenant, command, rest = args[0], args[1], args[2:]
    if command == "users" and len(rest) <= 1:
        token = sign_in(tenant)
        query = urllib.parse.urlencode({"search": rest[0]} if rest else {"max": 100})
        _, users = call("GET", "/users?" + query, token)
        for user in users:
            print(f"{user['username']:<32} {'enabled' if user['enabled'] else 'disabled':<9} {user['id']}")
    elif command == "roles" and not rest:
        _, roles = call("GET", "/roles", sign_in(tenant))
        for role in roles:
            print(f"{role['name']:<26} {'privileged' if role['privileged'] else '':<11} {role['description']}")
    elif command == "show" and len(rest) == 1:
        show(sign_in(tenant), rest[0])
    elif command == "history" and len(rest) == 1:
        token = sign_in(tenant)
        _, history = call("GET", f"/users/{user_id(token, rest[0])}/history", token)
        for entry in history:
            scopes = ", ".join("/".join(v for v in (s["facility"], s.get("zone"), s.get("owner")) if v)
                               for s in entry["scopes"]) or "none"
            print(f"v{entry['version']} {entry['changedAt']} {entry['change']:<8} {entry['status']:<8} by"
                  f" {entry['changedBy']}: {scopes}")
    elif command in ("grant", "revoke") and len(rest) == 2:
        token = sign_in(tenant)
        call("PUT" if command == "grant" else "DELETE", f"/users/{user_id(token, rest[0])}/roles/{rest[1]}", token,
             ok=(204,))
        print(f"{'Granted' if command == 'grant' else 'Revoked'} {rest[1]}.")
        show(token, rest[0])
    elif command == "scopes" and len(rest) >= 2:
        scopes = [] if rest[1:] == ["none"] else [parse_scope(s) for s in rest[1:]]
        token = sign_in(tenant)
        uid = user_id(token, rest[0])
        headers, _ = call("GET", "/users/" + uid, token)
        call("PUT", f"/users/{uid}/scopes", token, {"scopes": scopes}, {"If-Match": headers["ETag"]})
        print("Scopes set; UserScopeChanged published.")
        show(token, rest[0])
    elif command == "disable" and (len(rest) == 1 or rest[1:] == ["--yes"]):
        if len(rest) == 1:
            typed = input(f"Disable {rest[0]} in {tenant}? Their sessions end now. Type the username to confirm: ")
            if typed.strip() != rest[0]:
                fail("not confirmed; nothing changed")
        token = sign_in(tenant)
        uid = user_id(token, rest[0])
        headers, _ = call("GET", "/users/" + uid, token)
        call("POST", f"/users/{uid}/disable", token, headers={"If-Match": headers["ETag"]})
        print("Disabled; sessions ended; UserDisabled published.")
        show(token, rest[0])
    else:
        fail(usage)


if __name__ == "__main__":
    main(sys.argv[1:])
