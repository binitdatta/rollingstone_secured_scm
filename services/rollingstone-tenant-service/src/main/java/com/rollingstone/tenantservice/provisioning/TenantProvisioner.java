package com.rollingstone.tenantservice.provisioning;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.text.ParseException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.JWTParser;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import com.rollingstone.audit.AuditEvent;
import com.rollingstone.audit.AuditEvent.AuditOutcome;
import com.rollingstone.audit.AuditEvent.AuthorizationDecision;
import com.rollingstone.audit.AuditEventFactory;
import com.rollingstone.audit.AuditRecorder;
import com.rollingstone.messaging.outbox.DomainEvents;
import com.rollingstone.messaging.outbox.OutboxRelay;
import com.rollingstone.messaging.tenant.TenantStreamRegistry;
import com.rollingstone.security.fips.FipsDigests;
import com.rollingstone.security.token.TrustedIssuer;
import com.rollingstone.security.token.TrustedIssuerRegistry;
import com.rollingstone.tenant.TenantKey;
import com.rollingstone.tenantservice.TenantServiceProperties;
import com.rollingstone.tenantservice.access.AccessServiceClient;
import com.rollingstone.tenantservice.domain.ProvisioningRun;
import com.rollingstone.tenantservice.domain.ProvisioningStep;
import com.rollingstone.tenantservice.domain.Tenant;
import com.rollingstone.tenantservice.domain.TenantProblems;
import com.rollingstone.tenantservice.domain.TenantStatus;
import com.rollingstone.tenantservice.keycloak.KeycloakAdminClient;
import com.rollingstone.tenantservice.keycloak.RealmTemplate;
import com.rollingstone.tenantservice.keycloak.WorkloadTokens;
import com.rollingstone.tenantservice.persistence.ProvisioningStore;
import com.rollingstone.tenantservice.persistence.TenantStore;

/**
 * Provisions a tenant as a persisted, resumable step machine (decision D4; moves to Temporal in Phase 6).
 *
 * <ul>
 * <li><b>Repeatable.</b> The same request for a tenant that is already active changes nothing. A request for a tenant
 * whose attempt stopped part-way resumes it at the first step not done; every step recognises its own earlier work.
 * One request at a time holds an attempt (a lease).</li>
 * <li><b>Compensation.</b> A failure before {@link ProvisioningStep#ACTIVATE} took effect removes the realm, if this
 * tenant's provisioning created it (the realm is marked with its attempt), and marks the tenant FAILED; the next request
 * starts a new attempt. A realm this provisioning did not create is never touched. A failure after activation leaves
 * the tenant active and the attempt resumable.</li>
 * <li><b>Trust.</b> Activation publishes {@code TenantActivated} through the outbox; the step is done when this
 * service's own allowlist, read from the tenant stream, trusts the new issuer (Phase 3a §2.2).</li>
 * <li><b>Audit.</b> Each step's outcome is audited with the operator as subject and {@code tenant/<key>} as resource
 * (platform callers have no tenant, DEV-12 point 2). The temporary password is never stored, logged or audited.</li>
 * </ul>
 *
 * <p>Implements: docs/plan/PHASE-3A-SAAS-FOUNDATION.md §3.1, §6 AC1, AC2; WMS §14 "Provisioning", §17, §19;
 * FEDRAMP §3, §4 "Administration", §10; DEV-03, DEV-12.
 */
@Service
public class TenantProvisioner {

    static final List<String> ADMINISTRATOR_ACTIONS = List.of("UPDATE_PASSWORD", "webauthn-register");
    static final String ADMINISTRATOR_ROLE = "tenant-administrator";
    static final int MINIMUM_REALM_KEY_BITS = 3072;

    private static final Logger log = LoggerFactory.getLogger(TenantProvisioner.class);

    /** What a provisioning request did. */
    public enum Outcome {
        /** Every step is done; the tenant is active. */
        COMPLETED,
        /** Nothing to do: the same request had already completed. */
        ALREADY_PROVISIONED,
        /** The tenant is active, but a later step failed; repeating the request resumes it. */
        RESUMABLE,
        /** The tenant had completed; steps added to provisioning since then have now run (an upgrade). */
        UPDATED
    }

