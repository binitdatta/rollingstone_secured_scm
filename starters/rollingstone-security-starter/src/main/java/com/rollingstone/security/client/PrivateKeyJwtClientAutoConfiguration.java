package com.rollingstone.security.client;

import java.util.ArrayList;
import java.util.List;

import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.RSAKey;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.security.oauth2.client.autoconfigure.OAuth2ClientAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.security.oauth2.client.AuthorizedClientServiceOAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientProvider;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientProviderBuilder;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientService;
import org.springframework.security.oauth2.client.endpoint.NimbusJwtClientAuthenticationParametersConverter;
import org.springframework.security.oauth2.client.endpoint.OAuth2ClientCredentialsGrantRequest;
import org.springframework.security.oauth2.client.endpoint.RestClientClientCredentialsTokenResponseClient;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;

import com.rollingstone.security.config.RollingstoneSecurityProperties;

/**
 * Outbound machine calls: client credentials with {@code private_key_jwt} client authentication only. Any client
 * registration that uses a client secret, or any grant other than client credentials, fails startup (DEV-04: no shared
 * client secrets). Workload clients follow DEV-12 (one per calling service, in each tenant realm).
 *
 * <p>Implements: DEV-04, DEV-12; FEDRAMP §4 "OAuth2", §12 "REST and services"; docs/plan/PHASE-2-FOUNDATION.md §2.1
 * "Outbound machine calls".
 */
@AutoConfiguration(after = OAuth2ClientAutoConfiguration.class)
@ConditionalOnBean(ClientRegistrationRepository.class)
@EnableConfigurationProperties(RollingstoneSecurityProperties.class)
public class PrivateKeyJwtClientAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean(OAuth2AuthorizedClientManager.class)
    OAuth2AuthorizedClientManager rollingstoneAuthorizedClientManager(ClientRegistrationRepository registrations,
            OAuth2AuthorizedClientService clientService, RollingstoneSecurityProperties properties) {
        requireOnlyPrivateKeyJwt(registrations);
        if (properties.getClient().getSigningKeyLocation() == null) {
            throw new IllegalStateException("rollingstone.security.client.signing-key-location must point to the "
                    + "workload's PEM signing key mounted by the secret manager (DEV-04)");
        }
        RSAKey signingKey = PrivateKeyJwtKeys.load(properties.getClient().getSigningKeyLocation(),
                properties.getClient().getKeyId());
        return clientManager(registrations, clientService, signingKey);
    }

    /** Builds the manager; public for tests and for services that manage their own registrations. */
    public static OAuth2AuthorizedClientManager clientManager(ClientRegistrationRepository registrations,
            OAuth2AuthorizedClientService clientService, RSAKey signingKey) {
        RestClientClientCredentialsTokenResponseClient tokenClient = new RestClientClientCredentialsTokenResponseClient();
        tokenClient.addParametersConverter(new NimbusJwtClientAuthenticationParametersConverter<OAuth2ClientCredentialsGrantRequest>(
                registration -> ClientAuthenticationMethod.PRIVATE_KEY_JWT.equals(registration.getClientAuthenticationMethod())
                        ? (JWK) signingKey : null));
        OAuth2AuthorizedClientProvider provider = OAuth2AuthorizedClientProviderBuilder.builder()
                .clientCredentials(clientCredentials -> clientCredentials.accessTokenResponseClient(tokenClient))
                .build();
        AuthorizedClientServiceOAuth2AuthorizedClientManager manager =
                new AuthorizedClientServiceOAuth2AuthorizedClientManager(registrations, clientService);
        manager.setAuthorizedClientProvider(provider);
        return manager;
    }

    /** DEV-04: every registration must be client credentials with private_key_jwt. */
    public static void requireOnlyPrivateKeyJwt(ClientRegistrationRepository registrations) {
        if (!(registrations instanceof Iterable<?> iterable)) {
            return;
        }
        List<String> violations = new ArrayList<>();
        for (Object item : iterable) {
            ClientRegistration registration = (ClientRegistration) item;
            if (!ClientAuthenticationMethod.PRIVATE_KEY_JWT.equals(registration.getClientAuthenticationMethod())) {
                violations.add(registration.getRegistrationId() + " uses "
                        + registration.getClientAuthenticationMethod().getValue());
            }
            if (!AuthorizationGrantType.CLIENT_CREDENTIALS.equals(registration.getAuthorizationGrantType())) {
                violations.add(registration.getRegistrationId() + " uses grant "
                        + registration.getAuthorizationGrantType().getValue());
            }
        }
        if (!violations.isEmpty()) {
            throw new IllegalStateException("Workload client registrations must use client_credentials with "
                    + "private_key_jwt; client secrets are disabled (DEV-04): " + violations);
        }
    }
}
