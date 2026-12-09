package com.rollingstone.test.arch.fixtures.bad;

import java.security.MessageDigest;

/** Fixture: violates NO_DIRECT_MESSAGE_DIGEST. */
public class BadDigest {

    public byte[] md5(byte[] value) throws Exception {
        return MessageDigest.getInstance("MD5").digest(value);
    }
}