    /** @param administrator set only by the request that set the temporary password */
    public record Result(Outcome outcome, Tenant tenant, ProvisioningRun run, AdministratorCredential administrator) {
    }

    private final TenantStore tenants;
    private final ProvisioningStore runs;
    private final KeycloakAdminClient keycloak;
    private final WorkloadTokens tokens;
    private final RealmTemplate realms;
    private final DomainEvents events;
    private final OutboxRelay relay;
    private final TrustedIssuerRegistry registry;
    private final AuditRecorder audit;
    private final AuditEventFactory auditEvents;
    private final TransactionTemplate transaction;
    private final JsonMapper json;
    private final Clock clock;
    private final TenantServiceProperties properties;
    private final AccessServiceClient access;

    static final String BOOTSTRAP_SCOPE = "access.bootstrap";

    public TenantProvisioner(TenantStore tenants, ProvisioningStore runs, KeycloakAdminClient keycloak,
            WorkloadTokens tokens, RealmTemplate realms, DomainEvents events, OutboxRelay relay,
            TrustedIssuerRegistry registry, AuditRecorder audit, AuditEventFactory auditEvents,
            PlatformTransactionManager transactions, JsonMapper json, Clock clock, TenantServiceProperties properties,
            AccessServiceClient access) {
        this.access = access;
        this.tenants = tenants;
        this.runs = runs;
        this.keycloak = keycloak;
        this.tokens = tokens;
        this.realms = realms;
        this.events = events;
        this.relay = relay;
        this.registry = registry;
        this.audit = audit;
        this.auditEvents = auditEvents;
        this.transaction = new TransactionTemplate(transactions);
        this.json = json;
        this.clock = clock;
        this.properties = properties;
    }

    public Result provision(TenantKey tenant, String displayName, String tier, String idempotencyKey, String requestedBy) {
        if (!TrustedIssuer.isValidTenantKey(tenant.value())) {
            throw TenantProblems.invalidKey();
        }
        String requestHash = HexFormat.of().formatHex(FipsDigests.sha256(
                (displayName + "\n" + tier).getBytes(StandardCharsets.UTF_8)));
        ProvisioningRun run;
        try {
            run = transaction.execute(status -> reserveOrResume(tenant, displayName, tier, requestHash, idempotencyKey,
                    requestedBy));
        }
        catch (DuplicateKeyException concurrent) {
            throw TenantProblems.inProgress();
        }
        boolean upgrade = false;
        if (run.status() == ProvisioningRun.Status.COMPLETED) {
            if (Arrays.stream(ProvisioningStep.values()).allMatch(run::isDone)) {
                return new Result(Outcome.ALREADY_PROVISIONED, tenants.find(tenant).orElseThrow(), run, null);
            }
            // Completed before a step was added (e.g. ADMINISTRATOR_SCOPE): run the new steps only.
            if (!runs.reopen(tenant, run.runId(), clock.instant())) {
                throw TenantProblems.inProgress();
            }
            upgrade = true;
        }
        String owner = UUID.randomUUID().toString();
        Instant now = clock.instant();
        if (!runs.claim(tenant, run.runId(), owner, now, now.plus(properties.getLease()))) {
            throw TenantProblems.inProgress();
        }
        try {
            Result result = execute(tenant, run);
            return upgrade && result.outcome() == Outcome.COMPLETED
                    ? new Result(Outcome.UPDATED, result.tenant(), result.run(), null) : result;
        }
        finally {
            runs.release(tenant, run.runId(), owner);
        }
    }

