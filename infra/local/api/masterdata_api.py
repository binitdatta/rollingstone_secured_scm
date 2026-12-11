"""Rollingstone client for rollingstone-masterdata-service; run through masterdata-api.sh.

Standard library only. Each command names who acts (for example maintainer.tenant-a or approver.tenant-a) and signs
that person in exactly as access_api.py does (Authorization Code + PKCE S256 on rollingstone-web, token in memory
only). Sensitive changes come back as change requests that a different person approves (ADR-0006 §5).
Local development only (ADR-0001): synthetic data.

Implements: docs/plan/PHASE-3A-SAAS-FOUNDATION.md §3.4, §5; ADR-0006 §5; WMS §04, §19 "Request controls"
"""

import importlib.util
import json
import os
import pathlib
import secrets
import sys
import urllib.parse

_spec = importlib.util.spec_from_file_location("access_api", pathlib.Path(__file__).with_name("access_api.py"))
common = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(common)
common.PROGRAM = "masterdata-api"

API = os.environ.get("ROLLINGSTONE_MASTERDATA_URL", "http://localhost:8098").rstrip("/") + "/v1/masterdata"
PARTNER_TYPES = ("SUPPLIER", "STORE", "INVENTORY_OWNER", "CARRIER", "CUSTOMER_DESTINATION")
SCHEMES = ("GLN", "DUNS", "SCAC", "EDI", "STORE_NUMBER", "OTHER")
fail = common.fail


def problem(status, body):
    hint = {401: " (is the tenant active, and did you sign in to the right realm?)",
            403: " (your roles do not allow this; approvers never approve their own change)",
            404: " (it does not exist, or it is outside your scope: the two look the same)",
            409: "",
            412: " (someone changed it since you read it; run the command again)"}.get(status, "")
    fail(f"{status} {body.get('title', '')}: {body.get('detail', '')}{hint}")


def call(method, path, token, body=None, headers=None, ok=(200,)):
    data = None if body is None else json.dumps(body).encode()
    status, response_headers, result = common.request(method, API + path, token, data, headers=headers)
    if status not in ok:
        problem(status, result)
    return status, response_headers, result


def etag(token, path):
    return call("GET", path, token)[1]["ETag"]


def quoted(value):
    return urllib.parse.quote(value, safe="")


def synthetic_gtin():
    """A GTIN-13 with GS1 prefix 2 (restricted circulation, for internal use): never a real product's number."""
    body = "2" + "".join(secrets.choice("0123456789") for _ in range(11))
    total = sum(int(d) * (3 if i % 2 == 0 else 1) for i, d in enumerate(reversed(body)))
    return body + str((10 - total % 10) % 10)


def pairs(items, what):
    result = []
    for item in items:
        key, sep, value = item.partition("=")
        if not sep or not key or not value:
            fail(f"{what}: use KEY=VALUE, got {item}")
        result.append((key, value))
    return result


def identifiers(items):
    found = pairs(items, "identifier")
    for scheme, _ in found:
        if scheme not in SCHEMES:
            fail("identifier scheme is one of " + ", ".join(SCHEMES))
    return [{"scheme": scheme, "value": value} for scheme, value in found]


def conversions(items):
    found = pairs(items, "conversion")
    for uom, units in found:
        if not units.isdigit():
            fail(f"conversion {uom}={units}: the number of base units is a whole number")
    return [{"uom": uom, "baseUnits": int(units)} for uom, units in found]


def yes(text, name):
    if text not in ("yes", "no"):
        fail(f"{name} is yes or no")
    return text == "yes"


def show_partner(partner, tag):
    print(f"{partner['partnerId']}: {partner['type']} {partner['name']}, {partner['status']}, version"
          f" {partner['version']} (ETag {tag})")
    for identifier in partner["identifiers"]:
        print(f"  identifier {identifier['scheme']:<12} {identifier['value']}")
    for window in partner["serviceCalendar"]:
        print(f"  open       {window['day']:<12} {window['opens']}-{window['closes']} ({partner['timeZone']})")
    if partner.get("pendingChangeRequestId"):
        print(f"  waiting for approval: change request {partner['pendingChangeRequestId']}")


