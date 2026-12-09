package com.ministore.order;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import java.util.UUID;

/**
 * order-service's test scaffolding, TASK-091.
 *
 * Real PostgreSQL via Testcontainers, so Flyway's V1 actually applies and the
 * CHECK constraints are the real ones. TASK-090's probe exercised them by hand;
 * from here the suite does it.
 *
 * TWO key pairs, which no other service's base class needs. order-service serves
 * both account domains (Change Log v8.9), so two decoders exist and each needs a
 * readable PEM or its bean fails and no context starts at all — even for tests
 * that only ever present a customer token.
 *
 * One container for the whole JVM, started here and never stopped. @Container
 * would stop it after each class while Spring caches the context across classes,
 * leaving the next one with a pool pointing at a dead container — a defect this
 * project has already hit.
 */
@SpringBootTest
public abstract class AbstractIntegrationTest {

    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");

    static {
        POSTGRES.start();
    }

    /**
     * The issuers and audiences, as CONSTANTS rather than literals repeated at
     * the registry and again in a test. TASK-096 Stage D mints real tokens that
     * the real decoder must accept, so a token minted with a different literal
     * than the decoder was configured with fails as an invalid issuer — which
     * looks exactly like the authorisation defect the test is hunting.
     */
    protected static final String CUSTOMER_ISSUER = "https://auth.ministore.test/customer";
    protected static final String CUSTOMER_AUDIENCE = "ministore-client";
    protected static final String INTERNAL_ISSUER = "https://auth.ministore.test/internal";
    protected static final String INTERNAL_AUDIENCE = "ministore-dashboard";

    private static Path customerKeyPath;
    private static Path internalKeyPath;

    /**
     * The PRIVATE halves, retained — they used to be discarded the moment the
     * public PEM was written.
     *
     * That discard is why no test in this project had ever exercised a real
     * token. SecurityMockMvcRequestPostProcessors.jwt() installs an
     * already-authenticated JwtAuthenticationToken and never calls the decoder,
     * so a suite built on it cannot tell a working signature check from an
     * absent one. Change Log v9.0 deferred "a token valid for one chain is
     * rejected by the other" to TASK-096 for that reason: the claim is not
     * testable without these.
     */
    private static KeyPair customerKeyPair;
    private static KeyPair internalKeyPair;

    @Autowired
    protected JdbcTemplate jdbc;

    @Autowired
    private org.springframework.core.env.Environment environment;

