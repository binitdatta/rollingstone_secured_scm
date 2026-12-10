# Rollingstone Keycloak realm template

*Implements: docs/plan/PHASE-2-FOUNDATION.md §3; docs/plan/PHASE-3A-SAAS-FOUNDATION.md §2.4; DEV-03, DEV-04, DEV-05, DEV-06,
DEV-10, DEV-12; FEDRAMP §4, §7; WMS §14, §15, §16; ADR-0001, ADR-0006*

| File | What it is |
|---|---|
| `realm-template.json` | The single, versioned template (version 2) for every tenant realm `rollingstone-<tenant-key>` |
| `platform-realm-template.json` | The tenant-less `rollingstone-platform` realm (DEV-12 point 2): platform operators only, no `tenant` claim |
| `master-provisioner-client.json` | `rollingstone-tenant-provisioner` in the `master` realm, used only by `rollingstone-tenant-service` |
| `renderer/.../RealmRenderer.java` | Renders all three; JDK only |

`realm-template.json` is the single, versioned template for every tenant realm `rollingstone-<tenant-key>`.
`renderer/com/rollingstone/keycloak/RealmRenderer.java` fills in the tenant key, redirect URIs, workload clients and
synthetic test users. It needs only a JDK, so `infra/local/bootstrap.sh` runs it before anything is built:

```
java infra/keycloak/renderer/com/rollingstone/keycloak/RealmRenderer.java \
  --template infra/keycloak/realm-template.json --tenant tenant-a \
  --out infra/keycloak/.generated/rollingstone-tenant-a.json \
  --credentials-out infra/keycloak/.generated/tenant-a-users.env \
  --web-redirect http://localhost:4200/callback --web-origin http://localhost:4200 \
  --rf-redirect http://localhost:4201/callback \
  --workload-client rollingstone-wave-planning-service-client=PATH/TO/key.pem=KEY_ID=inventory.reserve,inventory.read
```

Rendered realms and credentials go to the git-ignored `.generated/` directory. Per-tenant workload clients are created
only from this template (DEV-12): change the template through a pull request, never the admin console.

**Workload keys (D7, DEV-12).**
- **Real services:** each has one key pair, and their workload clients are defined in the template itself. These are
  `rollingstone-tenant-service-client` and `rollingstone-access-service-client`.
  - Each client references `${JWKS_URL_<CONTEXT>}`, the service's `/actuator/jwks` on its private management port.
    A realm therefore holds no key material, and a key rotation changes no realm.
  - Render them with `--service-jwks-url tenant=http://localhost:8093/actuator/jwks` (and `access=...:8095...`).
- **Stand-ins** for services that do not exist yet (`--workload-client`) still carry an inline public key. Private keys
  stay in git-ignored local files.

**Who may administer what (DEV-12 "Prevent").**
- **`rollingstone-tenant-provisioner`** (`master` realm):
  - It holds the realm role `create-realm` and nothing else.
  - Keycloak makes it administrator of each realm it creates, and of no other.
  - It has full scope, so its rights are exactly its role mappings. Its tokens carry no role claims, so they stay
    small as tenants are added.
- **`rollingstone-access-service-client`** (each tenant realm):
  - It holds `realm-management` `view-users` and `manage-users`, scoped to exactly those two roles.
  - Keycloak refuses it client management and any self-grant.
- **Nobody else in a tenant realm** holds `manage-clients`, `manage-realm` or `realm-admin`, including tenant
  administrators.
- **Keycloak 26.8 admin API tokens** must also carry the `kc-admin-api` scope and the Admin API audience. The template
  defines that scope for the access service only; the provisioner uses the `master` realm's own.

