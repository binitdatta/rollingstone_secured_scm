package com.rollingstone.test.crosstenant;

import java.util.List;
import java.util.Set;
import java.util.function.Supplier;

import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;

import com.rollingstone.security.token.ActorType;
import com.rollingstone.security.token.RollingstoneAuthenticationToken;
import com.rollingstone.security.token.RollingstonePrincipal;

/**
 * Runs repository-level test code as an authenticated principal of one tenant, so the Hibernate tenant filter and the
 * tenant guard behave exactly as on a request. Test-only: it lives in the test kit, which services use in test scope.
 *
 * <p>Implements: DEV-02 control 5 (repository-level cross-tenant tests); docs/plan/PHASE-2-FOUNDATION.md §2.3.
 */
public final class AsTenant {

    private AsTenant() {
    }

    public static <T> T call(String tenant, Supplier<T> work) {
        SecurityContext previous = SecurityContextHolder.getContext();
        SecurityContext context = SecurityContextHolder.createEmptyContext();
        Jwt jwt = Jwt.withTokenValue("test-only").header("alg", "RS256").subject("test-" + tenant)
                .claim("tenant", tenant).build();
        context.setAuthentication(new RollingstoneAuthenticationToken(jwt, new RollingstonePrincipal("test-" + tenant,
                tenant, "rollingstone-test-client", ActorType.SERVICE, Set.of(), Set.of(), "jwt-bearer", null), List.of()));
        SecurityContextHolder.setContext(context);
        try {
            return work.get();
        }
        finally {
            SecurityContextHolder.setContext(previous);
        }
    }

    public static void run(String tenant, Runnable work) {
        call(tenant, () -> {
            work.run();
            return null;
        });
    }
}
