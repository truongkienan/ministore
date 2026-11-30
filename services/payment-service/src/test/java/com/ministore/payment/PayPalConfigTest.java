package com.ministore.payment;

import com.ministore.payment.client.PayPalTokenClient;
import com.ministore.payment.config.PayPalConfig;
import com.ministore.payment.config.PayPalProperties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.context.ConfigurationPropertiesAutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.web.client.RestClient;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The PayPal beans can be built in THIS service, with the dependencies it
 * actually has — TASK-104.
 *
 * ---------------------------------------------------------------------------
 * WHY A SLICE TEST AND NOT A @SpringBootTest: THIS ONE NEEDS NO DOCKER.
 * ---------------------------------------------------------------------------
 * `PayPalTokenClient` was first a `@Component` taking an injected
 * `RestClient.Builder`, and the context would not start:
 *
 *     Parameter 0 of constructor in PayPalTokenClient required a bean of type
 *     'org.springframework.web.client.RestClient$Builder' that could not be found.
 *
 * **CI found that, twice, because I could not.** Every `@SpringBootTest` in this
 * module needs PostgreSQL and Kafka through Testcontainers, and on a machine
 * with Docker stopped they fail in a static initializer long before Spring reads
 * a bean definition — so a context-load defect is completely invisible locally
 * and each attempt costs a full CI round trip.
 *
 * `ApplicationContextRunner` closes that gap. It builds a real context from a
 * named configuration and nothing else, so it needs no database, no broker and
 * no Docker, and it fails in milliseconds on the exact error CI reported.
 *
 * ---------------------------------------------------------------------------
 * THE POINT IS THE ABSENCE, AND ABSENCE IS WHAT A SLICE CAN PROVE.
 * ---------------------------------------------------------------------------
 * The runner is given `ConfigurationPropertiesAutoConfiguration` and
 * `PayPalConfig` and **deliberately nothing else** — in particular no
 * `RestClientAutoConfiguration`. So if someone later makes these beans depend
 * on the injectable `RestClient.Builder`, this fails here rather than in CI,
 * with a message naming the bean.
 *
 * A full `@SpringBootTest` could not assert this at all: by then every
 * auto-configuration on the classpath has run, so the dependency being absent
 * from THIS service's pom is no longer visible.
 */
@DisplayName("the PayPal beans build without a web starter")
class PayPalConfigTest {

    /**
     * Registers the properties record, which `@ConfigurationPropertiesScan` on
     * `PaymentApplication` does in the real application.
     *
     * Declared in the test rather than by putting `@EnableConfigurationProperties`
     * on `PayPalConfig`: the production path already registers it by scanning, and
     * a slice missing a bean the real context has is the slice's problem to solve,
     * not a reason to change production wiring. **The first run of this test found
     * exactly that** — it failed on `PayPalProperties`, not on the builder.
     */
    @EnableConfigurationProperties(PayPalProperties.class)
    static class EnablePayPalProperties {
    }

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(ConfigurationPropertiesAutoConfiguration.class))
        .withUserConfiguration(EnablePayPalProperties.class, PayPalConfig.class)
        .withPropertyValues(
            "ministore.paypal.client-id=slice-id",
            "ministore.paypal.client-secret=slice-secret",
            "ministore.paypal.base-url=https://api-m.sandbox.paypal.com",
            "ministore.paypal.webhook-id=",
            "ministore.paypal.supported-currencies=USD,EUR");

    /**
     * THE TOKEN CLIENT IS CONSTRUCTIBLE HERE, which is what CI twice said it
     * was not.
     */
    @Test
    void theTokenClientIsBuiltWithoutAnInjectableRestClientBuilder() {
        runner.run(context -> {
            assertThat(context)
                .as("the context must start with no web or restclient starter present")
                .hasNotFailed();
            assertThat(context).hasSingleBean(PayPalTokenClient.class);
        });
    }

    /**
     * And the builder really is absent, so the test above is not passing by
     * accident.
     *
     * Without this, adding `RestClientAutoConfiguration` to the runner — or
     * Boot starting to provide the bean some other way — would make the first
     * test pass while proving nothing about this service's dependencies.
     */
    @Test
    void theInjectableBuilderIsGenuinelyNotAvailableToTheSlice() {
        runner.run(context -> assertThat(context)
            .as("if this bean exists, the first test no longer proves the static "
                + "RestClient.builder() is what is being used")
            .doesNotHaveBean(RestClient.Builder.class));
    }

    /** The properties record binds, which `PayPalCredentialsTest` also checks in a full context. */
    @Test
    void thePropertiesBindFromTheGivenValues() {
        runner.run(context -> {
            PayPalProperties paypal = context.getBean(PayPalProperties.class);

            assertThat(paypal.clientId()).isEqualTo("slice-id");
            assertThat(paypal.isSandbox()).isTrue();
            assertThat(paypal.isWebhookConfigured()).isFalse();
            assertThat(paypal.isSettleable("USD")).isTrue();
            assertThat(paypal.isSettleable("VND")).isFalse();
        });
    }
}
