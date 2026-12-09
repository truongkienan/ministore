package com.ministore.common.web;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Every rpc in the protos is implemented, and every implementation is
 * registered with the gRPC server — TASK-162.
 *
 * ---------------------------------------------------------------------------
 * WHAT ContractShapeTest ALREADY COVERS, SO THIS DOES NOT.
 * ---------------------------------------------------------------------------
 * The contracts module pins the field numbers, types and repeated-ness of all
 * seven messages, their exact field COUNTS, both service names, and both full
 * method paths (`ministore.catalog.v1.ProductLookup/GetVariants` and
 * `ministore.inventory.v1.StockCheck/CheckAvailability`). The wire SHAPE of
 * this system's two gRPC edges is therefore already a deliberate decision.
 *
 * What nothing covered is whether anything SERVES it.
 *
 * ---------------------------------------------------------------------------
 * THE TWO WAYS A GRPC EDGE GOES SILENTLY UNSERVED.
 * ---------------------------------------------------------------------------
 * Both turn on the same property of generated code: `ProductLookupImplBase`
 * provides a concrete default for every rpc, and that default answers
 * UNIMPLEMENTED. So absence compiles.
 *
 * **1. An rpc with no override.** Add `rpc GetStock(...)` to a proto and the
 * server still builds — `ImplBase` has it covered. The first caller gets
 * UNIMPLEMENTED, which reads as a deployment or version-skew problem rather
 * than as a method nobody wrote.
 *
 * **2. An implementation that is a bean but not a gRPC service.** This is the
 * sharper one. `ProductLookupTest` and `StockCheckTest` both `@Autowired` the
 * service class and call its methods directly, so deleting `@GrpcService`
 * outright fails them loudly — no bean, no context. But **replacing it with a
 * plain `@Service` keeps the bean**: both suites stay green, every assertion
 * about the response still holds, and the method is registered with no server.
 * cart-service and order-service then get UNIMPLEMENTED over a channel that
 * connects fine.
 *
 * That is v11.98's `ListenerGateTest` shape exactly — twenty-five tests
 * calling a listener METHOD could not see that the listener was switched off,
 * because the gate is configuration and the tests are logic. Here the
 * registration is an annotation and the tests are logic, and nothing compared
 * them.
 *
 * Source text rather than reflection: `common` cannot see the other modules on
 * its test classpath, which is the reason RouteCoverageTest, ServicePortTest
 * and OutboxPairingTest all read files too.
 */
@DisplayName("every gRPC rpc is implemented and registered")
class GrpcRegistrationTest {

    /** Spring gRPC's stereotype. A plain @Service is a bean and NOT a service. */
    private static final String REGISTRATION = "@GrpcService";

    private static final Pattern IMPL_BASE =
        Pattern.compile("\\bclass\\s+(\\w+)\\s+extends\\s+[\\w.]*?(\\w+)ImplBase\\b");

    private static final Pattern RPC =
        Pattern.compile("\\brpc\\s+(\\w+)\\s*\\(");

    private static Path repositoryRoot() {
        return Path.of("").toAbsolutePath().getParent().getParent();
    }

    @Test
    @DisplayName("every gRPC service implementation carries @GrpcService")
    void everyImplementationIsRegisteredWithTheServer() throws IOException {
        Map<String, String> unregistered = new TreeMap<>();

        for (Path source : javaSources()) {
            String text = stripComments(Files.readString(source));
            Matcher implementation = IMPL_BASE.matcher(text);
            while (implementation.find()) {
                if (!text.contains(REGISTRATION)) {
                    unregistered.put(implementation.group(1), relative(source));
                }
            }
        }

        assertThat(unregistered)
            .as("""
                a class extending a generated *ImplBase without %s. If it is a bean \
                by some other stereotype the per-service tests still pass — they call \
                the methods directly — while the rpc is served by nothing and every \
                caller gets UNIMPLEMENTED.""", REGISTRATION)
            .isEmpty();
    }

    @Test
    @DisplayName("every rpc declared in a proto has an implementation")
    void everyRpcHasAnOverride() throws IOException {
        List<String> declared = new ArrayList<>();
        for (Path proto : protos()) {
            Matcher rpc = RPC.matcher(stripComments(Files.readString(proto)));
            while (rpc.find()) {
                declared.add(rpc.group(1));
            }
        }

        StringBuilder implementations = new StringBuilder();
        for (Path source : javaSources()) {
            String text = stripComments(Files.readString(source));
            if (IMPL_BASE.matcher(text).find()) {
                implementations.append(text);
            }
        }

        List<String> unimplemented = new ArrayList<>();
        for (String rpc : declared) {
            // Generated Java lower-cases the first letter: GetVariants -> getVariants.
            String method = Character.toLowerCase(rpc.charAt(0)) + rpc.substring(1);
            if (!implementations.toString().contains("void " + method + "(")) {
                unimplemented.add(rpc);
            }
        }

        assertThat(unimplemented)
            .as("""
                rpc declared in a proto with no override in any *ImplBase subclass. \
                ImplBase supplies a concrete default that answers UNIMPLEMENTED, so \
                this compiles and ships; the first caller carries the cost.""")
            .isEmpty();
    }

    @Test
    @DisplayName("the scans found their input")
    void theScansFoundTheirInput() throws IOException {
        // Both assertions above pass trivially on an empty scan: no
        // implementations found means none unregistered, and no rpc found
        // means none unimplemented. v11.97 is the standing example of a
        // probe reporting four clean verdicts having executed nothing.
        var implementations = new TreeSet<String>();
        for (Path source : javaSources()) {
            Matcher matcher = IMPL_BASE.matcher(stripComments(Files.readString(source)));
            while (matcher.find()) {
                implementations.add(matcher.group(1));
            }
        }
        assertThat(implementations)
            .as("gRPC service implementations found under services/*/src/main")
            .containsExactly("ProductLookupGrpcService", "StockCheckGrpcService");

        var rpcs = new TreeSet<String>();
        for (Path proto : protos()) {
            Matcher matcher = RPC.matcher(stripComments(Files.readString(proto)));
            while (matcher.find()) {
                rpcs.add(matcher.group(1));
            }
        }
        assertThat(rpcs)
            .as("rpc declarations found in the protos")
            .containsExactly("CheckAvailability", "GetVariants");
    }

    // --- plumbing ---

    private static List<Path> javaSources() throws IOException {
        try (Stream<Path> walk = Files.walk(repositoryRoot().resolve("services"))) {
            return walk
                .filter(Files::isRegularFile)
                .filter(path -> path.toString().endsWith(".java"))
                .filter(path -> {
                    String text = path.toString().replace('\\', '/');
                    return text.contains("/src/main/") && !text.contains("/target/");
                })
                .sorted()
                .toList();
        }
    }

    private static List<Path> protos() throws IOException {
        try (Stream<Path> walk = Files.walk(
                repositoryRoot().resolve("services/contracts/src/main/proto"))) {
            return walk
                .filter(Files::isRegularFile)
                .filter(path -> path.toString().endsWith(".proto"))
                .sorted()
                .toList();
        }
    }

    private static String relative(Path path) {
        return repositoryRoot().relativize(path).toString().replace('\\', '/');
    }

    private static String stripComments(String text) {
        return text
            .replaceAll("(?s)/\\*.*?\\*/", "")
            .replaceAll("//[^\\n]*", "");
    }
}
