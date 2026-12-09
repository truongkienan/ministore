package com.ministore.common.web;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The REST contract between the two Angular apps and the services — TASK-162.
 *
 * ---------------------------------------------------------------------------
 * THE FAILURE THIS CATCHES IS SILENT ON BOTH SIDES.
 * ---------------------------------------------------------------------------
 * Rename a field on a response DTO and everything still compiles. Java has no
 * idea the browser existed; TypeScript types the response body from a
 * declaration it was handed, not from the wire, so `order.placedAt` keeps its
 * type and becomes `undefined` at runtime. Nothing throws. The page renders a
 * blank cell, or "Invalid Date", or silently drops a row — and the service's
 * own MockMvc tests stay green, because they assert the JSON the service
 * produces, which is exactly the thing that changed.
 *
 * So the direction of the assertion matters: **every field the TypeScript
 * declares must exist on the Java DTO.** The converse is deliberately NOT
 * asserted — a Java field no client reads is ordinary, and demanding the two
 * match exactly would make adding a field a two-repository change for no
 * reason. A TypeScript field with no Java counterpart is the bug, because it
 * can only ever read undefined.
 *
 * ---------------------------------------------------------------------------
 * WHY THIS IS A JAVA TEST AND NOT AN ANGULAR SPEC.
 * ---------------------------------------------------------------------------
 * **An Angular spec cannot see the Java side of the contract**, which is the
 * durable half of the reason: the DTOs are not on its module graph, and jsdom
 * has no access to `services/`. That alone decides it, and it stays true
 * whatever CI learns to run.
 *
 * The contingent half, true as of TASK-162: TASK-162 asks that a breaking
 * change "fails a build rather than a page", and **neither Angular suite is
 * run by Maven or by CI yet** — see docs/testing.md. TASK-163 is the task that
 * changes that, and it does not move this test, because the first reason is
 * unaffected.
 *
 * This is also the same reasoning that puts RouteCoverageTest, ServicePortTest
 * and OutboxPairingTest where they are: the property belongs to no single
 * module, and `common` is the module every other one builds after.
 *
 * Source text rather than reflection, for the reason those tests record:
 * `common` cannot see the other modules on its test classpath, and it
 * certainly cannot see TypeScript.
 *
 * ---------------------------------------------------------------------------
 * THE PREMISE, WHICH IS ASSERTED RATHER THAN ASSUMED.
 * ---------------------------------------------------------------------------
 * Comparing names is only sound because **a record component name IS the JSON
 * key here**: no `@JsonProperty`, `@JsonAlias`, `@JsonNaming`, `@JsonGetter`,
 * `@JsonSetter`, `@JsonUnwrapped` or `@JsonAnyGetter` appears in any service's
 * `src/main`, and no property-naming strategy is configured anywhere. Add one
 * and every comparison below silently compares the wrong things — so
 * {@link #noAnnotationRenamesAJsonKey()} fails instead, loudly, naming the file.
 *
 * Three Jackson annotations ARE present and none renames a key:
 * `@JsonIgnoreProperties` (tolerates unknown incoming keys), `@JsonRawValue`
 * (emits a String as raw JSON — it changes the TYPE, not the name, which is
 * why this test compares names only) and `@JsonInclude` (omits nulls).
 *
 * ---------------------------------------------------------------------------
 * WHY THE PAIRING IS A LIST AND NOT A NAMING RULE.
 * ---------------------------------------------------------------------------
 * The convention is nearly `X` to `XResponse`, and 26 of the 34 entry points
 * follow it — but two collisions make inference unsafe, and both are real:
 *
 *  - **`CustomerAddress` exists in two services with different shapes.**
 *    customer-service's `AddressResponse` is the producer;
 *    order-service's `client/dto/CustomerAddress` is a CONSUMER copy of it.
 *    A rule keyed on the simple name picks the consumer and compares a copy
 *    against a copy, which can agree while both are wrong.
 *  - **inventory-service has both `MovementResponse` and
 *    `MovementRecordResponse`.** The dashboard reads the second one.
 *
 * Hence service-qualified keys, and hence a list. Every line is a fact about
 * which endpoint feeds which screen.
 */
@DisplayName("the Angular apps and the services agree on every field name")
class RestContractTest {

    private static Path repositoryRoot() {
        return Path.of("").toAbsolutePath().getParent().getParent();
    }

    /**
     * TypeScript interface name to `service:JavaRecord`.
     *
     * The 37 types that appear as the type argument of an HTTP call, plus the
     * 14 reached only through a payload field — a rename inside
     * `OrderResponse.lines[]` breaks exactly as silently as one at the top
     * level. {@link #everyWireTypeTheAngularAppsReadIsPaired()} computes that
     * closure from the source and fails if anything in it is missing here, so
     * a new endpoint cannot arrive unpaired.
     *
     * `Variant` and `ProductVariant` are the same shape under two names — the
     * client's and the dashboard's — and both map to the one producer.
     */
    private static final Map<String, String> PAIRS = Map.ofEntries(
        Map.entry("AuditEntry", "internal-identity-service:AuditLogResponse"),
        Map.entry("AuditPage", "internal-identity-service:AuditLogPage"),
        Map.entry("CaptureResult", "payment-service:CaptureResponse"),
        Map.entry("CartLine", "cart-service:CartLineResponse"),
        Map.entry("CartResponse", "cart-service:CartResponse"),
        Map.entry("Category", "catalog-service:CategoryResponse"),
        Map.entry("CategoryNode", "catalog-service:CategoryTreeNode"),
        Map.entry("CategoryRef", "catalog-service:CategoryRefResponse"),
        Map.entry("CheckoutQuote", "order-service:CheckoutQuoteResponse"),
        Map.entry("Country", "address-service:CountryResponse"),
        Map.entry("CustomerAddress", "customer-service:AddressResponse"),
        Map.entry("CustomerNotification", "notification-service:NotificationResponse"),
        Map.entry("CustomerProfile", "customer-service:CustomerProfileResponse"),
        Map.entry("CustomerRegistrationResponse", "customer-auth-service:RegisterCustomerResponse"),
        Map.entry("CustomerSummary", "customer-service:InternalCustomerSummaryResponse"),
        Map.entry("CustomerTokenResponse", "customer-auth-service:LoginResponse"),
        Map.entry("DailyOrderCount", "order-service:DailyOrderCount"),
        Map.entry("InternalLoginResponse", "internal-identity-service:InternalLoginResponse"),
        Map.entry("InternalUser", "internal-identity-service:InternalUserResponse"),
        Map.entry("Marked", "notification-service:MarkedResponse"),
        Map.entry("Movement", "inventory-service:MovementRecordResponse"),
        Map.entry("OrderDetail", "order-service:InternalOrderDetailResponse"),
        Map.entry("OrderLine", "order-service:QuotedLineResponse"),
        Map.entry("OrderResponse", "order-service:OrderResponse"),
        Map.entry("OrderStats", "order-service:InternalOrderStatsResponse"),
        Map.entry("OrderSummary", "order-service:InternalOrderSummaryResponse"),
        Map.entry("OrderTracking", "order-service:OrderTrackingResponse"),
        Map.entry("Page", "common:PageResponse"),
        Map.entry("PageResponse", "common:PageResponse"),
        Map.entry("PayPalApproval", "payment-service:ApprovalResponse"),
        Map.entry("Permission", "internal-identity-service:PermissionResponse"),
        Map.entry("Product", "catalog-service:ProductResponse"),
        Map.entry("ProductImage", "catalog-service:ImageResponse"),
        Map.entry("ProductSummary", "catalog-service:ProductSummaryResponse"),
        Map.entry("ProductVariant", "catalog-service:VariantResponse"),
        Map.entry("Province", "address-service:ProvinceResponse"),
        Map.entry("QuoteAddress", "order-service:ShippingAddressResponse"),
        Map.entry("QuoteLine", "order-service:QuotedLineResponse"),
        Map.entry("Role", "internal-identity-service:RoleResponse"),
        Map.entry("ShippingAddress", "order-service:ShippingAddressResponse"),
        Map.entry("ShopProduct", "catalog-service:ShopProductResponse"),
        Map.entry("ShopProductCard", "catalog-service:ShopProductCardResponse"),
        Map.entry("StatusHistoryEntry", "order-service:InternalStatusHistoryResponse"),
        Map.entry("StockRow", "inventory-service:StockResponse"),
        Map.entry("TrackingEvent", "order-service:TrackingEventResponse"),
        Map.entry("Unit", "catalog-service:UnitResponse"),
        Map.entry("UnreadCount", "notification-service:UnreadCountResponse"),
        Map.entry("Variant", "catalog-service:VariantResponse"),
        Map.entry("Ward", "address-service:WardResponse"),
        Map.entry("WishlistLine", "cart-service:WishlistLineResponse"),
        Map.entry("WishlistResponse", "cart-service:WishlistResponse")
    );

    /**
     * The same contract, Java to Java — order-service reads two other services'
     * REST responses through hand-written records under `client/dto`.
     *
     * This is the identical failure mode one layer in, and it has been inside
     * the backend all along where CI could always have caught it: all four
     * carry `@JsonIgnoreProperties(ignoreUnknown = true)`, so an ADDED
     * producer field is correctly ignored — and a RENAMED or REMOVED one
     * arrives as null with nothing raised.
     */
    private static final Map<String, String> JAVA_CONSUMERS = Map.of(
        "order-service:CartLine", "cart-service:CartLineResponse",
        "order-service:CartSnapshot", "cart-service:CartResponse",
        "order-service:CustomerAddress", "customer-service:AddressResponse",
        "order-service:CustomerProfile", "customer-service:CustomerProfileResponse"
    );

    /** Annotations that would make a record component name differ from its JSON key. */
    private static final List<String> RENAMING_ANNOTATIONS = List.of(
        "JsonProperty", "JsonAlias", "JsonNaming", "JsonGetter",
        "JsonSetter", "JsonUnwrapped", "JsonAnyGetter");

    // --- the tests ---

    @Test
    @DisplayName("every type the Angular apps read off the wire is paired with a Java DTO")
    void everyWireTypeTheAngularAppsReadIsPaired() throws IOException {
        Set<String> closure = wireTypeClosure();

        assertThat(closure)
            .as("""
                a type the Angular apps read from an HTTP response, with no Java DTO \
                paired to it in PAIRS. Add the entry — the pairing is what makes the \
                field comparison possible, so an unpaired type is unchecked.""")
            .allSatisfy(type -> assertThat(PAIRS).containsKey(type));
    }

    @Test
    @DisplayName("every field the TypeScript declares exists on the Java DTO")
    void everyAngularFieldExistsOnItsJavaDto() throws IOException {
        Map<String, Set<String>> ts = typescriptInterfaces();
        Map<String, Set<String>> java = javaRecords();
        Map<String, Set<String>> missing = new TreeMap<>();

        PAIRS.forEach((tsName, javaKey) -> {
            Set<String> declared = ts.get(tsName);
            Set<String> available = java.get(javaKey);
            assertThat(declared).as("TypeScript interface %s", tsName).isNotNull();
            assertThat(available).as("Java record %s", javaKey).isNotNull();

            Set<String> absent = new TreeSet<>(declared);
            absent.removeAll(available);
            if (!absent.isEmpty()) {
                missing.put(tsName + " -> " + javaKey, absent);
            }
        });

        assertThat(missing)
            .as("""
                fields the TypeScript reads that the Java DTO does not produce. Each \
                one deserialises to undefined at runtime with nothing raised: no \
                exception, no failing service test, just an empty cell on a page.""")
            .isEmpty();
    }

    @Test
    @DisplayName("every field a Java client DTO declares exists on the producer's DTO")
    void everyJavaConsumerFieldExistsOnItsProducerDto() throws IOException {
        Map<String, Set<String>> java = javaRecords();
        Map<String, Set<String>> missing = new TreeMap<>();

        JAVA_CONSUMERS.forEach((consumerKey, producerKey) -> {
            Set<String> consumer = java.get(consumerKey);
            Set<String> producer = java.get(producerKey);
            assertThat(consumer).as("consumer record %s", consumerKey).isNotNull();
            assertThat(producer).as("producer record %s", producerKey).isNotNull();

            Set<String> absent = new TreeSet<>(consumer);
            absent.removeAll(producer);
            if (!absent.isEmpty()) {
                missing.put(consumerKey + " -> " + producerKey, absent);
            }
        });

        assertThat(missing)
            .as("""
                fields a service reads from another service's REST response that the \
                producer does not send. @JsonIgnoreProperties makes this silent: the \
                component binds to null and the caller carries on.""")
            .isEmpty();
    }

    @Test
    @DisplayName("no annotation or naming strategy renames a JSON key")
    void noAnnotationRenamesAJsonKey() throws IOException {
        Map<String, List<String>> found = new TreeMap<>();

        for (Path source : sources("services", ".java")) {
            String path = source.toString().replace('\\', '/');
            if (!path.contains("/src/main/")) {
                continue;
            }
            String text = stripComments(Files.readString(source));
            for (String annotation : RENAMING_ANNOTATIONS) {
                if (text.contains("@" + annotation)) {
                    found.computeIfAbsent(annotation, key -> new ArrayList<>())
                        .add(relative(source));
                }
            }
            if (text.contains("PropertyNamingStrategy")) {
                found.computeIfAbsent("PropertyNamingStrategy", key -> new ArrayList<>())
                    .add(relative(source));
            }
        }

        for (Path yaml : sources("services", ".yml")) {
            if (Files.readString(yaml).contains("property-naming-strategy")) {
                found.computeIfAbsent("property-naming-strategy", key -> new ArrayList<>())
                    .add(relative(yaml));
            }
        }

        assertThat(found)
            .as("""
                this whole test compares a record component name against a JSON key \
                and is only sound while they are the same string. Any of these makes \
                them differ, and then every comparison above passes while checking \
                nothing. If one of these is genuinely wanted, this test has to learn \
                to read it — do not delete the assertion.""")
            .isEmpty();
    }

    @Test
    @DisplayName("the scans found their input")
    void theScansFoundTheirInput() throws IOException {
        // Every scan below silently reports success on an empty result: no
        // interfaces parsed means no fields to miss. v11.97 is the standing
        // example — four probe verdicts were worthless because Maven never ran.
        assertThat(javaRecords())
            .as("Java records parsed from services/*/src/main")
            .hasSizeGreaterThanOrEqualTo(120);
        assertThat(typescriptInterfaces())
            .as("TypeScript interfaces parsed from frontend/*/src")
            .hasSizeGreaterThanOrEqualTo(70);
        assertThat(wireTypeClosure())
            .as("types reachable from an HTTP call in the Angular apps")
            .hasSizeGreaterThanOrEqualTo(45);
        assertThat(PAIRS.keySet())
            .as("the pairing covers the closure with nothing left over")
            .containsAll(wireTypeClosure());
    }

    // --- scanning ---

    private static final Pattern RECORD =
        Pattern.compile("\\brecord\\s+(\\w+)\\s*(?:<[^<>]*>)?\\s*\\(");

    private static final Pattern INTERFACE =
        Pattern.compile("\\binterface\\s+(\\w+)[^{]*\\{");

    private static final Pattern PROPERTY =
        Pattern.compile("(?m)^\\s*(?:readonly\\s+)?([A-Za-z_]\\w*)\\s*\\??\\s*:");

    /**
     * Angular's HTTP calls, anchored on the `.` of `http.get` so an `import
     * { httpResource }` line is not mistaken for a call. `httpResource` is
     * matched bare because it is called as a free function.
     */
    private static final Pattern HTTP_CALL = Pattern.compile(
        "(?:\\.(?:get|post|put|patch|delete)|\\bhttpResource)\\s*<\\s*([^<>]+(?:<[^<>]*>)?[^<>]*)\\s*>");

    private static final Pattern TYPE_NAME = Pattern.compile("\\b([A-Z]\\w*)");

    /** `service:RecordName` to its component names. */
    private static Map<String, Set<String>> javaRecords() throws IOException {
        Map<String, Set<String>> records = new LinkedHashMap<>();

        for (Path source : sources("services", ".java")) {
            String path = source.toString().replace('\\', '/');
            if (!path.contains("/src/main/")) {
                continue;
            }
            String service = path.split("/services/")[1].split("/")[0];
            String text = stripComments(Files.readString(source));

            Matcher matcher = RECORD.matcher(text);
            while (matcher.find()) {
                int open = text.indexOf('(', matcher.end() - 1);
                String header = balanced(text, open, '(', ')');
                // Annotations first — @JsonProperty is absent (asserted above),
                // but @NotNull, @Valid and @Positive are everywhere.
                header = header.replaceAll("@\\w+(\\([^()]*(\\([^()]*\\))?[^()]*\\))?", "");
                header = header.replaceAll("<[^<>]*(<[^<>]*>)?[^<>]*>", "");

                Set<String> components = new TreeSet<>();
                for (String component : header.split(",")) {
                    String[] words = component.trim().split("\\s+");
                    if (words.length >= 2) {
                        components.add(words[words.length - 1]);
                    }
                }
                records.putIfAbsent(service + ":" + matcher.group(1), components);
            }
        }
        return records;
    }

    /**
     * Interface name to the union of its property names across both apps.
     *
     * The union is deliberate: `ProductImage` and `Variant` are declared in the
     * client AND the dashboard, and the two declarations need not agree. Taking
     * the union means a field either app invents is caught, which is the safe
     * direction — a per-app map would let one app's mistake hide behind the
     * other's correctness.
     */
    private static Map<String, Set<String>> typescriptInterfaces() throws IOException {
        Map<String, Set<String>> interfaces = new LinkedHashMap<>();

        for (Path source : angularSources()) {
            String text = stripComments(Files.readString(source));
            Matcher matcher = INTERFACE.matcher(text);
            while (matcher.find()) {
                String body = balanced(text, matcher.end() - 1, '{', '}');
                // Inline object literals hold their own keys, which belong to
                // no DTO field of this interface.
                body = body.replaceAll("\\{[^{}]*\\}", "");

                Set<String> properties =
                    interfaces.computeIfAbsent(matcher.group(1), key -> new TreeSet<>());
                Matcher property = PROPERTY.matcher(body);
                while (property.find()) {
                    properties.add(property.group(1));
                }
            }
        }
        return interfaces;
    }

    /**
     * The types reachable from an HTTP call: the type arguments themselves,
     * then everything their fields refer to, transitively.
     */
    private static Set<String> wireTypeClosure() throws IOException {
        Map<String, String> bodies = new HashMap<>();
        Set<String> roots = new TreeSet<>();

        for (Path source : angularSources()) {
            String text = stripComments(Files.readString(source));

            Matcher declaration = INTERFACE.matcher(text);
            while (declaration.find()) {
                bodies.merge(declaration.group(1),
                    balanced(text, declaration.end() - 1, '{', '}'), String::concat);
            }
            Matcher call = HTTP_CALL.matcher(text);
            while (call.find()) {
                Matcher name = TYPE_NAME.matcher(call.group(1));
                while (name.find()) {
                    roots.add(name.group(1));
                }
            }
        }

        roots.retainAll(bodies.keySet());
        Set<String> closure = new TreeSet<>(roots);
        Set<String> frontier = new TreeSet<>(roots);

        while (!frontier.isEmpty()) {
            Set<String> next = new TreeSet<>();
            for (String type : frontier) {
                // Field TYPE positions only — the text after each colon.
                Matcher field = Pattern
                    .compile(":\\s*((?:readonly\\s+)?[A-Za-z_][\\w.<>\\[\\]|\\s]*)")
                    .matcher(bodies.getOrDefault(type, ""));
                while (field.find()) {
                    Matcher name = TYPE_NAME.matcher(field.group(1));
                    while (name.find()) {
                        String candidate = name.group(1);
                        if (bodies.containsKey(candidate) && closure.add(candidate)) {
                            next.add(candidate);
                        }
                    }
                }
            }
            frontier = next;
        }
        return closure;
    }

    // --- plumbing ---

    private static List<Path> angularSources() throws IOException {
        List<Path> sources = new ArrayList<>();
        for (String app : List.of("client", "dashboard")) {
            Path root = repositoryRoot().resolve("frontend").resolve(app).resolve("src");
            if (!Files.isDirectory(root)) {
                continue;
            }
            try (Stream<Path> walk = Files.walk(root)) {
                walk.filter(Files::isRegularFile)
                    .filter(path -> path.toString().endsWith(".ts"))
                    .filter(path -> !path.getFileName().toString().endsWith(".spec.ts"))
                    .sorted()
                    .forEach(sources::add);
            }
        }
        return sources;
    }

    private static List<Path> sources(String directory, String extension) throws IOException {
        try (Stream<Path> walk = Files.walk(repositoryRoot().resolve(directory))) {
            return walk
                .filter(Files::isRegularFile)
                .filter(path -> path.toString().endsWith(extension))
                .filter(path -> !path.toString().replace('\\', '/').contains("/target/"))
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

    /** The text between the delimiter at {@code open} and its match. */
    private static String balanced(String text, int open, char opening, char closing) {
        int depth = 0;
        for (int index = open; index < text.length(); index++) {
            char character = text.charAt(index);
            if (character == opening) {
                depth++;
            } else if (character == closing) {
                depth--;
                if (depth == 0) {
                    return text.substring(open + 1, index);
                }
            }
        }
        return "";
    }
}