    private ProvisioningRun reserveOrResume(TenantKey tenant, String displayName, String tier, String requestHash,
            String idempotencyKey, String requestedBy) {
        Instant now = clock.instant();
        Optional<Tenant> existing = tenants.find(tenant);
        if (existing.isEmpty()) {
            tenants.insert(tenant, displayName, tier, properties.getCell(), RealmTemplate.realmName(tenant),
                    TrustedIssuer.tenantIssuer(keycloak.keycloakUrl(), tenant.value()), requestHash, now);
            audit.recordInCurrentTransaction(auditEvent(tenant, "tenant.provision.start", AuditOutcome.SUCCESS, null));
            return runs.start(tenant, 1, idempotencyKey, requestedBy, now);
        }
        Tenant current = existing.get();
        if (!current.requestHash().equals(requestHash)) {
            throw TenantProblems.differentRequest();
        }
        ProvisioningRun latest = runs.latest(tenant).orElseThrow();
        return switch (current.status()) {
            case ACTIVE, PROVISIONING -> latest;
            case SUSPENDED -> throw TenantProblems.suspended();
            case FAILED -> {
                if (!tenants.transition(tenant, current.version(), TenantStatus.FAILED, TenantStatus.PROVISIONING, now)) {
                    throw TenantProblems.inProgress();
                }
                audit.recordInCurrentTransaction(auditEvent(tenant, "tenant.provision.start", AuditOutcome.SUCCESS,
                        "attempt " + (latest.attempt() + 1)));
                yield runs.start(tenant, latest.attempt() + 1, idempotencyKey, requestedBy, now);
            }
        };
    }

    private Result execute(TenantKey tenant, ProvisioningRun run) {
        AdministratorCredential[] issued = new AdministratorCredential[1];
        for (ProvisioningStep step : ProvisioningStep.values()) {
            if (run.isDone(step)) {
                continue;
            }
            Instant started = clock.instant();
            String detail;
            try {
                detail = perform(step, tenant, run, issued);
            }
            catch (RuntimeException failure) {
                return failed(tenant, run, step, started, failure, issued[0]);
            }
            transaction.executeWithoutResult(status -> {
                runs.recordStep(tenant, run.runId(), step, true, detail, started, clock.instant());
                audit.recordInCurrentTransaction(auditEvent(tenant, "tenant.provision." + action(step), AuditOutcome.SUCCESS,
                        null));
            });
        }
        transaction.executeWithoutResult(status -> {
            runs.complete(tenant, run.runId(), clock.instant());
            audit.recordInCurrentTransaction(auditEvent(tenant, "tenant.provision", AuditOutcome.SUCCESS, null));
        });
        return new Result(Outcome.COMPLETED, tenants.find(tenant).orElseThrow(), runs.latest(tenant).orElseThrow(),
                issued[0]);
    }

    private Result failed(TenantKey tenant, ProvisioningRun run, ProvisioningStep step, Instant started,
            RuntimeException failure, AdministratorCredential issued) {
        String error = describe(failure);
        log.warn("Provisioning of tenant {} failed at {}: {}", tenant.value(), step, error);
        runs.recordStep(tenant, run.runId(), step, false, error, started, clock.instant());
        recordAudit(tenant, "tenant.provision." + action(step), AuditOutcome.FAILURE, error);
        Tenant current = tenants.find(tenant).orElseThrow();
        if (current.status() == TenantStatus.ACTIVE) {
            // Trusted already: never undone by compensation. The attempt stays resumable.
            runs.recordError(tenant, run.runId(), step + ": " + error, clock.instant());
            return new Result(Outcome.RESUMABLE, current, runs.latest(tenant).orElseThrow(), issued);
        }
        Boolean removed = compensate(tenant, run);
        transaction.executeWithoutResult(status -> {
            runs.fail(tenant, run.runId(), step + ": " + error, removed, clock.instant());
            tenants.transition(tenant, current.version(), TenantStatus.PROVISIONING, TenantStatus.FAILED, clock.instant());
            audit.recordInCurrentTransaction(auditEvent(tenant, "tenant.provision", AuditOutcome.FAILURE,
                    step + " failed; realm " + (removed == null ? "not created" : removed ? "removed" : "not removed yet")));
        });
        throw TenantProblems.provisioningFailed(runs.latest(tenant).orElseThrow(), step);
    }

