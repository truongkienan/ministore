package com.ministore.common.address;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * That no client-facing DTO exposes an administrative code as a bare integer —
 * TASK-053.
 *
 * The codes are stored as INT and padded at the boundary, which is cheap and
 * needs no migration, but carries one standing risk: the next DTO someone adds
 * will expose `Integer wardCode` and silently serialize Ha Noi's ward 00001 as
 * 1. Nothing fails, no test notices, and a client round-tripping that value to
 * a carrier looks up a code that does not exist. This is the assertion that
 * turns that into a build failure.
 *
 * A SOURCE SCAN rather than reflection, for the same reason
 * KafkaTestIsolationTest is one: common must build before the services and has
 * none of them on its classpath, so it cannot load their classes. Surefire runs
 * with the module directory as the working directory, so `..` is the services
 * directory.
 *
 * ResolvedWardResponse is the one documented exception. It is consumed by
 * customer-service, not by a client, and customer-service stores the codes as
 * integers — padding there only to parse it back would be churn that buys
 * nothing.
 *
 * SCOPED TO `web/dto`, which is a structural distinction this codebase already
 * makes rather than one invented here: `web/dto` is a service's own API
 * surface, and `client/dto` holds types for DESERIALIZING another service's
 * responses. Only order-service has the latter, and its CustomerAddress
 * legitimately keeps `Integer wardCode` because it reads customer-service's
 * payload into an integer column. The first version of this test scanned every
 * `dto` directory and flagged exactly that file — a false positive that was
 * better fixed by narrowing the rule than by adding an allowlist entry which
 * would rot.
 *
 * AddressRequest is still exempt by name: it sits in `web/dto` because it is
 * part of customer-service's API, but it is INBOUND, and Jackson coerces
 * "00001" to 1 so a client may legitimately send either form.
 */
class CanonicalCodeExposureTest {

    private static final Path SERVICES = Path.of("..");

    /** `Integer code`, `Integer wardCode`, `Integer provinceCode` in any form. */
    private static final Pattern BARE_INTEGER_CODE = Pattern.compile(
        "\\bInteger\\s+(code|wardCode|provinceCode)\\b");

    /** Internal service-to-service, or inbound, where the integer is correct. */
    private static final List<String> EXEMPT = List.of(
        "ResolvedWardResponse.java",
        "AddressRequest.java");

    /**
     * `.../web/dto/Foo.java` only. `client/dto` holds inbound types for reading
     * another service's responses, where the integer is the right thing to
     * deserialize into.
     */
    private static boolean isWebDto(Path source) {
        Path dto = source.getParent();
        return dto != null
            && dto.getFileName().toString().equals("dto")
            && dto.getParent() != null
            && dto.getParent().getFileName().toString().equals("web");
    }

    @Test
    void clientFacingDtosExposeCodesAsCanonicalStrings() throws IOException {
        List<String> offenders = new ArrayList<>();
        int scanned = 0;

        try (Stream<Path> dirs = Files.list(SERVICES)) {
            for (Path service : dirs.filter(Files::isDirectory).toList()) {
                Path main = service.resolve("src/main/java");
                if (!Files.isDirectory(main)) {
                    continue;
                }
                try (Stream<Path> sources = Files.walk(main)) {
                    for (Path f : sources
                        .filter(p -> p.toString().endsWith(".java"))
                        .filter(CanonicalCodeExposureTest::isWebDto)
                        .toList()) {

                        if (EXEMPT.contains(f.getFileName().toString())) {
                            continue;
                        }
                        scanned++;
                        if (BARE_INTEGER_CODE.matcher(Files.readString(f)).find()) {
                            offenders.add(service.getFileName() + "/" + f.getFileName());
                        }
                    }
                }
            }
        }

        assertThat(scanned)
            .as("DTO files scanned — zero means the scan is broken, not that the "
                + "repository is clean")
            .isPositive();

        assertThat(offenders)
            .as("these DTOs expose an administrative code as a bare integer, so a "
                + "five-digit ward code serializes as 1; pad it with "
                + "AdministrativeCode")
            .isEmpty();
    }
}
