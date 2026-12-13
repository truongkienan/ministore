package com.ministore.common.openapi;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * One OpenAPI document shape for all eleven services — TASK-191.
 *
 * <p>In {@code common} for the same reason the web, validation, oauth2-resource-server and
 * actuator starters are: a twelfth service inherits it without anybody remembering to, and
 * eleven copies of a title format cannot drift apart.
 *
 * <p><b>THE TWO SECURITY SCHEMES ARE THE POINT OF WRITING THIS BY HAND.</b> springdoc infers
 * paths, verbs and schemas perfectly well and infers authentication not at all — it cannot know
 * that this system has <b>two account domains with separate signing key pairs</b>, so a reader
 * of a generated document would see "bearer token" and reasonably assume one. Naming both, and
 * saying which endpoints take which, is the thing a generator cannot produce.
 *
 * <p><b>What OpenAPI still cannot express here, and is therefore documented in
 * {@code docs/api-design.md} instead:</b> the permission each internal endpoint requires. Those
 * live in {@code @PreAuthorize} expressions, which springdoc does not read — so a generated
 * document shows an admin endpoint as merely "secured" when it actually demands, say,
 * {@code product:write}.
 */
@Configuration
@ConditionalOnClass(OpenAPI.class)
@ConditionalOnProperty(name = "springdoc.api-docs.enabled", havingValue = "true")
public class OpenApiConfig {

    /** Spring supplies the module's own artifact id, so each service names itself. */
    @Value("${spring.application.name:ministore-service}")
    private String applicationName;

    @Bean
    public OpenAPI ministoreOpenApi() {
        return new OpenAPI()
            .info(new Info()
                .title("MiniStore — " + applicationName)
                .version("0.0.1-SNAPSHOT")
                .description("""
                    One service of the MiniStore system. Paths, verbs and schemas are generated \
                    from the controllers; the PERMISSION each internal endpoint requires is not, \
                    because it lives in a @PreAuthorize expression springdoc does not read — see \
                    docs/api-design.md for that table.

                    Two account domains, two signing key pairs: a customer token presented at a \
                    dashboard endpoint fails signature verification before any claim is read."""))
            .components(new Components()
                .addSecuritySchemes("customerToken", bearer("""
                    Issued by customer-auth-service for the storefront. Accepted on \
                    /api/v1/shop, /api/v1/cart, /api/v1/orders, /api/v1/customers and \
                    /api/v1/payments. NEVER accepted on a dashboard endpoint."""))
                .addSecuritySchemes("internalToken", bearer("""
                    Issued by internal-identity-service for the dashboard. Carries a `perms` \
                    claim. Accepted on /api/v1/internal and /api/v1/admin only.""")));
    }

    private static SecurityScheme bearer(String description) {
        return new SecurityScheme()
            .type(SecurityScheme.Type.HTTP)
            .scheme("bearer")
            .bearerFormat("JWT")
            .description(description);
    }
}
