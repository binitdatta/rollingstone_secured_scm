package com.rollingstone.test.fixtureapp;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import com.rollingstone.tenant.TenantGuard;
import com.rollingstone.tenant.TenantResourceNotFoundException;

/** Fixture endpoint. */
@RestController
public class WidgetController {

    private final WidgetRepository widgets;
    private final TenantGuard tenantGuard;

    public WidgetController(WidgetRepository widgets, TenantGuard tenantGuard) {
        this.widgets = widgets;
        this.tenantGuard = tenantGuard;
    }

    @GetMapping("/v1/widgets/{id}")
    @PreAuthorize("isAuthenticated()")
    public String name(@PathVariable String id) {
        return widgets.findById(id).map(tenantGuard::check).orElseThrow(TenantResourceNotFoundException::new).getName();
    }
}
