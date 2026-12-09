package com.rollingstone.security.testapp;

import java.util.Map;

import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import com.rollingstone.security.token.RollingstonePrincipal;

/** Minimal application used by the security starter's integration tests. */
@SpringBootApplication
public class SecurityTestApplication {

    public static void main(String[] args) {
        org.springframework.boot.SpringApplication.run(SecurityTestApplication.class, args);
    }

    @RestController
    static class WhoAmIController {

        @GetMapping("/v1/test/whoami")
        @PreAuthorize("hasAuthority('SCOPE_inventory.read')")
        Map<String, Object> whoami(@AuthenticationPrincipal RollingstonePrincipal principal) {
            return Map.of("tenant", principal.tenantKey(), "subject", principal.subject(),
                    "actorType", principal.actorType().claimValue(), "authMethod", principal.authMethod());
        }

        @GetMapping("/v1/test/boom")
        @PreAuthorize("hasAuthority('SCOPE_inventory.read')")
        Map<String, Object> boom() {
            throw new IllegalStateException("internal detail: jdbc:mysql://db-internal:3306 must never leak");
        }
    }
}
