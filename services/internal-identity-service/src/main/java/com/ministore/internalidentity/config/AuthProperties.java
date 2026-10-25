package com.ministore.internalidentity.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

@ConfigurationProperties(prefix = "ministore.auth")
public record AuthProperties(
    String issuer,
    String audience,

    /**
     * The third audience from authentication.md, for service tokens only —
     * "that neither app can obtain". Separate from `audience`, which is the
     * dashboard's, so a service token and a dashboard token can never be
     * confused for one another.
     */
    String internalAudience,

    String privateKeyPath,
    String publicKeyPath,
    Duration accessTokenTtl,
    Duration refreshTokenTtl,

    /** 10 minutes per authentication.md: machine-obtained and auto-renewed. */
    Duration serviceTokenTtl,

    int passwordMinLength
) {
}
