package com.rollingstone.test.arch.fixtures.good;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import com.rollingstone.security.fips.FipsDigests;

/** Fixture: compliant handler and hashing. */
@RestController
public class GoodController {

    @GetMapping("/closed")
    @PreAuthorize("hasAuthority('SCOPE_inventory.read')")
    public byte[] closed() {
        return FipsDigests.sha256(new byte[] { 1 });
    }
}
