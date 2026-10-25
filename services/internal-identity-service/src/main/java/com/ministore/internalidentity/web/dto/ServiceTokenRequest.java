package com.ministore.internalidentity.web.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record ServiceTokenRequest(

    /**
     * The @Pattern is not cosmetic. clientId is echoed into the refusal log, and
     * an unconstrained value could carry a newline and forge a log line. It also
     * matches how services are actually named, so nothing legitimate is excluded.
     */
    @NotBlank(message = "Client id is required")
    @Size(max = 64, message = "Client id must be at most 64 characters")
    @Pattern(regexp = "[a-z0-9-]+",
        message = "Client id may contain only lowercase letters, digits and hyphens")
    String clientId,

    @NotBlank(message = "Client secret is required")
    String clientSecret
) {
}
