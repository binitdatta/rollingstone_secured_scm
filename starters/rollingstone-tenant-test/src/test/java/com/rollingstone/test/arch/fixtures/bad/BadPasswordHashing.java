package com.rollingstone.test.arch.fixtures.bad;

import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

/** Fixture: violates NO_NON_FIPS_PASSWORD_ENCODERS. */
public class BadPasswordHashing {

    public String hash(String value) {
        return new BCryptPasswordEncoder().encode(value);
    }
}
