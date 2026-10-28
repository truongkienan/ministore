package com.ministore.order.config;

import com.ministore.common.security.AnyAudienceValidator;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.jwt.JwtAudienceValidator;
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
 * Two decoders, because order-service serves two account domains — the project's
 * first, and Change Log v8.9 records why one cannot do.
 *
 * The two issuers sign with DIFFERENT key pairs, so each decoder is built
 * withPublicKey around its own. That is what makes a customer token presented at
 * an internal path fail at the SIGNATURE, before any claim is examined, and it
 * is why AnyAudienceValidator cannot help here: it combines audiences within one
 * key, not keys.
 *
 * Both beans are named, because two JwtDecoder beans mean neither can be
 * injected by type alone.
 */
@Configuration
public class JwtDecoderConfig {

    /** TASK-094, TASK-095: a customer reading their own orders. */
    @Bean
    public JwtDecoder customerJwtDecoder(CustomerTokenProperties properties) throws Exception {
        NimbusJwtDecoder decoder = NimbusJwtDecoder
            .withPublicKey(readPublicKey(properties.publicKeyPath())).build();

        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
            JwtValidators.createDefaultWithIssuer(properties.issuer()),
            new JwtAudienceValidator(properties.audience())));
        return decoder;
    }

    /**
     * TASK-096: the dashboard. Accepts the service audience too, as catalog and
     * inventory do since TASK-197 Stage 2, because TASK-097's saga participants
     * hold service tokens rather than a human's.
     */
    @Bean
    public JwtDecoder internalJwtDecoder(InternalTokenProperties properties) throws Exception {
        NimbusJwtDecoder decoder = NimbusJwtDecoder
            .withPublicKey(readPublicKey(properties.publicKeyPath())).build();

        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
            JwtValidators.createDefaultWithIssuer(properties.issuer()),
            new AnyAudienceValidator(properties.audience(), properties.serviceAudience())));
        return decoder;
    }

    /**
     * For the internal chain only. An access token's authorities come from
     * `perms`, a service token's from `scope`, and nothing else gets any — the
     * same disjoint mapping catalog and inventory use.
     *
     * The customer chain needs no converter at all: a customer token carries no
     * roles and no permissions, and is authorized by ownership.
     */
    @Bean
    public JwtAuthenticationConverter internalJwtAuthenticationConverter() {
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