    /**
     * Removes the realm if this tenant's provisioning created it. @return {@code null} if there was no such realm,
     * otherwise whether it was removed
     */
    private Boolean compensate(TenantKey tenant, ProvisioningRun run) {
        String realm = RealmTemplate.realmName(tenant);
        try {
            Optional<JsonNode> existing = keycloak.realm(realm);
            String creator = existing.map(RealmTemplate::provisioningRun).orElse(null);
            if (creator == null || !runs.isAttemptOf(tenant, creator)) {
                return null;
            }
            keycloak.deleteRealm(realm);
            recordAudit(tenant, "tenant.provision.remove-realm", AuditOutcome.SUCCESS, null);
            return true;
        }
        catch (RuntimeException ex) {
            log.warn("Could not remove realm {} after a failed provisioning ({}); the next attempt removes it",
                    realm, describe(ex));
            recordAudit(tenant, "tenant.provision.remove-realm", AuditOutcome.FAILURE, describe(ex));
            return false;
        }
    }

    private String perform(ProvisioningStep step, TenantKey tenant, ProvisioningRun run, AdministratorCredential[] issued) {
        Tenant current = tenants.find(tenant).orElseThrow();
        return switch (step) {
            case RESERVE_KEY -> reserveKey(tenant, run);
            case CREATE_REALM -> createRealm(tenant, run);
            case VERIFY_REALM -> verifyRealm(current);
            case CREATE_ADMINISTRATOR -> {
                issued[0] = createAdministrator(current);
                yield "administrator " + issued[0].username() + " created with a one-time temporary password; a new "
                        + "password and a passkey are required at first sign-in";
            }
            case ACTIVATE -> activate(current, run);
            case WORKLOAD_ACCESS -> workloadAccess(current);
            case ADMINISTRATOR_SCOPE -> administratorScope(current, tenant);
            case RESTRICT_DEFAULT_ROLE -> restrictDefaultRole(current);
        };
    }

    private String reserveKey(TenantKey tenant, ProvisioningRun run) {
        String realm = RealmTemplate.realmName(tenant);
        Optional<JsonNode> existing = keycloak.realm(realm);
        if (existing.isEmpty()) {
            return "tenant key reserved; realm name " + realm + " is free";
        }
        String creator = RealmTemplate.provisioningRun(existing.get());
        if (creator == null || !runs.isAttemptOf(tenant, creator)) {
            throw new ProvisioningFailure("A realm named " + realm + " exists and was not created by this tenant's "
                    + "provisioning; it is left untouched");
        }
        if (creator.equals(run.runId())) {
            return "tenant key reserved; realm " + realm + " was created by this attempt";
        }
        keycloak.deleteRealm(realm);
        return "tenant key reserved; removed the realm left by an earlier attempt";
    }

    private String createRealm(TenantKey tenant, ProvisioningRun run) {
        String realm = RealmTemplate.realmName(tenant);
        KeycloakAdminClient.Created created = keycloak.createRealm(realms.render(tenant, run.runId()));
        if (created == KeycloakAdminClient.Created.ALREADY_EXISTS) {
            String creator = keycloak.realm(realm).map(RealmTemplate::provisioningRun).orElse(null);
            if (!run.runId().equals(creator)) {
                throw new ProvisioningFailure("Realm " + realm + " appeared while provisioning; it is left untouched");
            }
            return "realm " + realm + " had already been created by this attempt";
        }
        return "realm " + realm + " created from template version " + realms.templateVersion();
    }

