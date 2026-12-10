Binits-MacBook-Pro:Rollingstone-SCM binitdatta$ infra/local/api/inventory-api.sh
1. Access tokens from realm rollingstone-tenant-a (private_key_jwt)
   issuer=http://localhost:8080/realms/rollingstone-tenant-a client=rollingstone-inbound-service-client tenant=tenant-a scope='inventory.receive' expires in 300s
   issuer=http://localhost:8080/realms/rollingstone-tenant-a client=rollingstone-wave-planning-service-client tenant=tenant-a scope='inventory.reserve inventory.read' expires in 300s

2. POST http://localhost:8090/v1/inventory/receipts  (receive 10 x SKU-DEMO into WH-1; Idempotency-Key demo-receipt-1796910202-9442)
   HTTP 201
   {
   "transactionId": "16d4207e-a174-4803-9125-a1d96df3959c",
   "balanceId": "f17cf1a4-bc00-4083-bf30-f278daf8c3b3",
   "received": 10,
   "onHand": 10,
   "reserved": 0,
   "available": 10
   }

3. GET http://localhost:8090/v1/inventory/availability?warehouseId=WH-1&sku=SKU-DEMO
   HTTP 200
   {
   "warehouseId": "WH-1",
   "sku": "SKU-DEMO",
   "available": 10,
   "balances": [
   {
   "balanceId": "f17cf1a4-bc00-4083-bf30-f278daf8c3b3",
   "warehouseId": "WH-1",
   "ownerId": "OWNER-1",
   "sku": "SKU-DEMO",
   "locationId": "A-01-01",
   "lpn": "",
   "lot": "",
   "serialNumber": "",
   "disposition": "AVAILABLE",
   "uom": "EA",
   "onHand": 10,
   "reserved": 0,
   "available": 10
   }
   ]
   }
   Binits-MacBook-Pro:Rollingstone-SCM binitdatta$ 

Binits-MacBook-Pro:Rollingstone-SCM binitdatta$ infra/local/api/inventory-api.sh --sku SKU-1 --quantity 25
1. Access tokens from realm rollingstone-tenant-a (private_key_jwt)
   issuer=http://localhost:8080/realms/rollingstone-tenant-a client=rollingstone-inbound-service-client tenant=tenant-a scope='inventory.receive' expires in 300s
   issuer=http://localhost:8080/realms/rollingstone-tenant-a client=rollingstone-wave-planning-service-client tenant=tenant-a scope='inventory.reserve inventory.read' expires in 300s

2. POST http://localhost:8090/v1/inventory/receipts  (receive 25 x SKU-1 into WH-1; Idempotency-Key demo-receipt-1796910257-23691)
   HTTP 201
   {
   "transactionId": "7285d3a3-de0d-4f2f-b327-459e27e685b8",
   "balanceId": "8038f9d4-24ca-4526-8d9a-4022fc22cabd",
   "received": 25,
   "onHand": 25,
   "reserved": 0,
   "available": 25
   }

3. GET http://localhost:8090/v1/inventory/availability?warehouseId=WH-1&sku=SKU-1
   HTTP 200
   {
   "warehouseId": "WH-1",
   "sku": "SKU-1",
   "available": 25,
   "balances": [
   {
   "balanceId": "8038f9d4-24ca-4526-8d9a-4022fc22cabd",
   "warehouseId": "WH-1",
   "ownerId": "OWNER-1",
   "sku": "SKU-1",
   "locationId": "A-01-01",
   "lpn": "",
   "lot": "",
   "serialNumber": "",
   "disposition": "AVAILABLE",
   "uom": "EA",
   "onHand": 25,
   "reserved": 0,
   "available": 25
   }
   ]
   }
   Binits-MacBook-Pro:Rollingstone-SCM binitdatta$ 

Binits-MacBook-Pro:Rollingstone-SCM binitdatta$ infra/local/api/inventory-api.sh --tenant tenant-b
1. Access tokens from realm rollingstone-tenant-b (private_key_jwt)
   issuer=http://localhost:8080/realms/rollingstone-tenant-b client=rollingstone-inbound-service-client tenant=tenant-b scope='inventory.receive' expires in 300s
   issuer=http://localhost:8080/realms/rollingstone-tenant-b client=rollingstone-wave-planning-service-client tenant=tenant-b scope='inventory.reserve inventory.read' expires in 299s

2. POST http://localhost:8090/v1/inventory/receipts  (receive 10 x SKU-DEMO into WH-1; Idempotency-Key demo-receipt-1796910275-29935)
   HTTP 201
   {
   "transactionId": "b1166f86-467f-46b0-bfb0-ebe27b0bd191",
   "balanceId": "232465db-226c-4e17-b5bd-4330ce2d3ed4",
   "received": 10,
   "onHand": 10,
   "reserved": 0,
   "available": 10
   }

3. GET http://localhost:8090/v1/inventory/availability?warehouseId=WH-1&sku=SKU-DEMO
   HTTP 200
   {
   "warehouseId": "WH-1",
   "sku": "SKU-DEMO",
   "available": 10,
   "balances": [
   {
   "balanceId": "232465db-226c-4e17-b5bd-4330ce2d3ed4",
   "warehouseId": "WH-1",
   "ownerId": "OWNER-1",
   "sku": "SKU-DEMO",
   "locationId": "A-01-01",
   "lpn": "",
   "lot": "",
   "serialNumber": "",
   "disposition": "AVAILABLE",
   "uom": "EA",
   "onHand": 10,
   "reserved": 0,
   "available": 10
   }
   ]
   }
   Binits-MacBook-Pro:Rollingstone-SCM binitdatta$ 

infra/local/api/inventory-api.sh --help

Binits-MacBook-Pro:Rollingstone-SCM binitdatta$ infra/local/api/inventory-api.sh --help
# Calls the Rollingstone inventory API with workload access tokens:
#   1. gets access tokens (client credentials + private_key_jwt) from the tenant's Keycloak realm
#   2. POST /v1/inventory/receipts      as rollingstone-inbound-service-client        (scope inventory.receive)
#   3. GET  /v1/inventory/availability  as rollingstone-wave-planning-service-client  (scope inventory.read)
#
# Usage: infra/local/api/inventory-api.sh [--tenant tenant-a] [--warehouse WH-1] [--sku SKU-DEMO] [--quantity 10]
# Settings: ROLLINGSTONE_INVENTORY_URL (default http://localhost:8090)
#           ROLLINGSTONE_KEYCLOAK_URL  (default http://localhost:8080; the Compose stack uses http://localhost:8180)
# Exits non-zero if a call does not return the expected status.
Binits-MacBook-Pro:Rollingstone-SCM binitdatta$ 