def show_item(item, tag):
    tracking = [name for name, on in (("lot", item["lotTracked"]), ("serial", item["serialTracked"])) if on]
    print(f"{item['ownerId']}/{item['sku']}: {item['description']}, base unit {item['baseUom']}, tracking"
          f" {', '.join(tracking) or 'none'}, {item['status']}, version {item['version']} (ETag {tag})")
    for conversion in item["uomConversions"]:
        print(f"  1 {conversion['uom']:<6} = {conversion['baseUnits']} {item['baseUom']}")
    for barcode in item["barcodes"]:
        print(f"  barcode {barcode['value']:<16} {barcode['type']:<6} {barcode['uom']}")
    if item.get("pendingChangeRequestId"):
        print(f"  waiting for approval: change request {item['pendingChangeRequestId']}")


def show_request(request):
    decided = ""
    if request.get("checker"):
        decided = f", decided by {request['checker']}"
    reason = f" ({request['decisionReason']})" if request.get("decisionReason") else ""
    print(f"{request['requestId']}  {request['status']:<9} {request['kind']:<21} {request['targetId']}")
    print(f"    proposed by {request['maker']}{decided}{reason}")
    print(f"    before {json.dumps(request['before'])}")
    print(f"    after  {json.dumps(request['after'])}")


def accepted(request):
    print("Proposed; nothing has changed yet. A different person with master-data-approver approves it:")
    show_request(request)


