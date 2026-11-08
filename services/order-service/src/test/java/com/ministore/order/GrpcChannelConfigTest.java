package com.ministore.order;

import io.grpc.ManagedChannel;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.ssl.SslAutoConfiguration;
import org.springframework.boot.grpc.client.autoconfigure.CompositeChannelFactoryAutoConfiguration;
import org.springframework.boot.grpc.client.autoconfigure.GrpcClientAutoConfiguration;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.grpc.client.GrpcChannelFactory;
import org.yaml.snakeyaml.Yaml;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * That the gRPC channel names GrpcClientConfig asks for actually resolve to the
 * targets application.yml declares — TASK-201. Deliberately identical to
 * cart-service's copy of this test; both services call the same two upstreams
 * through the same mechanism.
 *
 * THE DEFECT THIS GUARDS IS A PROPERTY RENAME. Boot publishes the map as
 * `spring.grpc.client.channel` (singular); spelled `channels`, it binds empty
 * and nothing complains. GrpcClientConfig then calls createChannel("catalog")
 * at BEAN CREATION TIME and that still succeeds, because
 * PropertiesVirtualTargets falls through to treating the name itself as the
 * target. The result is a channel whose authority is literally "catalog":
 * startup is clean, and the first real RPC dies on
 * UnknownHostException: catalog.
 *
 * So the binding cannot be checked by starting the service. It has to be
 * checked by resolving a name and looking at where it points.
 *
 * Verified against the resolved jars rather than assumed.
 * PropertiesVirtualTargets.getTarget looks the name up in the map, resolves
 * placeholders, then strips the scheme and slashes — so
 * static://localhost:9094 becomes localhost:9094. Miss the map and the same
 * method returns the bare name. Those are the pass and fail states below.
 *
 * LOADS THE PRODUCTION FILE BY PATH rather than extending
 * AbstractIntegrationTest, for two reasons. First, it needs NO DOCKER AND NO
 * DATABASE: only SSL and the two gRPC client auto-configurations are
 * registered, all gated on @ConditionalOnClass alone, and placeholders in
 * properties nothing binds are never resolved — so the class runs in about a
 * second while every other test in this service waits on Testcontainers.
 * Second, it is immune to shadowing. order-service happens to have no
 * src/test/resources/application.yml today, so @SpringBootTest would load the
 * production file; cart-service has one, and a test yml SHADOWS the main one —
 * same filename, test classpath first — which is why its @SpringBootTest
 * equivalent would read authority "catalog" whether or not production is
 * correct. Adding a test yml here later must not quietly hollow this test out.
 * spring.config.location replaces the default locations, so the file under test
 * is the only one read.
 *
 * ManagedChannelBuilder.build() does not open a socket either — a channel
 * connects lazily on its first call — so reading authority() needs no server.
 *
 * The expected ports are stable: infra/.env sets CATALOG_GRPC_PORT and
 * INVENTORY_GRPC_PORT to the same 9094/9095 the yml defaults to, so these hold
 * whether or not the environment is sourced.
 */
class GrpcChannelConfigTest {

    private static final String PRODUCTION_YML = "src/main/resources/application.yml";

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
        .withInitializer(new ConfigDataApplicationContextInitializer())
        .withPropertyValues("spring.config.location=file:" + PRODUCTION_YML)
        .withConfiguration(AutoConfigurations.of(
            SslAutoConfiguration.class,
            GrpcClientAutoConfiguration.class,
            CompositeChannelFactoryAutoConfiguration.class));

    /**
     * Resolves a channel name through the real factory and asserts where it
     * points. A renamed property does not fail here with a binding error — it
     * fails with the authority being the name itself.
     */
    private void assertResolves(String channelName, String expectedAuthority) {
        runner.run(context -> {
            GrpcChannelFactory channels = context.getBean(GrpcChannelFactory.class);
            ManagedChannel channel = channels.createChannel(channelName);
            try {
                assertThat(channel.authority())
                    .as("authority \"%s\" means the channel map did not bind, and the "
                        + "first RPC would fail with UnknownHostException", channelName)
                    .isEqualTo(expectedAuthority);
            } finally {
                channel.shutdownNow();
            }
        });
    }

    @Test
    void catalogResolvesToItsConfiguredTargetRatherThanToItsOwnName() {
        assertResolves("catalog", "localhost:9094");
    }

    @Test
    void inventoryResolvesToItsConfiguredTargetRatherThanToItsOwnName() {
        assertResolves("inventory", "localhost:9095");
    }

    /**
     * The same defect stated as a literal fact about the file, kept alongside
     * the two above because it names the cause. They fail together; this one
     * says why in the failure message rather than leaving an authority
     * mismatch to be interpreted.
     */
    @Test
    void theChannelMapIsSingularAsBootPublishesIt() throws Exception {
        Map<String, Object> client;
        try (var in = Files.newInputStream(Path.of(PRODUCTION_YML))) {
            Map<String, Object> root = new Yaml().load(in);
            client = section(section(section(root, "spring"), "grpc"), "client");
        }

        assertThat(client)
            .as("spring.grpc.client.channel — Boot binds the singular key")
            .containsKey("channel");

        assertThat(client)
            .as("`channels` is not a key Boot reads; it binds nothing and leaves "
                + "every channel pointing at its own name")
            .doesNotContainKey("channels");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> section(Map<String, Object> parent, String key) {
        Object value = parent.get(key);
        return value instanceof Map ? (Map<String, Object>) value : Map.of();
    }
}
