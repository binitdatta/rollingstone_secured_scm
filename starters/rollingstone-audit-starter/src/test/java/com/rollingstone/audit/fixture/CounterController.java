package com.rollingstone.audit.fixture;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.rollingstone.tenant.TenantContext;

/** Fixture endpoint. */
@RestController
public class CounterController {

    private final CounterService counters;
    private final org.springframework.transaction.support.TransactionTemplate outer;

    public CounterController(CounterService counters,
            org.springframework.transaction.PlatformTransactionManager transactionManager) {
        this.counters = counters;
        this.outer = new org.springframework.transaction.support.TransactionTemplate(transactionManager);
    }

    @PostMapping("/v1/fixture/counters/{name}")
    @PreAuthorize("hasAuthority('SCOPE_inventory.receive')")
    public String increment(@PathVariable String name, @RequestParam(defaultValue = "false") boolean fail,
            @RequestParam(defaultValue = "false") boolean nested) {
        if (nested) {
            // The @Audited call joins a caller's transaction, as in a service's idempotency wrapper.
            outer.executeWithoutResult(status -> counters.increment(TenantContext.require(), name, fail));
        }
        else {
            counters.increment(TenantContext.require(), name, fail);
        }
        return "ok";
    }
}
