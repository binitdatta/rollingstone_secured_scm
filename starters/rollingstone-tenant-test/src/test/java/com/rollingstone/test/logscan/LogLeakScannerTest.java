package com.rollingstone.test.logscan;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

import com.rollingstone.test.containers.TestSecrets;
import com.rollingstone.test.tokens.FakeTokens;

/** FEDRAMP §10 "Protection": the scanner finds tokens and generated secrets, and reports them without the value. */
class LogLeakScannerTest {

    @Test
    void detectsJwtsBearerCredentialsKeysAndGeneratedSecrets() {
        String secret = TestSecrets.password();
        String jwt = FakeTokens.jwtShaped();
        assertThat(LogLeakScanner.findLeaks("request with token " + jwt)).hasSize(1)
                .allSatisfy(leak -> assertThat(leak).doesNotContain(jwt));
        assertThat(LogLeakScanner.findLeaks("Authorization: Bearer abcdefghijklmnopqrstuvwxyz0123")).hasSize(1);
        assertThat(LogLeakScanner.findLeaks("-----BEGIN PRIVATE KEY-----")).hasSize(1);
        assertThat(LogLeakScanner.findLeaks("connecting with " + secret)).hasSize(1)
                .allSatisfy(leak -> assertThat(leak).doesNotContain(secret));
    }

    @Test
    void ordinaryLogLinesAreClean() {
        assertThat(LogLeakScanner.findLeaks("Reservation 4f0c reserved 700 of SKU-1 for tenant-a [Bearer ***]")).isEmpty();
    }
}
