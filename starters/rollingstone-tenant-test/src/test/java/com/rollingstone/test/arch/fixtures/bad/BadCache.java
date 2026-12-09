package com.rollingstone.test.arch.fixtures.bad;

import org.springframework.cache.Cache;

/** Fixture: violates NO_RAW_CACHE_ACCESS. */
public class BadCache {

    public void put(Cache cache, String key, Object value) {
        cache.put(key, value);
    }
}
