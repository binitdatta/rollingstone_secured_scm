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

    public CounterController(CounterService counters) {
        this.counters = counters;
    }

    @PostMapping("/v1/fixture/counters/{name}")
    @PreAuthorize("hasAuthority('SCOPE_inventory.receive')")
    public String increment(@PathVariable String name, @RequestParam(defaultValue = "false") boolean fail) {
        counters.increment(TenantContext.require(), name, fail);
        return "ok";
    }
}
