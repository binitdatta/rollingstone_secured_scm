package com.rollingstone.security.config;

import java.net.URI;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;

import jakarta.servlet.DispatcherType;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.security.autoconfigure.actuate.web.servlet.EndpointRequest;
import org.springframework.boot.security.autoconfigure.actuate.web.servlet.ManagementWebSecurityAutoConfiguration;
import org.springframework.boot.security.autoconfigure.web.servlet.ServletWebSecurityAutoConfiguration;
import org.springframework.boot.security.oauth2.server.resource.autoconfigure.OAuth2ResourceServerAutoConfiguration;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpMethod;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.security.authentication.AuthenticationManagerResolver;
import org.springframework.security.authentication.ProviderManager;
import org.springframework.security.oauth2.server.resource.authentication.DPoPAuthenticationProvider;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.AuthorizationFilter;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.OrRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import jakarta.servlet.http.HttpServletRequest;

import com.rollingstone.security.client.WorkloadJwksEndpoint;
import com.rollingstone.security.token.ConfiguredTrustedIssuerRegistry;
import com.rollingstone.security.token.RollingstoneAuthenticationManagerResolver;
import com.rollingstone.security.token.RollingstoneJwtValidators;
import com.rollingstone.security.token.SecurityOutcomeListener;
import com.rollingstone.security.token.TrustedIssuer;
import com.rollingstone.security.token.TrustedIssuerRegistry;
import com.rollingstone.security.web.AuthenticatedRequestNotifier;
import com.rollingstone.security.web.PrincipalGate;
import com.rollingstone.security.web.PrincipalGateFilter;
import com.rollingstone.security.web.CorrelationIdFilter;
import com.rollingstone.security.web.ManagementPortGuard;
import com.rollingstone.security.web.RollingstoneAccessDeniedHandler;
import com.rollingstone.security.web.RollingstoneAuthenticationEntryPoint;
import com.rollingstone.security.web.RollingstoneProblemHandler;

/**
 * The mandatory Rollingstone resource-server configuration: multi-issuer JWT validation, deny by default, method
 * security, sanitized errors, explicit CORS, security headers, stateless sessions and a private management port.
 *
 * <p>Implements: DEV-03, DEV-05, DEV-12; FEDRAMP §5 "Token validation", "Authorization", "Web/API hardening";
 * docs/plan/PHASE-2-FOUNDATION.md §2.1.
 */
@AutoConfiguration(before = { ServletWebSecurityAutoConfiguration.class, ManagementWebSecurityAutoConfiguration.class,
        OAuth2ResourceServerAutoConfiguration.class })
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@EnableConfigurationProperties(RollingstoneSecurityProperties.class)
public class RollingstoneSecurityAutoConfiguration {

    @Configuration(proxyBeanMethods = false)
    @EnableMethodSecurity
    static class MethodSecurity {
    }

    @Bean
    @ConditionalOnMissingBean
    TrustedIssuerRegistry trustedIssuerRegistry(RollingstoneSecurityProperties properties) {
        List<TrustedIssuer> issuers = properties.getTrustedIssuers().stream()
                .map(issuer -> issuer.getJwksUri() == null
                        ? TrustedIssuer.keycloak(issuer.getTenantKey(), issuer.getIssuerUri())
                        : new TrustedIssuer(issuer.getTenantKey(), issuer.getIssuerUri(), URI.create(issuer.getJwksUri())))
                .toList();
        return new ConfiguredTrustedIssuerRegistry(issuers);
    }

    @Bean
    @ConditionalOnMissingBean(AuthenticationManagerResolver.class)
    AuthenticationManagerResolver<HttpServletRequest> rollingstoneAuthenticationManagerResolver(
            TrustedIssuerRegistry registry, RollingstoneSecurityProperties properties) {
        if (properties.getAudience() == null || properties.getAudience().isBlank()) {
            throw new IllegalStateException("rollingstone.security.audience must be set (FEDRAMP §5 \"Token validation\")");
        }
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(properties.getJwksConnectTimeout());
        requestFactory.setReadTimeout(properties.getJwksReadTimeout());
        RestTemplate jwksClient = new RestTemplate(requestFactory);
        Function<TrustedIssuer, JwtDecoder> decoders = issuer -> {
            NimbusJwtDecoder decoder = NimbusJwtDecoder.withJwkSetUri(issuer.jwksUri().toString())
                    .jwsAlgorithms(algorithms -> {
                        algorithms.clear();
                        algorithms.add(SignatureAlgorithm.RS256);
                        algorithms.add(SignatureAlgorithm.PS256);
                    })
                    .restOperations(jwksClient)
                    .build();
            decoder.setJwtValidator(RollingstoneJwtValidators.forIssuer(issuer, properties.getAudience(),
                    properties.getClockSkew()));
            return decoder;
        };
        Optional<TrustedIssuer> platform = Optional.ofNullable(properties.getPlatformIssuerUri())
                .filter(uri -> !uri.isBlank()).map(TrustedIssuer::platform);
        return new RollingstoneAuthenticationManagerResolver(registry, decoders, properties.isRequireDpop(), platform,
                platformRequests(properties));
    }

    /** DEV-12 point 2: the endpoints that accept the platform issuer, and only it. */
    static RequestMatcher platformRequests(RollingstoneSecurityProperties properties) {
        List<RequestMatcher> matchers = properties.getPlatformPaths().stream()
                .map(path -> (RequestMatcher) PathPatternRequestMatcher.withDefaults().matcher(path)).toList();
        return matchers.isEmpty() ? request -> false : new OrRequestMatcher(matchers);
    }

