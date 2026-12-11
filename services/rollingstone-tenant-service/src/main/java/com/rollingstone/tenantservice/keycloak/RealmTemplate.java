package com.rollingstone.tenantservice.keycloak;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import org.springframework.stereotype.Component;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import com.rollingstone.keycloak.RealmRenderer;
import com.rollingstone.tenant.TenantKey;
import com.rollingstone.tenantservice.TenantServiceProperties;

/**
 * Renders a tenant realm from {@code infra/keycloak/realm-template.json}, packaged into this service at build time so
 * only the reviewed template is ever used (DEV-12: workload clients come only from the template, changed through a
 * merge request). The realm is marked with the provisioning attempt that created it, so a retry or a compensation
 * removes only a realm this provisioning created.
 *
 * <p>Implements: docs/plan/PHASE-3A-SAAS-FOUNDATION.md §2.4, §3.1; DEV-03, DEV-12; WMS §14 "Provisioning".
 */
@Component
public class RealmTemplate {

    /** The realm attribute naming the provisioning attempt that created the realm. */
    public static final String PROVISIONING_RUN = "rollingstone.provisioning-run";
    public static final String TEMPLATE_VERSION = "rollingstone.template.version";
    static final String RESOURCE = "/rollingstone/keycloak/realm-template.json";

    private static final java.util.regex.Pattern VERSION = java.util.regex.Pattern.compile(
            "\"" + java.util.regex.Pattern.quote(TEMPLATE_VERSION) + "\"\\s*:\\s*\"([^\"]+)\"");

    private final String template;
    private final String templateVersion;
    private final JsonMapper json;
    private final TenantServiceProperties.Realm settings;

    public RealmTemplate(JsonMapper json, TenantServiceProperties properties) {
        this.json = json;
        this.settings = properties.getRealm();
        try (InputStream in = RealmTemplate.class.getResourceAsStream(RESOURCE)) {
            if (in == null) {
                throw new IllegalStateException("The realm template is not packaged at " + RESOURCE);
            }
            this.template = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        catch (IOException ex) {
            throw new IllegalStateException(ex);
        }
        RealmRenderer.withRealmKeySize(template, settings.getRsaKeySize()); // fail at startup on an unsupported size
        java.util.regex.Matcher version = VERSION.matcher(template); // the raw template has placeholders: not JSON yet
        this.templateVersion = version.find() ? version.group(1) : "unknown";
    }

    /** One client scope of the rendered template, by name: for bringing an older realm up to this template. */
    public JsonNode clientScope(TenantKey tenant, String name) {
        for (JsonNode scope : json.readTree(render(tenant, "template")).path("clientScopes")) {
            if (name.equals(scope.path("name").asString())) {
                return scope;
            }
        }
        throw new IllegalStateException("The realm template has no client scope " + name);
    }

    /** The realm JSON for {@code tenant}, marked with {@code runId}. */
    public String render(TenantKey tenant, String runId) {
        RealmRenderer.Rendered rendered = RealmRenderer.render(template, tenant.value(), settings.getWebRedirectUris(),
                settings.getWebOrigins(), settings.getRfRedirectUris(), settings.getServiceJwksUrls(), List.of(), List.of());
        ObjectNode realm = (ObjectNode) json.readTree(RealmRenderer.withRealmKeySize(rendered.realmJson(),
                settings.getRsaKeySize()));
        JsonNode attributes = realm.get("attributes");
        ObjectNode marked = attributes instanceof ObjectNode existing ? existing : realm.putObject("attributes");
        marked.put(PROVISIONING_RUN, runId);
        return json.writeValueAsString(realm);
    }

    public static String realmName(TenantKey tenant) {
        return "rollingstone-" + tenant.value();
    }

    /** The attempt that created a realm, if the provisioner can see it. */
    public static String provisioningRun(JsonNode realm) {
        JsonNode value = realm.path("attributes").get(PROVISIONING_RUN);
        return value != null && value.isString() ? value.asString() : null;
    }

    public String templateVersion() {
        return templateVersion;
    }
}