| Setting (plan §3.2–3.4) | Where it is enforced | Tested by |
|---|---|---|
| Access token 5 min; SSO idle 15 min, max 8 h | realm token settings | `KeycloakRealmIT` |
| Refresh tokens revoked on use, no reuse | `revokeRefreshToken`, `refreshTokenMaxReuse: 0` | `refreshTokensAreRotatedAndCannotBeReused` |
| No offline tokens | empty default role; no `offline_access` client scope | `offlineTokensAreNotIssued` |
| No registration, implicit flow or password grant | realm and client flags | `selfRegistrationIsDisabled`, `passwordGrantAndImplicitFlowAreDisabled` |
| Brute force: 3 failures, 15-min lockout | realm brute-force settings | `threeFailedLoginsLockTheAccountTemporarily` |
| PBKDF2-SHA512, minimum length 14 | `passwordPolicy` | `passwordsArePbkdf2Sha512AndShortPasswordsAreRefused` |
| RS256 on RSA 3072; no RSA encryption keys (no `RSA1_5`) | explicit key providers | `signingKeysAreRsa3072AndThereIsNoRsaEncryptionKey` |
| WebAuthn for privileged roles | `rollingstone-browser` flow, `rollingstone-privileged` marker role | `privilegedRolesMustCompleteWebAuthn` |
| PKCE S256 on every public client | client attribute + `pkce-enforcer` client policy | `authorizationRequestsWithoutPkceAreRefused` |
| No client secrets | `client-jwt` only + `secure-client-authenticator` client policy | `clientSecretsAreNeverAccepted` |
| DPoP-bound RF tokens | `dpop.bound.access.tokens` | `rfTokensAreDpopBound` |
| `tenant`, `actor_type`, audience claims | client scopes and mappers | `workloadClientGetsAFiveMinuteServiceTokenWithPrivateKeyJwt`, `humanLoginUsesPkceAndCarriesRolesTenantAndAudience`, `aiWorkloadClientsAreMarkedAsAi` |
| Chatbot client disabled (DEV-11) | `enabled: false` | `theChatbotClientIsDisabled` |
| Minimal PII in tokens | `profile` scope maps only `preferred_username` | `humanLoginUsesPkceAndCarriesRolesTenantAndAudience` |
| Service workload clients by JWKS URL (D7) | `jwks.url` → `/actuator/jwks` | `serviceWorkloadClientsAuthenticateThroughTheirServiceJwksUrl` |
| Access service: users only, never clients | `clientRoles` + `clientScopeMappings` on `realm-management` | `theAccessServiceAdministersUsersButCannotManageClients`, `noIdentityInATenantRealmCanManageClients` |
| Master-data roles; audiences of the 3a services | `roles`, `rollingstone-<service>-audience` on `rollingstone-web` | `peopleGetTheNewServiceAudiencesAndTheMasterDataRolesExist` |
| Platform realm: WebAuthn operators, no `tenant` claim | `platform-realm-template.json` | `PlatformRealmIT` |
| Provisioner: `create-realm` only; admin of its own realms only | `master-provisioner-client.json`; `setup.sh platform` | `ProvisionerIT` |

**POC (ADR-0001):** Keycloak runs in non-FIPS mode, with `sslRequired: external` so the local stack works over HTTP on
localhost. Realms keep strict-mode-compatible settings.

**Other Keycloak releases.** Tests use the pinned 26.8.2. A one-off run against another release (for example the
maintainer's shared 26.2.5, plan D6) uses `-Drollingstone.test.keycloak-image=quay.io/keycloak/keycloak:26.2.5
-Drollingstone.test.realm-rsa-key-size=4096`.
- **Result on 2026-12-10:** 25 of 26 tests pass.
- **The exception:** `rfTokensAreDpopBound`, because 26.2.5 does not enable DPoP by default (it needs
  `--features=dpop`). RF devices arrive in Phase 7.
- **Diagnostics:** `-Drollingstone.test.keycloak-log=true` writes the container log to `target/keycloak-container.log`.

**Production:**
- A separate federal Keycloak in FIPS strict mode on Java 21 with BC-FIPS (G21).
- `sslRequired: all`.
- Realms provisioned by `rollingstone-tenant-service` through the Admin API from this template (WMS §14).
- The admin console and Admin API on the private admin plane only (DEV-10).
- Service keys in KMS under workload identity. Each service's `/actuator/jwks` is reachable only inside the boundary,
  and publishes the next key before a rotation (DEV-04, DEV-12).
- Agency users federated with PIV/CAC in their agency realm.
- The 35-day inactive-account job is still open (C13).
