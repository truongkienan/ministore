package com.ministore.customer.config;

import com.ministore.common.security.AnyAudienceValidator;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.convert.converter.Converter;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtAudienceValidator;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.X509EncodedKeySpec;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.List;

/**
 * TWO DECODERS SINCE TASK-205, where there was one.
 *
 * The customer decoder verifies storefront tokens; the internal one verifies
 * dashboard tokens for the staff customer listing. The two issuers sign with
 * DIFFERENT KEY PAIRS, which is exactly why one decoder cannot serve both:
 * a token for the wrong domain fails at the SIGNATURE, before iss or aud is
 * ever examined. `authentication.md` calls that "enforced by cryptography
 * rather than by remembering to write an `if`", and it is the mirror image of
 * the guarantee catalog and inventory give in the other direction.
 *
 * THE BEAN WAS CALLED `jwtDecoder` AND IS NOW `customerJwtDecoder`. With two of
 * them, injection by type is ambiguous and Spring falls back to the parameter
 * NAME — so each chain's parameter must spell the bean it wants. order-service
 * named them this way for the same reason in TASK-096; this is the second
 * service to need it, and the rename is what makes the ambiguity a compile-time
 * concern rather than a startup surprise.
 */
@Configuration
public class JwtDecoderConfig {

    /**
     * Storefront tokens — TASK-080.
     *
     * No converter for this one, and that is the point rather than an omission:
     * `authentication.md` specifies the customer token as carrying "No roles, no
     * permissions. A customer is authorized by ownership — checked against sub
     * in the service, never from a claim." A perms-mapping converter would map
     * nothing.
     */
    @Bean
    public JwtDecoder customerJwtDecoder(CustomerTokenProperties properties) throws Exception {
        RSAPublicKey publicKey = readPublicKey(properties.publicKeyPath());

        NimbusJwtDecoder decoder = NimbusJwtDecoder.withPublicKey(publicKey).build();
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
            JwtValidators.createDefaultWithIssuer(properties.issuer()),
            new JwtAudienceValidator(properties.audience())));
        return decoder;
    }

    /**
     * Dashboard tokens — TASK-205. Accepts the service audience too, as
     * order-service, catalog and inventory all do.
     */
    @Bean
    public JwtDecoder internalJwtDecoder(InternalTokenProperties properties) throws Exception {
        RSAPublicKey publicKey = readPublicKey(properties.publicKeyPath());

        NimbusJwtDecoder decoder = NimbusJwtDecoder.withPublicKey(publicKey).build();
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
            JwtValidators.createDefaultWithIssuer(properties.issuer()),
            new AnyAudienceValidator(properties.audience(), properties.serviceAudience())));
        return decoder;
    }

    /**
     * For the internal chain only, and the authority source depends on `typ`.
     *
     * An ACCESS token (a human in the dashboard) carries `perms`; a SERVICE
     * token carries `scopes`. Mapping both unconditionally would let a service
     * token borrow a human's permission name or the reverse, so the claim read
     * is chosen by the token type and anything else grants nothing at all.
     *
     * Copied in shape from order-service's converter deliberately rather than
     * extracted to `common`: this is the second user, and two is where a shared
     * abstraction is a guess about the third. Worth revisiting if a fourth
     * service needs it.
     */
    @Bean
    public JwtAuthenticationConverter internalJwtAuthenticationConverter() {
        JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(jwt -> {
            String typ = jwt.getClaimAsString("typ");

            /*
             * "scope", SINGULAR, AND THE PLURAL HERE WAS A REAL DEFECT - TASK-185.
             *
             * TokenService writes `.claim("scope", scopes)`; catalog, inventory and
             * order all read "scope". This read "scopes" - the name of the DATABASE
             * COLUMN on service_clients, which is almost certainly where the slip
             * came from - so getClaimAsStringList returned null, the token carried
             * NO authorities, and every @PreAuthorize on the internal API refused
             * it with 403.
             *
             * Nothing failed loudly. The token was minted, signed, and accepted:
             * the audience validator passed, so this was a 403 rather than a 401,
             * which reads as "the client lacks the scope" rather than "the scope
             * was not read". The visible consequence was that
             * notification-service could never resolve a recipient address, so
             * **the EMAIL channel had never delivered a single message** - every
             * EMAIL notification sat at FAILED with "Could not resolve the
             * recipient: Forbidden", retried five times, and gave up. The in-app
             * channel worked throughout, which is why it looked healthy.
             *
             * Found by TASK-185's cross-service check, not by any test: this
             * service's own suite mints tokens with the claim name this file
             * expected, so it agreed with itself.
             */
            List<String> claims = "access".equals(typ) ? jwt.getClaimAsStringList("perms")
                : "service".equals(typ) ? jwt.getClaimAsStringList("scope")
                    : List.of();

            Collection<GrantedAuthority> authorities = new ArrayList<>();
            for (String granted : claims == null ? List.<String>of() : claims) {
                authorities.add(new SimpleGrantedAuthority(granted));
            }
            return authorities;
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