    /**
     * That this test class pinned the broker — TASK-202 follow-up.
     *
     * order-service is the only service that pins
     * spring.kafka.bootstrap-servers PER TEST CLASS rather than in a test yml,
     * for the reason the @DynamicPropertySource comment below gives: a value
     * registered there cannot be overridden by a subclass, and OutboxRelayTest
     * must override it to reach its embedded broker. Thirteen classes carry the
     * annotation and one wrong omission would be invisible.
     *
     * KafkaTestIsolationTest in common CANNOT catch that. It asks whether a
     * service pins the broker ANYWHERE, so a single pinned class satisfies it
     * for the whole module — the known limitation recorded in v11.2. This
     * assertion closes it from the other end.
     *
     * ASSERTS THE RESOLVED VALUE, not the presence of an annotation, which is
     * what makes it indifferent to how the pin arrives: @TestPropertySource,
     * @DynamicPropertySource, or a test yml added later all satisfy it. And it
     * still lets OutboxRelayTest through, because an embedded broker binds a
     * random high port and is never 9092.
     *
     * The failure this prevents is not hypothetical. On 2026-11-09 two other
     * services' suites were found talking to the development broker —
     * customer-auth published FIVE REAL EVENTS into it and cart-service joined
     * a production consumer group — because nothing asserted where their tests
     * pointed. See Change Log v11.2.
     */
    @BeforeEach
    void theBrokerMustNotBeTheDevelopmentOne() {
        String brokers = environment.getProperty("spring.kafka.bootstrap-servers", "");

        org.assertj.core.api.Assertions.assertThat(brokers)
            .as("%s resolved spring.kafka.bootstrap-servers to '%s'. This class did "
                    + "not pin it, so it fell back to the main application.yml and is "
                    + "pointed at the DEVELOPMENT BROKER. Add the @TestPropertySource "
                    + "entry the other classes in this module carry: "
                    + "\"spring.kafka.bootstrap-servers=localhost:1\".",
                getClass().getSimpleName(), brokers)
            .doesNotContain("9092");
    }
    /**
     * Generated per run rather than committed, because .gitignore excludes
     * *.pem: a committed test key would be invisible to git and absent in CI.
     */
    @DynamicPropertySource
    static void tokenKeys(DynamicPropertyRegistry registry) throws Exception {
        if (customerKeyPath == null) {
            customerKeyPair = generate();
            internalKeyPair = generate();
            customerKeyPath = writePublicKeyPem(customerKeyPair);
            internalKeyPath = writePublicKeyPem(internalKeyPair);
        }

        registry.add("ministore.customer-token.issuer", () -> CUSTOMER_ISSUER);
        registry.add("ministore.customer-token.audience", () -> CUSTOMER_AUDIENCE);
        registry.add("ministore.customer-token.public-key-path", () -> customerKeyPath.toString());

        // A DIFFERENT pair, deliberately. Using one for both would make every
        // test pass while the cryptographic separation between the two account
        // domains was broken.
        registry.add("ministore.internal-token.issuer", () -> INTERNAL_ISSUER);
        registry.add("ministore.internal-token.audience", () -> INTERNAL_AUDIENCE);
        registry.add("ministore.internal-token.service-audience", () -> "ministore-internal");
        registry.add("ministore.internal-token.public-key-path", () -> internalKeyPath.toString());

        // Never used: both gRPC stubs are replaced by mocks, and no test opens a
        // channel. Present because GrpcClientConfig builds them eagerly and
        // ServiceTokenProperties must bind to something.
        registry.add("ministore.service-token.base-url", () -> "http://localhost:1");
        registry.add("ministore.service-token.client-id", () -> "order-service");
        registry.add("ministore.service-token.client-secret", () -> "not-used-in-tests");
        registry.add("ministore.service-token.renew-before", () -> "PT1M");

        // Port 1, so an accidental real call fails immediately rather than
        // reaching a service that happens to be running on the developer's
        // machine and quietly making the test pass for the wrong reason.
        registry.add("ministore.upstream.cart-base-url", () -> "http://localhost:1");
        registry.add("ministore.upstream.customer-base-url", () -> "http://localhost:1");
        registry.add("ministore.upstream.timeout", () -> "PT3S");

        // Kafka must NOT reach for a broker during a test context start.
        //
        // admin.auto-create=false is the load-bearing one: KafkaConfig declares
        // a NewTopic bean, and KafkaAdmin would otherwise try to create the
        // topic at startup and block until it gave up — turning every test in
        // this module slow or red for a reason that has nothing to do with the
        // test.
        //
        // bootstrap-servers and ministore.outbox.relay.enabled are deliberately
        // NOT set here, and that is the point rather than an omission.
        // @DynamicPropertySource registers ahead of @TestPropertySource, so a
        // value set in this method cannot be overridden by a subclass — which
        // silently left OutboxRelayTest's relay disabled and pointed at a dead
        // port while its @TestPropertySource appeared to say otherwise. Both are
        // set per test class instead.
        registry.add("spring.kafka.admin.auto-create", () -> "false");
        registry.add("spring.kafka.listener.auto-startup", () -> "false");
        registry.add("ministore.outbox.poll-interval-ms", () -> "200");
    }

    /**
     * Children first: order_items and order_status_history reference orders.
     *
     * The container is shared across classes, so without this a class inherits
     * whatever the previous one left — and which class runs first is not
     * something to depend on. order_number_sequence is included because a stale
     * row would make a test asserting MS-…-0001 fail depending on what ran
     * before it.
     */
    @BeforeEach
    void resetOrderTables() {
        jdbc.update("DELETE FROM order_items");
        jdbc.update("DELETE FROM order_status_history");
        jdbc.update("DELETE FROM outbox_events");
        jdbc.update("DELETE FROM orders");
        jdbc.update("DELETE FROM order_number_sequence");
    }

    // ------------------------------------------------- real tokens, TASK-096 D

    /**
     * A genuinely signed customer token, for the Authorization header.
     *
     * Unlike jwt(), this goes through customerJwtDecoder — signature, issuer,
     * audience and expiry all checked. That is the only way to show that the
     * same token is accepted on one chain and refused by the other, because the
     * refusal happens at the SIGNATURE and jwt() never produces one.
     */
    protected static String customerToken(UUID subject) throws Exception {
        return sign(customerKeyPair, CUSTOMER_ISSUER, CUSTOMER_AUDIENCE,
            subject, null, List.of());
    }

