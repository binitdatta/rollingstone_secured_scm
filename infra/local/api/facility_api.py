"""Rollingstone client for rollingstone-facility-service; run through facility-api.sh.

Standard library only. Signs in exactly as access_api.py does (Authorization Code + PKCE S256 on rollingstone-web,
token in memory only) and calls the facility API. What you see and may change depends on your roles and on the
facility scope the tenant administrator gave you (ADR-0006). Local development only (ADR-0001): synthetic data.

Implements: docs/plan/PHASE-3A-SAAS-FOUNDATION.md §3.3, §5; ADR-0006; WMS §04, §19 "Request controls"
"""

import importlib.util
import json
import os
import pathlib
import sys
import urllib.parse
import uuid

_spec = importlib.util.spec_from_file_location("access_api", pathlib.Path(__file__).with_name("access_api.py"))
common = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(common)
common.PROGRAM = "facility-api"

FACILITY_API = os.environ.get("ROLLINGSTONE_FACILITY_URL", "http://localhost:8096").rstrip("/") + "/v1/facility"
ZONE_TYPES = ("RECEIVING", "QC", "QUARANTINE", "RESERVE", "FORWARD_PICK", "CROSS_DOCK", "AUTOMATION", "PACKING",
              "STAGING", "SHIPPING", "RETURNS")
fail = common.fail


def problem(status, body):
    hint = {401: " (is the tenant active, and did you sign in to the right realm?)",
            403: " (your roles do not allow this)",
            404: " (it does not exist, or it is outside your facility scope: the two look the same)",
            412: " (someone changed it since you read it; run the command again)"}.get(status, "")
    fail(f"{status} {body.get('title', '')}: {body.get('detail', '')}{hint}")


def call(method, path, token, body=None, headers=None, ok=(200,)):
    data = None if body is None else json.dumps(body).encode()
    status, response_headers, result = common.request(method, FACILITY_API + path, token, data, headers=headers)
    if status not in ok:
        problem(status, result)
    return status, response_headers, result


def etag(token, path):
    return call("GET", path, token)[1]["ETag"]


def axis(text, name):
    """1-20 or 1-20:2 (zero-padded to 2), or a list A,B,C."""
    if "-" in text and "," not in text:
        bounds, _, width = text.partition(":")
        low, _, high = bounds.partition("-")
        if not (low.isdigit() and high.isdigit() and (not width or width.isdigit())):
            fail(f"{name}: use FROM-TO, FROM-TO:WIDTH or V1,V2,...")
        result = {"from": int(low), "to": int(high)}
        if width:
            result["width"] = int(width)
        return result
    return {"values": text.split(",")}


def show_warehouse(warehouse, tag):
    print(f"{warehouse['warehouseId']}: {warehouse['name']} ({warehouse['timeZone']}), {warehouse['status']},"
          f" version {warehouse['version']} (ETag {tag})")
    for building in warehouse["buildings"]:
        print(f"  building {building['code']:<10} {building['status']:<8} {building['name']}")
    for zone in warehouse["zones"]:
        print(f"  zone     {zone['code']:<10} {zone['status']:<8} {zone['type']:<13} in {zone['buildingCode']}:"
              f" {zone['name']}")


def show_location(location):
    a = location["attributes"]
    reason = f" ({location['statusReason']})" if location.get("statusReason") else ""
    print(f"{location['code']:<20} zone {location['zoneCode']:<10} {location['status']}{reason}, pick"
          f" {a.get('pickSequence')}, {a['temperatureClass']}, {','.join(a['equipment'])}, version {location['version']}")


