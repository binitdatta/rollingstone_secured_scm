# Rollingstone Keycloak realm template

*Implements: docs/plan/PHASE-2-FOUNDATION.md §3; DEV-03, DEV-04, DEV-05, DEV-06, DEV-10, DEV-12; FEDRAMP §4, §7; WMS §15, §16; ADR-0001*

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

Rendered realms and credentials go to the git-ignored `.generated/` directory. Workload clients carry only the public
key (`private_key_jwt`, DEV-04); private keys stay in git-ignored local files. Per-tenant workload clients are created
only from this template (DEV-12): change the template through a pull request, never the admin console.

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

**POC (ADR-0001):** Keycloak runs in non-FIPS mode, with `sslRequired: external` so the local stack works over HTTP on
localhost. Realms keep strict-mode-compatible settings.

**Production:**
- A separate federal Keycloak in FIPS strict mode on Java 21 with BC-FIPS (G21).
- `sslRequired: all`.
- Realms provisioned by `rollingstone-tenant-service` through the Admin API from this template (WMS §14).
- The admin console and Admin API on the private admin plane only (DEV-10).
- Agency users federated with PIV/CAC in their agency realm.
- The 35-day inactive-account job is still open (C13).
