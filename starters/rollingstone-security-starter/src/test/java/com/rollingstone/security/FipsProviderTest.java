package com.rollingstone.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.NoSuchProviderException;
import java.security.Provider;
import java.security.SecureRandom;
import java.security.Security;
import java.security.Signature;
import java.util.Arrays;
import java.util.HexFormat;

import javax.crypto.Cipher;
import javax.net.ssl.SSLContext;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import com.rollingstone.security.fips.FipsDigests;
import com.rollingstone.security.fips.RollingstoneFips;

/** DEV-01; FEDRAMP §7: BC-FIPS 2.0.0 approved-only mode and provider order. */
class FipsProviderTest {

    @BeforeAll
    static void install() {
        RollingstoneFips.install();
    }

    @Test
    void bcFipsIsInApprovedOnlyModeAndFirst() {
        assertThat(RollingstoneFips.approvedOnly()).isTrue();
        assertThat(Arrays.stream(Security.getProviders()).map(Provider::getName))
                .containsExactly("BCFIPS", "BCJSSE", "SUN");
        assertThat(RollingstoneFips.providerVersion()).startsWith("2.0");
    }

    @Test
    void approvedAlgorithmsResolveToBcFips() throws Exception {
        assertThat(MessageDigest.getInstance("SHA-256").getProvider().getName()).isEqualTo("BCFIPS");
        assertThat(Signature.getInstance("SHA256withRSA").getProvider().getName()).isEqualTo("BCFIPS");
        assertThat(Signature.getInstance("SHA256withECDSA").getProvider().getName()).isEqualTo("BCFIPS");
        assertThat(Cipher.getInstance("AES/GCM/NoPadding").getProvider().getName()).isEqualTo("BCFIPS");
        assertThat(KeyPairGenerator.getInstance("RSA").getProvider().getName()).isEqualTo("BCFIPS");
        assertThat(new SecureRandom().getProvider().getName()).isEqualTo("BCFIPS");
    }

    @Test
    void tlsRunsOnBcjsse() throws Exception {
        assertThat(SSLContext.getInstance("TLS").getProvider().getName()).isEqualTo("BCJSSE");
        assertThat(SSLContext.getDefault().getProvider().getName()).isEqualTo("BCJSSE");
    }

    @Test
    void nonApprovedAlgorithmsAreNotOfferedByBcFips() {
        assertThatThrownBy(() -> MessageDigest.getInstance("MD5", "BCFIPS"))
                .isInstanceOfAny(NoSuchAlgorithmException.class, NoSuchProviderException.class);
        assertThatThrownBy(() -> Cipher.getInstance("ARCFOUR")).isInstanceOf(NoSuchAlgorithmException.class);
        assertThatThrownBy(() -> Cipher.getInstance("Blowfish/CBC/PKCS5Padding"))
                .isInstanceOf(NoSuchAlgorithmException.class);
    }

    @Test
    void fipsDigestsComputeSha256() {
        assertThat(HexFormat.of().formatHex(FipsDigests.sha256("abc".getBytes())))
                .isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
    }
}
