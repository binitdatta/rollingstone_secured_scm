"""Signs a synthetic user in to rollingstone-web the way the portal does (Authorization Code + PKCE S256) and prints
their realm roles. Proves that the password in the users file works. Never prints the password or a token.

Usage: python3 -I signin_check.py KEYCLOAK_URL TENANT USERNAME USERS_ENV_FILE
Implements: docs/plan/PHASE-3A-SAAS-FOUNDATION.md §5 (local runbook); FEDRAMP §4; DEV-06. Synthetic users only.
"""
import base64
import hashlib
import html
import http.cookiejar
import json
import re
import secrets
import sys
import urllib.parse
import urllib.request

keycloak, tenant, username, users_file = sys.argv[1:5]
passwords = dict(line.strip().split("=", 1) for line in open(users_file) if "=" in line and not line.startswith("#"))
if username not in passwords:
    sys.exit(f"{username}: no password in {users_file}")
endpoint = f"{keycloak}/realms/rollingstone-{tenant}/protocol/openid-connect"
redirect = "http://localhost:4200/callback"
verifier = secrets.token_urlsafe(64)
challenge = base64.urlsafe_b64encode(hashlib.sha256(verifier.encode()).digest()).rstrip(b"=").decode()
jar = http.cookiejar.CookieJar()


class Redirected(Exception):
    pass


class StopAtCallback(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        if newurl.startswith(redirect):
            raise Redirected(newurl)
        return super().redirect_request(req, fp, code, msg, headers, newurl)


opener = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(jar), StopAtCallback)
page = opener.open(endpoint + "/auth?" + urllib.parse.urlencode({
    "client_id": "rollingstone-web", "response_type": "code", "scope": "openid", "redirect_uri": redirect,
    "state": secrets.token_urlsafe(16), "code_challenge": challenge, "code_challenge_method": "S256"})).read().decode()
action = html.unescape(re.search(r'action="([^"]+)"', page).group(1))
for cookie in jar:
    cookie.secure = False  # Keycloak on http://localhost in the local stack
try:
    result = opener.open(action, urllib.parse.urlencode({"username": username, "password": passwords[username]})
                         .encode()).read().decode()
    # Keycloak's themes put the message in an element whose id or class names the error; take its first text.
    messages = [html.unescape(m).strip() for m in re.findall(
        r'(?:kc-feedback-text|input-error[\w-]*|kc-error-message|alert-error)[^>]*>(?:\s*<[^>]+>)*\s*([^<]+)', result)]
    messages = [m for m in messages if m]
    reason = messages[0] if messages else "Keycloak showed another page (a required action, such as a passkey?)"
    if "Invalid username or password" in reason:
        reason += " (a wrong password, or locked out by repeated failures: Keycloak says the same for both)"
    sys.exit(f"{username}: sign-in FAILED: {reason}")
except Redirected as redirected:
    code = urllib.parse.parse_qs(urllib.parse.urlsplit(str(redirected)).query)["code"][0]
tokens = json.load(urllib.request.urlopen(endpoint + "/token", urllib.parse.urlencode({
    "grant_type": "authorization_code", "code": code, "redirect_uri": redirect, "client_id": "rollingstone-web",
    "code_verifier": verifier}).encode()))
payload = tokens["access_token"].split(".")[1]
claims = json.loads(base64.urlsafe_b64decode(payload + "=" * (-len(payload) % 4)))
roles = sorted(r for r in claims.get("realm_access", {}).get("roles", []) if not r.startswith("default-roles-"))
print(f"{username}: signs in; roles {', '.join(roles) or '(none)'}")
