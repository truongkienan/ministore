package com.ministore.contracts;

import com.google.protobuf.Descriptors.Descriptor;
import com.google.protobuf.Descriptors.FieldDescriptor;
import com.ministore.catalog.grpc.GetVariantsRequest;
import com.ministore.catalog.grpc.GetVariantsResponse;
import com.ministore.catalog.grpc.ProductLookupGrpc;
import com.ministore.catalog.grpc.VariantDetail;
import com.ministore.inventory.grpc.CheckAvailabilityRequest;
import com.ministore.inventory.grpc.CheckAvailabilityResponse;
import com.ministore.inventory.grpc.LineAvailability;
import com.ministore.inventory.grpc.RequestedLine;
import com.ministore.inventory.grpc.StockCheckGrpc;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static com.google.protobuf.Descriptors.FieldDescriptor.Type.BOOL;
import static com.google.protobuf.Descriptors.FieldDescriptor.Type.INT32;
import static com.google.protobuf.Descriptors.FieldDescriptor.Type.MESSAGE;
import static com.google.protobuf.Descriptors.FieldDescriptor.Type.STRING;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * The contract's wire shape, TASK-088 — the contracts module's first tests.
 *
 * This is deliberately a change detector, which is usually a smell and here is
 * the entire point: a wire contract may only change on purpose. Two services
 * regenerate from this one proto (TASK-199), so they can never disagree with
 * each other — but nothing stopped the proto itself being edited incompatibly.
 * Change field 8 from string to int32, or reuse a retired number, and both sides
 * would regenerate happily and fail on the wire at runtime.
 *
 * **Field names are deliberately NOT asserted.** The wire carries numbers, not
 * names, so renaming a field is a source-compatibility question rather than a
 * contract break. Numbers, types and repeated-ness are what the bytes depend on.
 *
 * The exact field COUNT is asserted, so adding a field fails this test until it
 * is listed here. That is intended: it makes extending the contract a deliberate
 * act rather than something that happens quietly. Adding image_url = 11 and
 * image_alt = 12 in TASK-085 would have landed here first.
 */
class ContractShapeTest {

    /** Whether the bytes for this field number mean what they used to. */
    private record Field(FieldDescriptor.Type type, boolean repeated) {
    }

    private static Field one(FieldDescriptor.Type type) {
        return new Field(type, false);
    }

    private static Field many(FieldDescriptor.Type type) {
        return new Field(type, true);
    }

    // --- product_lookup.proto ---

    @Test
    void getVariantsRequestIsUnchanged() {
        assertShape(GetVariantsRequest.getDescriptor(), Map.of(
            1, many(STRING)));
    }

    @Test
    void getVariantsResponseIsUnchanged() {
        assertShape(GetVariantsResponse.getDescriptor(), Map.of(
            1, many(MESSAGE),
            2, many(STRING)));
    }

    /**
     * The widest message in the system, and the one most likely to grow —
     * order_items snapshots almost all of it at checkout, so a change here
     * reaches further than it looks.
     */
    @Test
    void variantDetailIsUnchanged() {
        Map<Integer, Field> expected = new LinkedHashMap<>();
        expected.put(1, one(STRING));    // variant_id
        expected.put(2, one(STRING));    // product_id
        expected.put(3, one(STRING));    // product_slug
        expected.put(4, one(STRING));    // sku
        expected.put(5, one(STRING));    // product_name
        expected.put(6, one(STRING));    // variant_name
        expected.put(7, one(STRING));    // unit_code
        // A decimal STRING, never a double. Protobuf has no decimal type and a
        // double cannot represent money exactly — the same reason the Kafka
        // payloads quote prices. Changing this to a numeric type would be the
        // single worst break available in this contract.
        expected.put(8, one(STRING));    // price
        expected.put(9, one(STRING));    // currency
        expected.put(10, one(BOOL));     // purchasable
        expected.put(11, one(STRING));   // image_url   — added by TASK-085
        expected.put(12, one(STRING));   // image_alt   — added by TASK-085

        assertShape(VariantDetail.getDescriptor(), expected);
    }

    // --- stock_check.proto ---

    @Test
    void checkAvailabilityRequestIsUnchanged() {
        assertShape(CheckAvailabilityRequest.getDescriptor(), Map.of(
            1, many(MESSAGE)));
    }

    @Test
    void requestedLineIsUnchanged() {
        assertShape(RequestedLine.getDescriptor(), Map.of(
            1, one(STRING),
            2, one(INT32)));
    }

    @Test
    void checkAvailabilityResponseIsUnchanged() {
        assertShape(CheckAvailabilityResponse.getDescriptor(), Map.of(
            1, one(BOOL),
            2, many(MESSAGE)));
    }

    @Test
    void lineAvailabilityIsUnchanged() {
        assertShape(LineAvailability.getDescriptor(), Map.of(
            1, one(STRING),
            2, one(INT32),
            3, one(INT32),
            4, one(BOOL)));
    }

    // --- the method paths, which are also part of the wire contract ---

    /**
     * A client addresses a method by its full path, so the proto package and the
     * service name are as load-bearing as any field number. Renaming either
     * breaks every caller with UNIMPLEMENTED, which looks like a deployment
     * problem rather than a contract change.
     */
    @Test
    void theServicePathsAreUnchanged() {
        assertThat(ProductLookupGrpc.SERVICE_NAME).isEqualTo("ministore.catalog.v1.ProductLookup");
        assertThat(ProductLookupGrpc.getGetVariantsMethod().getFullMethodName())
            .isEqualTo("ministore.catalog.v1.ProductLookup/GetVariants");

        assertThat(StockCheckGrpc.SERVICE_NAME).isEqualTo("ministore.inventory.v1.StockCheck");
        assertThat(StockCheckGrpc.getCheckAvailabilityMethod().getFullMethodName())
            .isEqualTo("ministore.inventory.v1.StockCheck/CheckAvailability");
    }

    // --- helper ---

    private static void assertShape(Descriptor message, Map<Integer, Field> expected) {
        Map<Integer, Field> actual = new LinkedHashMap<>();
        for (FieldDescriptor field : message.getFields()) {
            actual.put(field.getNumber(), new Field(field.getType(), field.isRepeated()));
        }

        // containsExactlyInAnyOrderEntriesOf, so a field added OR removed fails.
        // Declaration order is irrelevant to the wire; presence and type are not.
        assertThat(actual)
            .as("wire shape of %s", message.getFullName())
            .containsExactlyInAnyOrderEntriesOf(expected);
    }
}