    /**
     * A signed internal access token carrying `perms`.
     *
     * typ=access on purpose: JwtDecoderConfig's converter reads authorities from
     * `perms` only when typ is access, from `scope` only when it is service, and
     * from nothing otherwise. A token with permissions and no typ therefore
     * grants NOTHING, which is worth a test of its own.
     */
    protected static String internalToken(UUID subject, String... perms) throws Exception {
        return sign(internalKeyPair, INTERNAL_ISSUER, INTERNAL_AUDIENCE,
            subject, "access", List.of(perms));
    }

    /** An internal token with a typ the converter maps no authorities for. */
    protected static String internalTokenWithoutTyp(UUID subject, String... perms)
        throws Exception {
        return sign(internalKeyPair, INTERNAL_ISSUER, INTERNAL_AUDIENCE,
            subject, null, List.of(perms));
    }

    // ------------------------------------------------ bad tokens, TASK-161

    /**
     * The TRUSTED key pairs, so a test can mint a token whose signature this
     * service verifies and which is then refused for another reason — TASK-161.
     *
     * The three helpers above fix the issuer, the audience and a 300-second
     * expiry, which is right for every test that wants a working token and
     * leaves the negative cases inexpressible. Generating a foreign pair inside
     * the test cannot stand in: such a token fails at the SIGNATURE, so the
     * claim under test is never reached and an expiry test would pass without
     * the expiry validator existing at all.
     *
     * Exposed rather than wrapped in six more helpers because the interesting
     * axis differs per failure mode. Nothing outside a negative-path test has a
     * reason to touch them.
     */
    protected static KeyPair customerTokenKeyPair() {
        return customerKeyPair;
    }

    /** The internal issuer's pair — a DIFFERENT one; see tokenKeys above. */
    protected static KeyPair internalTokenKeyPair() {
        return internalKeyPair;
    }

    /**
     * A token with full control of key, issuer, audience and expiry.
     *
     * typ=access throughout, and that is deliberate rather than incidental: typ
     * decides which claim authorities are read from and plays no part in
     * DECODING, so leaving it out would turn a decoder refusal (401) into a
     * successful decode with no authorities (403) and confuse what each case
     * here proves.
     *
     * issuedAt is derived rather than taken, because a token claiming to be
     * issued after it expired is a different defect from an expired one and
     * NimbusJwtDecoder would be entitled to reject it for that instead.
     */
    protected static String mintToken(KeyPair pair,
                                      String issuer,
                                      String audience,
                                      Instant expiresAt) throws Exception {
        Instant now = Instant.now();
        Instant issuedAt = expiresAt.isBefore(now) ? expiresAt.minusSeconds(60) : now;

        JWTClaimsSet claims = new JWTClaimsSet.Builder()
            .subject(UUID.randomUUID().toString())
            .issuer(issuer)
            .audience(audience)
            .issueTime(Date.from(issuedAt))
            .expirationTime(Date.from(expiresAt))
            .claim("typ", "access")
            .build();

        SignedJWT jwt = new SignedJWT(
            new JWSHeader.Builder(JWSAlgorithm.RS256).build(), claims);
        jwt.sign(new RSASSASigner(pair.getPrivate()));
        return jwt.serialize();
    }

    private static String sign(KeyPair pair,
                               String issuer,
                               String audience,
                               UUID subject,
                               String typ,
                               List<String> perms) throws Exception {
        Instant now = Instant.now();

        JWTClaimsSet.Builder claims = new JWTClaimsSet.Builder()
            .subject(subject.toString())
            .issuer(issuer)
            .audience(audience)
            .issueTime(Date.from(now))
            .expirationTime(Date.from(now.plusSeconds(300)));

        if (typ != null) {
            claims.claim("typ", typ);
        }
        if (!perms.isEmpty()) {
            claims.claim("perms", perms);
        }

        SignedJWT jwt = new SignedJWT(
            new JWSHeader.Builder(JWSAlgorithm.RS256).build(), claims.build());
        jwt.sign(new RSASSASigner(pair.getPrivate()));
        return jwt.serialize();
    }

    private static KeyPair generate() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        return generator.generateKeyPair();
    }

    private static Path writePublicKeyPem(KeyPair pair) throws IOException {
        String body = Base64.getMimeEncoder(64, System.lineSeparator().getBytes())
            .encodeToString(pair.getPublic().getEncoded());

        String pem = "-----BEGIN PUBLIC KEY-----" + System.lineSeparator()
            + body + System.lineSeparator()
            + "-----END PUBLIC KEY-----" + System.lineSeparator();

        Path file = Files.createTempFile("order-test-public", ".pem");
        file.toFile().deleteOnExit();
        Files.writeString(file, pem);
        return file;
    }
}
