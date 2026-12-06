package com.ministore.payment.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.jwt.JwtAudienceValidator;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;

/**
 * One decoder, for the storefront issuer — TASK-105.
 *
 * ---------------------------------------------------------------------------
 * ONE ACCOUNT DOMAIN, UNLIKE order-service NEXT DOOR.
 * ---------------------------------------------------------------------------
 * A shopper pays for their own order. Nothing on the dashboard creates or
 * captures a payment, so there is no internal decoder here — adding one would
 * mean deciding that staff can take money on a customer's behalf, which is a
 * product question nobody has asked and which this task has no mandate to
 * settle.
 *
 * That also means the bean can keep the name `customerJwtDecoder` without
 * collision. The name still matters: v11.59 records that adding a second
 * `JwtDecoder` breaks injection by type, loudly, and every injection point then
 * has to spell which one it wants. Naming it now costs nothing and means the
 * day an internal chain arrives, nothing silently resolves to the wrong key.
 *
 * ---------------------------------------------------------------------------
 * NO JwtAuthenticationConverter, DELIBERATELY.
 * ---------------------------------------------------------------------------
 * A customer token carries no roles and no permissions — authorization here is
 * by OWNERSHIP, checked against `payments.customer_id` in the controller. A
 * converter would have nothing to convert.
 */
@Configuration
public class JwtDecoderConfig {

    /**
     * The storefront's public key, with issuer and audience both enforced.
     *
     * `withPublicKey` rather than a JWKS URL: the key pair is a file this
     * project generates, and a signature check against the wrong issuer's key
     * fails before any claim is read — which is what keeps the two account
     * domains apart even if a path is misconfigured.
     */
    @Bean
    public JwtDecoder customerJwtDecoder(CustomerTokenProperties properties) throws Exception {
        NimbusJwtDecoder decoder = NimbusJwtDecoder
            .withPublicKey(readPublicKey(properties.publicKeyPath())).build();

        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
            JwtValidators.createDefaultWithIssuer(properties.issuer()),
            new JwtAudienceValidator(properties.audience())));
        return decoder;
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
