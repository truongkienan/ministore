package com.ministore.catalog.config;

import com.ministore.common.security.AnyAudienceValidator;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;
import java.util.Collection;
import java.util.List;

/**
 * Verifies internal tokens. The signature check comes first, so a customer token
 * presented here fails before iss or aud is examined — the separation between the
 * two account domains is cryptographic, not a forgotten if.
 */
@Configuration
public class JwtDecoderConfig {

    /**
     * Accepts the dashboard audience and the service audience, TASK-197 Stage 2.
     *
     * AnyAudienceValidator rather than two JwtAudienceValidators, because
     * DelegatingOAuth2TokenValidator is AND: composing them rejects every token,
     * since no token carries both audiences.
     */
    @Bean
    public JwtDecoder jwtDecoder(InternalTokenProperties properties) throws Exception {
        RSAPublicKey publicKey = readPublicKey(properties.publicKeyPath());

        NimbusJwtDecoder decoder = NimbusJwtDecoder.withPublicKey(publicKey).build();
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
            JwtValidators.createDefaultWithIssuer(properties.issuer()),
            new AnyAudienceValidator(properties.audience(), properties.serviceAudience())));
        return decoder;
    }

    /**
     * Two token types, two claims, no SCOPE_ prefix on either — so
     * @PreAuthorize names the same string the source of truth stores.
     *
     * An access token's authorities come from `perms`, the permissions table.
     * A service token's come from `scope`, the service_clients registry. They are
     * deliberately disjoint sources: a service can never acquire a dashboard
     * permission, and an employee can never acquire a service scope.
     *
     * Anything else — a password_change token, say — still gets nothing. That is
     * what lets one JwtDecoder serve every caller safely.
     */
    @Bean
    public JwtAuthenticationConverter jwtAuthenticationConverter() {
        JwtGrantedAuthoritiesConverter perms = new JwtGrantedAuthoritiesConverter();
        perms.setAuthoritiesClaimName("perms");
        perms.setAuthorityPrefix("");

        JwtGrantedAuthoritiesConverter scopes = new JwtGrantedAuthoritiesConverter();
        scopes.setAuthoritiesClaimName("scope");
        scopes.setAuthorityPrefix("");

        JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(jwt -> {
            String typ = jwt.getClaimAsString("typ");
            JwtGrantedAuthoritiesConverter source =
                "access".equals(typ) ? perms
                    : "service".equals(typ) ? scopes
                    : null;

            if (source == null) {
                return List.<GrantedAuthority>of();
            }
            Collection<GrantedAuthority> authorities = source.convert(jwt);
            return authorities == null ? List.<GrantedAuthority>of() : authorities;
        });
        return converter;
    }

    private RSAPublicKey readPublicKey(String path) throws Exception {
        String pem = Files.readString(Path.of(path));
        String base64 = pem
            .replace("-----BEGIN PUBLIC KEY-----", "")
            .replace("-----END PUBLIC KEY-----", "")
            .replaceAll("\\s", "");
        byte[] der = Base64.getDecoder().decode(base64);
        return (RSAPublicKey) KeyFactory.getInstance("RSA")
            .generatePublic(new X509EncodedKeySpec(der));
    }
}