def main(args):
    usage = ("usage: facility-api.sh TENANT warehouses | show WH | create-warehouse WH NAME TIMEZONE |"
             " add-building WH CODE NAME | add-zone WH CODE BUILDING TYPE NAME | location WH CODE |"
             " locations WH [ZONE] | add-location WH ZONE CODE | generate WH ZONE PATTERN AISLES BAYS LEVELS |"
             " block WH CODE REASON | unblock WH CODE REASON")
    if len(args) < 2 or not common.TENANT_KEY.match(args[0]):
        fail(usage)
    tenant, command, rest = args[0], args[1], args[2:]
    if command == "warehouses" and not rest:
        _, _, warehouses = call("GET", "/warehouses", common.sign_in(tenant))
        for w in warehouses:
            print(f"{w['warehouseId']:<16} {w['status']:<8} {w['timeZone']:<20} {w['name']}")
        if not warehouses:
            print("No warehouses within your scope.")
    elif command == "show" and len(rest) == 1:
        _, headers, warehouse = call("GET", "/warehouses/" + rest[0], common.sign_in(tenant))
        show_warehouse(warehouse, headers["ETag"])
    elif command == "create-warehouse" and len(rest) == 3:
        _, headers, warehouse = call("POST", "/warehouses", common.sign_in(tenant),
                                     {"warehouseId": rest[0], "name": rest[1], "timeZone": rest[2]}, ok=(201,))
        print("Created; WarehouseChanged published.")
        show_warehouse(warehouse, headers["ETag"])
    elif command == "add-building" and len(rest) == 3:
        token = common.sign_in(tenant)
        path = "/warehouses/" + rest[0]
        _, headers, warehouse = call("POST", path + "/buildings", token, {"code": rest[1], "name": rest[2]},
                                     {"If-Match": etag(token, path)}, ok=(201,))
        print("Building added; WarehouseChanged published.")
        show_warehouse(warehouse, headers["ETag"])
    elif command == "add-zone" and len(rest) == 5:
        if rest[3] not in ZONE_TYPES:
            fail("TYPE is one of " + ", ".join(ZONE_TYPES))
        token = common.sign_in(tenant)
        path = "/warehouses/" + rest[0]
        _, headers, warehouse = call("POST", path + "/zones", token, {"code": rest[1], "buildingCode": rest[2],
                                     "type": rest[3], "name": rest[4]}, {"If-Match": etag(token, path)}, ok=(201,))
        print("Zone added; WarehouseChanged published.")
        show_warehouse(warehouse, headers["ETag"])
    elif command == "location" and len(rest) == 2:
        _, _, location = call("GET", f"/warehouses/{rest[0]}/locations/{rest[1]}", common.sign_in(tenant))
        show_location(location)
    elif command == "locations" and len(rest) in (1, 2):
        token = common.sign_in(tenant)
        shown, after = 0, None
        while True:
            query = {"limit": 500}
            if len(rest) == 2:
                query["zone"] = rest[1]
            if after:
                query["after"] = after
            _, _, page = call("GET", f"/warehouses/{rest[0]}/locations?" + urllib.parse.urlencode(query), token)
            for location in page["locations"]:
                if shown < 20:
                    show_location(location)
                shown += 1
            after = page.get("next")
            if not after:
                break
        print(f"{shown} locations within your scope" + (" (first 20 shown)" if shown > 20 else "") + ".")
    elif command == "add-location" and len(rest) == 3:
        _, _, location = call("POST", f"/warehouses/{rest[0]}/locations", common.sign_in(tenant),
                              {"zoneCode": rest[1], "code": rest[2]}, ok=(201,))
        print("Location added; LocationChanged published.")
        show_location(location)
    elif command == "generate" and len(rest) == 6:
        body = {"zoneCode": rest[1], "codePattern": rest[2], "aisles": axis(rest[3], "AISLES"),
                "bays": axis(rest[4], "BAYS"), "levels": axis(rest[5], "LEVELS"),
                "pickSequence": {"start": 10, "step": 10, "serpentine": True}}
        key = "facility-api-" + str(uuid.uuid4())
        status, _, result = call("POST", f"/warehouses/{rest[0]}/locations/generate", common.sign_in(tenant), body,
                                 {"Idempotency-Key": key}, ok=(200, 201))
        print(f"Generated {result['count']} locations in one transaction, {result['firstCode']} to"
              f" {result['lastCode']}, with a serpentine pick sequence from 10 in steps of 10; one LocationChanged each.")
    elif command in ("block", "unblock") and len(rest) == 3:
        token = common.sign_in(tenant)
        path = f"/warehouses/{rest[0]}/locations/{rest[1]}"
        _, _, location = call("POST", f"{path}/{command}", token, {"reason": rest[2]}, {"If-Match": etag(token, path)})
        print(f"{'Blocked' if command == 'block' else 'Unblocked'}; LocationChanged published.")
        show_location(location)
    else:
        fail(usage)


if __name__ == "__main__":
    main(sys.argv[1:])