    @Bean
    RollingstoneAuthenticationEntryPoint rollingstoneAuthenticationEntryPoint(
            ObjectProvider<SecurityOutcomeListener> listeners) {
        return new RollingstoneAuthenticationEntryPoint(listeners.orderedStream().toList());
    }

    @Bean
    RollingstoneAccessDeniedHandler rollingstoneAccessDeniedHandler(ObjectProvider<SecurityOutcomeListener> listeners) {
        return new RollingstoneAccessDeniedHandler(listeners.orderedStream().toList());
    }

    /**
     * Actuator: only on the management port. Health, Prometheus and the workload JWKS (public keys, fetched by Keycloak;
     * DEV-12) are open to the private network; everything else is denied.
     */
    @Bean
    @Order(Ordered.HIGHEST_PRECEDENCE + 10)
    SecurityFilterChain rollingstoneManagementSecurityFilterChain(HttpSecurity http) throws Exception {
        http.securityMatcher(EndpointRequest.toAnyEndpoint())
                .authorizeHttpRequests(authorize -> authorize
                        .requestMatchers(EndpointRequest.to("health", "prometheus", WorkloadJwksEndpoint.ID)).permitAll()
                        .anyRequest().denyAll())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .csrf(csrf -> csrf.disable())
                .requestCache(cache -> cache.disable())
                .securityContext(context -> context.requireExplicitSave(true));
        return http.build();
    }

    /** API: every request authenticated; stateless bearer/DPoP resource server; method security does the rest. */
    @Bean
    @Order(Ordered.HIGHEST_PRECEDENCE + 20)
    SecurityFilterChain rollingstoneApiSecurityFilterChain(HttpSecurity http,
            AuthenticationManagerResolver<HttpServletRequest> resolver,
            RollingstoneAuthenticationEntryPoint entryPoint, RollingstoneAccessDeniedHandler accessDeniedHandler,
            CorsConfigurationSource corsConfigurationSource, ObjectProvider<SecurityOutcomeListener> listeners,
            ObjectProvider<PrincipalGate> gates) throws Exception {
        // DEV-05: Spring Security's DPoP filter verifies the proof (htm, htu, iat, jti replay, ath) and the cnf.jkt
        // binding; the access token itself is validated by the same multi-issuer resolver as bearer tokens.
        http.authenticationManager(new ProviderManager(new DPoPAuthenticationProvider(authentication -> resolver
                .resolve(((ServletRequestAttributes) RequestContextHolder.currentRequestAttributes()).getRequest())
                .authenticate(authentication))));
        http.authorizeHttpRequests(authorize -> authorize
                        .dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                        .anyRequest().authenticated())
                .oauth2ResourceServer(resourceServer -> resourceServer
                        .authenticationManagerResolver(resolver)
                        .authenticationEntryPoint(entryPoint)
                        .accessDeniedHandler(accessDeniedHandler)
                        .dPoP(dpop -> dpop.authenticationFailureHandler(entryPoint)))
                .exceptionHandling(exceptions -> exceptions
                        .authenticationEntryPoint(entryPoint)
                        .accessDeniedHandler(accessDeniedHandler))
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                // Stateless resource server: no browser session, so no CSRF token (FEDRAMP §5: CSRF for browser sessions).
                .csrf(csrf -> csrf.disable())
                .requestCache(cache -> cache.disable())
                .anonymous(anonymous -> anonymous.disable())
                .cors(cors -> cors.configurationSource(corsConfigurationSource))
                .headers(headers -> headers
                        .httpStrictTransportSecurity(hsts -> hsts.includeSubDomains(true).maxAgeInSeconds(31_536_000))
                        .contentSecurityPolicy(csp -> csp.policyDirectives("default-src 'none'; frame-ancestors 'none'"))
                        .frameOptions(frame -> frame.deny())
                        .referrerPolicy(referrer -> referrer.policy(ReferrerPolicyHeaderWriter.ReferrerPolicy.NO_REFERRER)))
                .addFilterBefore(new AuthenticatedRequestNotifier(listeners.orderedStream().toList()),
                        AuthorizationFilter.class)
                // After the notifier (same position, added later): refuses validated callers who must no longer be
                // served, e.g. users disabled since their token was issued (ADR-0006 §3).
                .addFilterBefore(new PrincipalGateFilter(gates.orderedStream().toList(), entryPoint,
                        listeners.orderedStream().toList()),
                        AuthorizationFilter.class);
        return http.build();
    }

    @Bean
    @ConditionalOnMissingBean
    CorsConfigurationSource corsConfigurationSource(RollingstoneSecurityProperties properties) {
        CorsConfiguration cors = new CorsConfiguration();
        cors.setAllowedOrigins(List.copyOf(properties.getCors().getAllowedOrigins()));
        cors.setAllowedMethods(List.of(HttpMethod.GET.name(), HttpMethod.POST.name()));
        cors.setAllowedHeaders(List.of("Authorization", "DPoP", "Content-Type", "Idempotency-Key", "If-Match",
                "X-Correlation-ID"));
        cors.setExposedHeaders(List.of("ETag", "Location", "X-Correlation-ID"));
        cors.setAllowCredentials(false);
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", cors);
        return source;
    }

    @Bean
    FilterRegistrationBean<CorrelationIdFilter> rollingstoneCorrelationIdFilter() {
        FilterRegistrationBean<CorrelationIdFilter> registration = new FilterRegistrationBean<>(new CorrelationIdFilter());
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 5);
        registration.setDispatcherTypes(DispatcherType.REQUEST);
        return registration;
    }

    @Bean
    RollingstoneProblemHandler rollingstoneProblemHandler() {
        return new RollingstoneProblemHandler();
    }

    @Bean
    ManagementPortGuard rollingstoneManagementPortGuard(Environment environment) {
        return new ManagementPortGuard(environment);
    }
}