    private String verifyRealm(Tenant tenant) {
        JsonNode discovery = keycloak.publicDocument(tenant.issuer() + "/.well-known/openid-configuration");
        if (!tenant.issuer().equals(discovery.path("issuer").asString(""))) {
            throw new ProvisioningFailure("The realm's discovery document names another issuer");
        }
        String jwksUri = discovery.path("jwks_uri").asString("");
        if (!jwksUri.startsWith(tenant.issuer() + "/")) {
            throw new ProvisioningFailure("The realm's key set is not under its issuer");
        }
        int smallest = Integer.MAX_VALUE;
        int signingKeys = 0;
        for (JsonNode key : keycloak.publicDocument(jwksUri).path("keys")) {
            if ("RSA".equals(key.path("kty").asString("")) && "sig".equals(key.path("use").asString("sig"))) {
                signingKeys++;
                smallest = Math.min(smallest, new BigInteger(1, Base64.getUrlDecoder().decode(key.path("n").asString("")))
                        .bitLength());
            }
        }
        if (signingKeys == 0) {
            throw new ProvisioningFailure("The realm publishes no RSA signing key");
        }
        if (smallest < MINIMUM_REALM_KEY_BITS) {
            throw new ProvisioningFailure("The realm signs with RSA " + smallest + "; at least "
                    + MINIMUM_REALM_KEY_BITS + " is required (FEDRAMP §7)");
        }
        return "issuer and signing keys verified (RSA " + smallest + ")";
    }

    private AdministratorCredential createAdministrator(Tenant tenant) {
        String realm = tenant.realm();
        String username = properties.getAdministratorUsername();
        String userId = keycloak.userId(realm, username).orElseGet(() -> {
            ObjectNode user = json.createObjectNode()
                    .put("username", username)
                    .put("enabled", true)
                    .put("email", username + "@" + tenant.tenantKey() + ".rollingstone.test")
                    .put("emailVerified", true)
                    .put("firstName", "Tenant")
                    .put("lastName", "Administrator");
            return keycloak.createUser(realm, user);
        });
        String password = AdministratorCredential.generatePassword();
        keycloak.resetPassword(realm, userId, password, true);
        keycloak.setRequiredActions(realm, userId, ADMINISTRATOR_ACTIONS);
        keycloak.grantRealmRole(realm, userId, ADMINISTRATOR_ROLE);
        return new AdministratorCredential(username, password);
    }

    private String activate(Tenant tenant, ProvisioningRun run) {
        TenantKey key = TenantKey.of(tenant.tenantKey());
        if (tenant.status() == TenantStatus.PROVISIONING) {
            transaction.executeWithoutResult(status -> {
                if (!tenants.transition(key, tenant.version(), TenantStatus.PROVISIONING, TenantStatus.ACTIVE,
                        clock.instant())) {
                    throw new ProvisioningFailure("The tenant changed while it was being activated");
                }
                events.append(key, TenantStreamRegistry.TENANT_ACTIVATED, null, TenantStreamRegistry.AGGREGATE_TYPE,
                        tenant.tenantKey(), tenant.version() + 1, run.runId(), payload(tenant, TenantStatus.ACTIVE));
            });
        }
        Instant published = clock.instant();
        relay.relayTenant(key);
        if (!awaitTrusted(tenant.issuer(), properties.getActivationTimeout())) {
            throw new ProvisioningFailure("TenantActivated is published, but this service does not trust the issuer "
                    + "yet; retry to finish");
        }
        return "TenantActivated published; this service trusts the issuer after "
                + Duration.between(published, clock.instant()).toMillis() + " ms";
    }

    private String workloadAccess(Tenant tenant) {
        String clientId = properties.getWorkloadClientId();
        String token = tokens.clientCredentials(tenant.issuer() + "/protocol/openid-connect/token", clientId)
                .getTokenValue();
        try {
            // Read only: the token came straight from the realm over this service's own connection.
            JWTClaimsSet claims = JWTParser.parse(token).getJWTClaimsSet();
            if (!tenant.issuer().equals(claims.getIssuer()) || !tenant.tenantKey().equals(claims.getStringClaim("tenant"))) {
                throw new ProvisioningFailure("The workload token does not name this tenant's realm and tenant");
            }
        }
        catch (ParseException ex) {
            throw new ProvisioningFailure("The realm issued a malformed workload token");
        }
        return "workload token issued to " + clientId + " (private_key_jwt through this service's JWKS URL)";
    }

