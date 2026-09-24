package com.ministore.customerauth.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;

/**
 * Loads the customer domain's RSA key pair and builds the JWT encoder.
 *
 * This key pair is the customer domain's alone. internal-identity-service gets
 * its own, so a customer token fails signature verification at a dashboard
 * endpoint before any claim is examined — see authentication.md.
 */
@Configuration
public class JwtConfig {

    @Bean
    public RSAPrivateKey rsaPrivateKey(AuthProperties properties) throws Exception {
        byte[] der = readPem(properties.privateKeyPath(), "PRIVATE KEY");
        return (RSAPrivateKey) KeyFactory.getInstance("RSA")
            .generatePrivate(new PKCS8EncodedKeySpec(der));
    }

    @Bean
    public RSAPublicKey rsaPublicKey(AuthProperties properties) throws Exception {
        byte[] der = readPem(properties.publicKeyPath(), "PUBLIC KEY");
        return (RSAPublicKey) KeyFactory.getInstance("RSA")
            .generatePublic(new X509EncodedKeySpec(der));
    }

    @Bean
    public JwtEncoder jwtEncoder(RSAPublicKey publicKey, RSAPrivateKey privateKey) {
        return NimbusJwtEncoder.withKeyPair(publicKey, privateKey).build();
    }

    private byte[] readPem(String path, String type) throws Exception {
        String pem = Files.readString(Path.of(path));
        String base64 = pem
            .replace("-----BEGIN " + type + "-----", "")
            .replace("-----END " + type + "-----", "")
            .replaceAll("\\s", "");
        return Base64.getDecoder().decode(base64);
    }
}
