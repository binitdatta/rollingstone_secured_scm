package com.rollingstone.security.fips;

import java.security.Provider;
import java.security.Security;
import java.util.Arrays;
import java.util.List;
import java.util.Set;

import org.bouncycastle.crypto.CryptoServicesRegistrar;
import org.bouncycastle.crypto.fips.FipsStatus;
import org.bouncycastle.jcajce.provider.BouncyCastleFipsProvider;
import org.bouncycastle.jsse.provider.BouncyCastleJsseProvider;

/**
 * Installs and verifies the BC-FIPS 2.0.0 provider (CMVP certificate #4743) in approved-only mode.
 *
 * <p>Provider order after {@link #install()} is the configuration documented for BC-FJA:
 * {@code BCFIPS}, then {@code BCJSSE} running on {@code BCFIPS}, then the JDK {@code SUN} provider,
 * which BC-FIPS needs for entropy and which also serves non-cryptographic services such as
 * {@code CertificateFactory}. Every other JDK cryptographic provider (SunRsaSign, SunEC, SunJCE, SunJSSE,
 * SunPKCS11, ...) is removed, so approved algorithms always resolve to BC-FIPS and TLS always runs on BCJSSE.
 * Startup fails if approved-only mode is not active.
 *
 * <p>Implements: DEV-01 "FIPS module and Java version"; FEDRAMP §7 "Java / Python"; docs/plan/PHASE-2-FOUNDATION.md §2.1
 * "FIPS bootstrap".
 */
public final class RollingstoneFips {

    /** BC-FIPS reads this system property once, when its registrar class initializes. */
    public static final String APPROVED_ONLY_PROPERTY = "org.bouncycastle.fips.approved_only";
    public static final String FIPS_PROVIDER = "BCFIPS";
    public static final String JSSE_PROVIDER = "BCJSSE";
    public static final String JDK_ENTROPY_PROVIDER = "SUN";
    public static final String CMVP_CERTIFICATE = "4743";
    public static final String MODULE_NAME = "BC-FJA (Bouncy Castle FIPS Java API)";

    private static final List<String> REQUIRED_ORDER = List.of(FIPS_PROVIDER, JSSE_PROVIDER, JDK_ENTROPY_PROVIDER);
    private static final Set<String> RETAINED = Set.copyOf(REQUIRED_ORDER);

    private static volatile boolean installed;

    private RollingstoneFips() {
    }

    /**
     * Installs the providers (idempotent) and verifies approved-only mode.
     *
     * @throws FipsModeException if approved-only mode was explicitly disabled or cannot be verified
     */
    public static synchronized void install() {
        if (!installed) {
            String configured = System.getProperty(APPROVED_ONLY_PROPERTY);
            if (configured == null) {
                System.setProperty(APPROVED_ONLY_PROPERTY, "true");
            }
            else if (!"true".equalsIgnoreCase(configured.trim())) {
                throw new FipsModeException("System property " + APPROVED_ONLY_PROPERTY + " is '" + configured
                        + "'. Rollingstone services run only with BC-FIPS in approved-only mode (DEV-01; FEDRAMP §7).");
            }
            for (Provider provider : Security.getProviders()) {
                if (!RETAINED.contains(provider.getName())) {
                    Security.removeProvider(provider.getName());
                }
            }
            if (Security.getProvider(JDK_ENTROPY_PROVIDER) == null) {
                throw new FipsModeException("The JDK SUN provider is missing; BC-FIPS needs it as its entropy source.");
            }
            if (Security.getProvider(FIPS_PROVIDER) == null) {
                Security.insertProviderAt(new BouncyCastleFipsProvider(), 1);
            }
            if (Security.getProvider(JSSE_PROVIDER) == null) {
                Security.insertProviderAt(new BouncyCastleJsseProvider("fips:" + FIPS_PROVIDER), 2);
            }
            // BCJSSE supplies only PKIX key and trust managers.
            Security.setProperty("ssl.KeyManagerFactory.algorithm", "PKIX");
            Security.setProperty("ssl.TrustManagerFactory.algorithm", "PKIX");
            installed = true;
        }
        verify();
    }

    /**
     * Verifies that BC-FIPS is ready, in approved-only mode, and first in the provider list.
     *
     * @throws FipsModeException otherwise
     */
    public static void verify() {
        if (!"true".equalsIgnoreCase(System.getProperty(APPROVED_ONLY_PROPERTY, "").trim())) {
            throw new FipsModeException(APPROVED_ONLY_PROPERTY + " must be true (DEV-01; FEDRAMP §7).");
        }
        if (!CryptoServicesRegistrar.isInApprovedOnlyMode()) {
            throw new FipsModeException("BC-FIPS is not in approved-only mode (DEV-01; FEDRAMP §7).");
        }
        if (!FipsStatus.isReady()) {
            throw new FipsModeException("BC-FIPS self-tests have not passed: " + FipsStatus.getStatusMessage());
        }
        List<String> actual = Arrays.stream(Security.getProviders()).map(Provider::getName).toList();
        if (!actual.equals(REQUIRED_ORDER)) {
            throw new FipsModeException("Security providers must be exactly " + REQUIRED_ORDER + " but are " + actual);
        }
    }

    /** @return the installed BC-FIPS provider's version string, for the cryptographic inventory */
    public static String providerVersion() {
        Provider provider = Security.getProvider(FIPS_PROVIDER);
        return provider == null ? "not installed" : provider.getVersionStr();
    }

    /** @return whether BC-FIPS currently reports approved-only mode */
    public static boolean approvedOnly() {
        return CryptoServicesRegistrar.isInApprovedOnlyMode();
    }
}