    /**
     * The first administrator gets scope ALL through the access service, once (ADR-0006 §4). A realm created from an
     * older template first gets the template's access.bootstrap client scope for this service's workload client:
     * automation from the template, never by hand (DEV-12).
     */
    private String administratorScope(Tenant tenant, TenantKey key) {
        String realm = tenant.realm();
        String clientId = properties.getWorkloadClientId();
        String detail = "";
        String clientUuid = keycloak.clientUuid(realm, clientId)
                .orElseThrow(() -> new ProvisioningFailure("Realm " + realm + " has no " + clientId));
        if (!keycloak.defaultClientScopes(realm, clientUuid).contains(BOOTSTRAP_SCOPE)) {
            String scopeId = keycloak.ensureClientScope(realm, realms.clientScope(key, BOOTSTRAP_SCOPE));
            keycloak.addDefaultClientScope(realm, clientUuid, scopeId);
            detail = "client scope " + BOOTSTRAP_SCOPE + " added from template version " + realms.templateVersion() + "; ";
        }
        String userId = keycloak.userId(realm, properties.getAdministratorUsername()).orElseThrow(
                () -> new ProvisioningFailure("The first administrator is missing from " + realm));
        String token = tokens.clientCredentials(tenant.issuer() + "/protocol/openid-connect/token", clientId)
                .getTokenValue();
        String result = access.bootstrapAdministrator(token, userId);
        return detail + "first administrator's scope ALL: " + result + " by rollingstone-access-service";
    }

    /**
     * Empties the realm's default role, as the template means it (DEV-05: no offline tokens; least privilege): Keycloak
     * fills it when a realm is created through the Admin API. Idempotent: an empty default role is left as it is.
     */
    private String restrictDefaultRole(Tenant tenant) {
        String realm = tenant.realm();
        String role = "default-roles-" + realm;
        List<JsonNode> composites = keycloak.roleComposites(realm, role);
        if (composites.isEmpty()) {
            return "default role " + role + " grants nothing";
        }
        keycloak.removeRoleComposites(realm, role, composites);
        return "removed " + composites.stream().map(composite -> composite.path("name").asString()).sorted()
                .collect(java.util.stream.Collectors.joining(", ")) + " from the default role " + role
                + "; it grants nothing (DEV-05)";
    }

    /** The full-state event payload (WMS §17 revision R6). */
    static Map<String, Object> payload(Tenant tenant, TenantStatus status) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("tenantKey", tenant.tenantKey());
        payload.put("displayName", tenant.displayName());
        payload.put("status", status.name());
        payload.put("tier", tenant.tier());
        payload.put("cell", tenant.cell());
        payload.put("realm", tenant.realm());
        payload.put("issuer", tenant.issuer());
        return payload;
    }

    private boolean awaitTrusted(String issuer, Duration timeout) {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (registry.findByIssuer(issuer).isEmpty()) {
            if (System.nanoTime() > deadline) {
                return false;
            }
            try {
                Thread.sleep(25);
            }
            catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return true;
    }

    /** Outside a business transaction; a failed write raises the audit starter's alert and never stops compensation. */
    private void recordAudit(TenantKey tenant, String action, AuditOutcome outcome, String reason) {
        audit.recordIndependently(auditEvent(tenant, action, outcome, reason));
    }

    private AuditEvent auditEvent(TenantKey tenant, String action, AuditOutcome outcome, String reason) {
        return auditEvents.forCurrentCaller(AuditEvent.DOMAIN_ACTION, action, "tenant/" + tenant.value(),
                AuthorizationDecision.ALLOW, outcome, reason);
    }

    private static String action(ProvisioningStep step) {
        return step.name().toLowerCase(java.util.Locale.ROOT).replace('_', '-');
    }

    /** A sanitized description: never a response body, token or password. */
    static String describe(RuntimeException failure) {
        if (failure instanceof ProvisioningFailure || failure instanceof com.rollingstone.tenantservice.keycloak.KeycloakException) {
            return failure.getMessage();
        }
        return failure.getClass().getSimpleName();
    }
}
