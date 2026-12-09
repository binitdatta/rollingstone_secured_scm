package com.rollingstone.test.arch.fixtures.bad;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** Fixture: violates HANDLERS_REQUIRE_PRE_AUTHORIZE. */
@RestController
public class BadController {

    @GetMapping("/open")
    public String open() {
        return "open";
    }
}