def main(args):
    usage = ("usage: masterdata-api.sh TENANT USER COMMAND ...  where COMMAND is one of:\n"
             "  partners [TYPE] | partner ID | create-partner ID TYPE NAME [SCHEME=VALUE ...] |\n"
             "  set-identifiers ID [SCHEME=VALUE ...] | activate ID [REASON] | deactivate ID [REASON] |\n"
             "  items [OWNER] | item OWNER SKU | barcode CODE | create-item OWNER SKU DESCRIPTION BASE_UOM [UOM=UNITS ...] |\n"
             "  add-gtin OWNER SKU UOM [GTIN] | set-tracking OWNER SKU LOT(yes|no) SERIAL(yes|no) [REASON] |\n"
             "  set-conversions OWNER SKU [UOM=UNITS ...] | requests [STATUS] | request ID | approve ID [REASON] |\n"
             "  reject ID REASON | withdraw ID [REASON]")
    if len(args) < 3 or not common.TENANT_KEY.match(args[0]):
        fail(usage)
    tenant, user, command, rest = args[0], args[1], args[2], args[3:]

    def token():
        return common.sign_in(tenant, user)

    if command == "partners" and len(rest) <= 1:
        query = {"limit": 500}
        if rest:
            query["type"] = rest[0]
        _, _, page = call("GET", "/partners?" + urllib.parse.urlencode(query), token())
        for p in page["partners"]:
            print(f"{p['partnerId']:<24} {p['type']:<21} {p['status']:<9} {p['name']}")
        if not page["partners"]:
            print("No partners within your scope.")
    elif command == "partner" and len(rest) == 1:
        _, headers, partner = call("GET", "/partners/" + quoted(rest[0]), token())
        show_partner(partner, headers["ETag"])
    elif command == "create-partner" and len(rest) >= 3:
        if rest[1] not in PARTNER_TYPES:
            fail("TYPE is one of " + ", ".join(PARTNER_TYPES))
        _, headers, partner = call("POST", "/partners", token(), {"partnerId": rest[0], "type": rest[1],
                                   "name": rest[2], "identifiers": identifiers(rest[3:])}, ok=(201,))
        if partner.get("pendingChangeRequestId"):
            print("Created INACTIVE; PartnerChanged published. Its activation waits for a different person's approval.")
        else:
            print("Created ACTIVE; PartnerChanged published.")
        show_partner(partner, headers["ETag"])
    elif command == "set-identifiers" and len(rest) >= 1:
        t = token()
        path = "/partners/" + quoted(rest[0])
        _, _, request = call("PUT", path + "/identifiers", t, {"identifiers": identifiers(rest[1:])},
                             {"If-Match": etag(t, path)}, ok=(202,))
        accepted(request)
    elif command in ("activate", "deactivate") and len(rest) in (1, 2):
        t = token()
        path = "/partners/" + quoted(rest[0])
        body = {"reason": rest[1]} if len(rest) == 2 else {}
        status, headers, result = call("POST", f"{path}/{command}", t, body, {"If-Match": etag(t, path)}, ok=(200, 202))
        if status == 202:
            accepted(result)
        else:
            print(f"{command.capitalize()}d; PartnerChanged published.")
            show_partner(result, headers["ETag"])
    elif command == "items" and len(rest) <= 1:
        t = token()
        shown, after = 0, None
        while True:
            query = {"limit": 500}
            if rest:
                query["ownerId"] = rest[0]
            if after:
                query["after"] = after
            _, _, page = call("GET", "/items?" + urllib.parse.urlencode(query), t)
            for i in page["items"]:
                if shown < 50:
                    print(f"{i['ownerId'] + '/' + i['sku']:<40} {i['status']:<9} {i['baseUom']:<5} {i['description']}")
                shown += 1
            after = page.get("next")
            if not after:
                break
        print(f"{shown} items within your scope" + (" (first 50 shown)" if shown > 50 else "") + ".")
    elif command == "item" and len(rest) == 2:
        _, headers, item = call("GET", f"/items/{quoted(rest[0])}/{quoted(rest[1])}", token())
        show_item(item, headers["ETag"])
    elif command == "barcode" and len(rest) == 1:
        _, headers, item = call("GET", "/barcodes/" + quoted(rest[0]), token())
        show_item(item, headers["ETag"])
    elif command == "create-item" and len(rest) >= 4:
        _, headers, item = call("POST", "/items", token(), {"ownerId": rest[0], "sku": rest[1], "description": rest[2],
                                "baseUom": rest[3], "uomConversions": conversions(rest[4:])}, ok=(201,))
        print("Created; ItemChanged published.")
        show_item(item, headers["ETag"])
    elif command == "add-gtin" and len(rest) in (3, 4):
        t = token()
        path = f"/items/{quoted(rest[0])}/{quoted(rest[1])}"
        _, headers, item = call("GET", path, t)
        gtin = rest[3] if len(rest) == 4 else synthetic_gtin()
        barcodes = item["barcodes"] + [{"value": gtin, "type": "GTIN", "uom": rest[2]}]
        _, headers, item = call("PUT", path, t, {"description": item["description"], "dimensions": item["dimensions"],
                                "pallet": item["pallet"], "barcodes": barcodes, "status": item["status"]},
                                {"If-Match": headers["ETag"]})
        print(f"GTIN {gtin} added for {rest[2]}; ItemChanged published.")
        show_item(item, headers["ETag"])
    elif command == "set-tracking" and len(rest) in (4, 5):
        t = token()
        path = f"/items/{quoted(rest[0])}/{quoted(rest[1])}"
        body = {"lotTracked": yes(rest[2], "LOT"), "serialTracked": yes(rest[3], "SERIAL")}
        if len(rest) == 5:
            body["reason"] = rest[4]
        _, _, request = call("PUT", path + "/tracking", t, body, {"If-Match": etag(t, path)}, ok=(202,))
        accepted(request)
    elif command == "set-conversions" and len(rest) >= 2:
        t = token()
        path = f"/items/{quoted(rest[0])}/{quoted(rest[1])}"
        _, _, request = call("PUT", path + "/uom-conversions", t, {"uomConversions": conversions(rest[2:])},
                             {"If-Match": etag(t, path)}, ok=(202,))
        accepted(request)
    elif command == "requests" and len(rest) <= 1:
        query = {"limit": 500, "status": rest[0] if rest else "PENDING"}
        _, _, requests = call("GET", "/change-requests?" + urllib.parse.urlencode(query), token())
        for request in requests:
            show_request(request)
        if not requests:
            print(f"No {query['status'].lower()} change requests within your scope.")
    elif command == "request" and len(rest) == 1:
        _, _, request = call("GET", "/change-requests/" + quoted(rest[0]), token())
        show_request(request)
    elif command in ("approve", "reject", "withdraw") and len(rest) in (1, 2):
        if command == "reject" and len(rest) != 2:
            fail("a rejection says why: reject ID REASON")
        t = token()
        path = "/change-requests/" + quoted(rest[0])
        body = {"reason": rest[1]} if len(rest) == 2 else {}
        _, _, request = call("POST", f"{path}/{command}", t, body, {"If-Match": etag(t, path)})
        print({"approve": "Approved: the change took effect, and its event names this request as the cause.",
               "reject": "Rejected: nothing changed.", "withdraw": "Withdrawn: nothing changed."}[command])
        show_request(request)
    else:
        fail(usage)


if __name__ == "__main__":
    main(sys.argv[1:])
