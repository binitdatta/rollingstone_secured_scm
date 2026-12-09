package com.rollingstone.security.client;

import java.io.IOException;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.interfaces.RSAPrivateCrtKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.RSAPublicKeySpec;
import java.util.Base64;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.jwk.KeyUse;
import com.nimbusds.jose.jwk.RSAKey;

/**
 * Loads a workload's {@code private_key_jwt} signing key from a PEM (PKCS#8) file mounted by the secret manager.
 * The key never appears in configuration (DEV-04; FEDRAMP §9).
 *
 * <p>Implements: DEV-04; FEDRAMP §4 "OAuth2", §7, §9.
 */
public final class PrivateKeyJwtKeys {

    private static final int MINIMUM_RSA_BITS = 2048;

    private PrivateKeyJwtKeys() {
    }

    public static RSAKey load(Path pemFile, String keyId) {
        try {
            String pem = Files.readString(pemFile, StandardCharsets.US_ASCII);
            String base64 = pem.replace("-----BEGIN PRIVATE KEY-----", "")
                    .replace("-----END PRIVATE KEY-----", "")
                    .replaceAll("\\s", "");
            byte[] der = Base64.getDecoder().decode(base64);
            KeyFactory factory = KeyFactory.getInstance("RSA");
            RSAPrivateCrtKey privateKey = (RSAPrivateCrtKey) factory.generatePrivate(new PKCS8EncodedKeySpec(der));
            BigInteger modulus = privateKey.getModulus();
            if (modulus.bitLength() < MINIMUM_RSA_BITS) {
                throw new IllegalStateException("private_key_jwt keys must be RSA >= 2048 bits (FEDRAMP §7)");
            }
            RSAPublicKey publicKey = (RSAPublicKey) factory.generatePublic(
                    new RSAPublicKeySpec(modulus, privateKey.getPublicExponent()));
            RSAKey.Builder builder = new RSAKey.Builder(publicKey).privateKey(privateKey).keyUse(KeyUse.SIGNATURE);
            RSAKey withoutId = builder.build();
            return builder.keyID(keyId != null && !keyId.isBlank() ? keyId : withoutId.computeThumbprint().toString())
                    .build();
        }
        catch (IOException ex) {
            throw new IllegalStateException("Cannot read the private_key_jwt signing key file", ex);
        }
        catch (GeneralSecurityException | JOSEException | IllegalArgumentException | ClassCastException ex) {
            throw new IllegalStateException("The private_key_jwt signing key file is not a PKCS#8 RSA private key", ex);
        }
    }
}
