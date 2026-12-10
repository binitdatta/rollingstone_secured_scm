package com.rollingstone.tenantservice.keycloak;

import java.time.Duration;

import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.http.converter.FormHttpMessageConverter;
import org.springframework.security.oauth2.client.endpoint.NimbusJwtClientAuthenticationParametersConverter;
import org.springframework.security.oauth2.client.endpoint.OAuth2ClientCredentialsGrantRequest;
import org.springframework.security.oauth2.client.endpoint.RestClientClientCredentialsTokenResponseClient;
import org.springframework.security.oauth2.client.http.OAuth2ErrorResponseErrorHandler;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.http.converter.OAuth2AccessTokenResponseHttpMessageConverter;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import com.rollingstone.security.client.WorkloadSigningKey;
import com.rollingstone.tenantservice.TenantServiceProperties;

/**
 * Client-credentials tokens with {@code private_key_jwt}, signed with this service's one key (DEV-04, DEV-12; D7):
 * for the master-realm provisioner and for this service's workload client in each tenant realm. Keycloak verifies the
 * assertion against the public key it fetches from this service's {@code /actuator/jwks}. Spring Security builds the
 * assertion, as for every other workload call; registrations are built per realm, since realms are created at runtime.
 *
 * <p>Implements: DEV-04, DEV-12; FEDRAMP §4 "OAuth2", §12 "REST and services".
 */
@Component
public class WorkloadTokens {

    private final RestClientClientCredentialsTokenResponseClient client = new RestClientClientCredentialsTokenResponseClient();

    public WorkloadTokens(WorkloadSigningKey signingKey, TenantServiceProperties properties) {
        Duration timeout = properties.getKeycloakTimeout();
        SimpleClientHttpRequestFactory requests = new SimpleClientHttpRequestFactory();
        requests.setConnectTimeout(timeout);
        requests.setReadTimeout(timeout);
        client.setRestClient(RestClient.builder()
                .requestFactory(requests)
                .configureMessageConverters(converters -> converters
                        .addCustomConverter(new FormHttpMessageConverter())
                        .addCustomConverter(new OAuth2AccessTokenResponseHttpMessageConverter()))
                .defaultStatusHandler(new OAuth2ErrorResponseErrorHandler())
                .build());
        client.addParametersConverter(new NimbusJwtClientAuthenticationParametersConverter<>(
                registration -> signingKey.key()));
    }

    public OAuth2AccessToken clientCredentials(String tokenEndpoint, String clientId) {
        ClientRegistration registration = ClientRegistration.withRegistrationId(clientId)
                .clientId(clientId)
                .clientAuthenticationMethod(ClientAuthenticationMethod.PRIVATE_KEY_JWT)
                .authorizationGrantType(AuthorizationGrantType.CLIENT_CREDENTIALS)
                .tokenUri(tokenEndpoint)
                .build();
        try {
            return client.getTokenResponse(new OAuth2ClientCredentialsGrantRequest(registration)).getAccessToken();
        }
        catch (RuntimeException ex) {
            throw new KeycloakException("Client credentials for " + clientId, ex);
        }
    }
}
