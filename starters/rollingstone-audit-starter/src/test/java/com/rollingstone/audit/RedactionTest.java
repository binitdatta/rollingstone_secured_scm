package com.rollingstone.audit;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

import com.rollingstone.audit.logging.Redaction;
import com.rollingstone.test.logscan.LogLeakScanner;
import com.rollingstone.test.tokens.FakeTokens;

/** FEDRAMP §10 "Protection": credentials never survive into log text. */
class RedactionTest {

    static final String JWT = FakeTokens.jwtShaped();

    @Test
    void masksTokensHeadersKeysAndSecrets() {
        String[] lines = {
                "calling with Authorization: Bearer " + JWT,
                "header authorization=DPoP " + JWT,
                "raw token " + JWT + " in an exception message",
                "{\"access_token\":\"" + JWT + "\",\"expires_in\":300}",
                "form password=test-NotARealPassword123&username=x",
                "client_assertion=" + JWT,
                "-----BEGIN PRIVATE KEY-----\nMIIEvQIBADANBgkqhkiG9w0BAQEFAASC\n-----END PRIVATE KEY-----" };
        for (String line : lines) {
            String redacted = Redaction.redact(line);
            assertThat(redacted).as(line).doesNotContain(JWT).doesNotContain("NotARealPassword").contains("[REDACTED]");
            assertThat(LogLeakScanner.findLeaks(redacted)).as(redacted).isEmpty();
        }
    }

    @Test
    void leavesOrdinaryTextAlone() {
        String line = "Reserved 700 of SKU-1 for reservation 0b6f2c1e in tenant tenant-a";
        assertThat(Redaction.redact(line)).isEqualTo(line);
    }
}
