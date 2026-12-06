package com.ministore.payment;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.util.UUID;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * `PayPalController` over HTTP — TASK-105.
 *
 * ---------------------------------------------------------------------------
 * THIS EXISTS BECAUSE A GUARD DEMANDED IT, AND THE GUARD WAS RIGHT.
 * ---------------------------------------------------------------------------
 * `ControllerHttpCoverageTest` in `common` failed the moment `PayPalController`
 * was written, and its list of known gaps may only SHRINK — otherwise "add it to
 * KNOWN_GAPS" becomes how the guard gets silenced. v11.66 records what it is
 * defending against: customer-auth-service's ten tests all called the SERVICE
 * directly, so removing a request body and changing a response shape broke
 * nothing in a suite that looked green.
 *
 * ---------------------------------------------------------------------------
 * WHAT IS ASSERTED HERE, AND WHAT IS NOT.
 * ---------------------------------------------------------------------------
 * The HTTP contract: routing, authentication, the ownership rule, request
 * validation and the status codes. **Not the PayPal calls** — those need the
 * sandbox and live in `PayPalOrdersClientTest`, and the capture shapes are in
 * `PayPalCaptureShapeTest`. A test here that reached PayPal would be slow,
 * credential-dependent and would fail in CI by design.
 *
 * So every case below is one the controller settles BEFORE calling the service:
 * a rejection, or a refusal. That is not a gap — it is the boundary this class
 * owns, and the three sibling classes own the rest.
 *
 * `jwt()` rather than a genuinely signed token: this service has ONE account
 * domain, so there is no cross-domain refusal to demonstrate at the signature.
 * order-service needs real signing precisely because it has two.
 */
@AutoConfigureMockMvc
@DisplayName("the PayPal endpoints over HTTP")
class PayPalApiTest extends AbstractIntegrationTest {

    private static final String RETURN_URL = "http://localhost:4200/checkout/paypal/return";
    private static final String CANCEL_URL = "http://localhost:4200/checkout/paypal/cancel";

    @Autowired private MockMvc mvc;

    private static String body(String returnUrl, String cancelUrl) {
        return """
            {"returnUrl": "%s", "cancelUrl": "%s"}
            """.formatted(returnUrl, cancelUrl);
    }

    /** The customer who owns the payment `insertPayment` created. */
    private UUID ownerOf(UUID paymentId) {
        return jdbc.queryForObject(
            "SELECT customer_id FROM payments WHERE id = ?", UUID.class, paymentId);
    }

    private UUID orderOf(UUID paymentId) {
        return jdbc.queryForObject(
            "SELECT order_id FROM payments WHERE id = ?", UUID.class, paymentId);
    }

    // =====================================================================
    //  Authentication
    // =====================================================================

    /**
     * NO TOKEN IS A 401, NOT A 403.
     *
     * Worth asserting because it only became true in this task. v11.42 records
     * that a chain with no authentication mechanism answers **403** from
     * `Http403ForbiddenEntryPoint`, and payment-service had no decoder at all
     * until TASK-105 wired one. So this test is the signal that the resource
     * server actually arrived — if it is ever removed, this flips back to 403.
     */
    @Test
    void anAnonymousCallerIsChallenged() throws Exception {
        mvc.perform(post("/api/v1/payments/{id}/paypal", UUID.randomUUID())
                .contentType(MediaType.APPLICATION_JSON)
                .content(body(RETURN_URL, CANCEL_URL)))
            .andExpect(status().isUnauthorized());
    }

    @Test
    void anAnonymousCallerCannotCaptureEither() throws Exception {
        mvc.perform(post("/api/v1/payments/{id}/paypal/capture", UUID.randomUUID()))
            .andExpect(status().isUnauthorized());
    }

    // =====================================================================
    //  Ownership — the rule SecurityConfig cannot express
    // =====================================================================

    /**
     * ANOTHER CUSTOMER'S ORDER IS A 404, NOT A 403.
     *
     * **This is the assertion that matters most in the class.** Without the
     * ownership check any signed-in customer could capture a payment against
     * someone else's order by guessing a UUID. And it must be a 404 rather than
     * a 403, because a 403 confirms the order exists and turns the endpoint
     * into a way to enumerate other people's orders.
     */
    @Test
    void aForeignOrderIsNotFound() throws Exception {
        UUID payment = insertPayment("PAYPAL", "125.50");
        UUID someoneElse = UUID.randomUUID();

        mvc.perform(post("/api/v1/payments/{id}/paypal", orderOf(payment))
                .with(jwt().jwt(j -> j.subject(someoneElse.toString())))
                .contentType(MediaType.APPLICATION_JSON)
                .content(body(RETURN_URL, CANCEL_URL)))
            .andExpect(status().isNotFound());
    }

    /**
     * And an order that does not exist is the SAME answer.
     *
     * The two being indistinguishable is the property; asserting them apart
     * would let a caller tell "not yours" from "no such thing".
     */
    @Test
    void anUnknownOrderIsTheSameNotFound() throws Exception {
        mvc.perform(post("/api/v1/payments/{id}/paypal", UUID.randomUUID())
                .with(jwt().jwt(j -> j.subject(UUID.randomUUID().toString())))
                .contentType(MediaType.APPLICATION_JSON)
                .content(body(RETURN_URL, CANCEL_URL)))
            .andExpect(status().isNotFound());
    }

    @Test
    void capturingAForeignOrderIsAlsoNotFound() throws Exception {
        UUID payment = insertPayment("PAYPAL", "125.50");

        mvc.perform(post("/api/v1/payments/{id}/paypal/capture", orderOf(payment))
                .with(jwt().jwt(j -> j.subject(UUID.randomUUID().toString()))))
            .andExpect(status().isNotFound());
    }

    // =====================================================================
    //  The open-redirect guard
    // =====================================================================

    /**
     * A RETURN URL POINTING SOMEWHERE ELSE IS REFUSED.
     *
     * PayPal sends the payer wherever these URLs point, so an unchecked value
     * is an open redirect into a page that can look exactly like this shop and
     * ask for a card number. The caller here is authenticated AND owns the
     * order — which is the point: being authenticated does not make a caller
     * trustworthy.
     */
    @Test
    void aReturnUrlOutsideTheStorefrontIsRefused() throws Exception {
        UUID payment = insertPayment("PAYPAL", "125.50");

        mvc.perform(post("/api/v1/payments/{id}/paypal", orderOf(payment))
                .with(jwt().jwt(j -> j.subject(ownerOf(payment).toString())))
                .contentType(MediaType.APPLICATION_JSON)
                .content(body("https://evil.example.com/collect", CANCEL_URL)))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("REDIRECT_NOT_ALLOWED"));
    }

    /** The cancel URL is checked too, which is easy to forget and equally exploitable. */
    @Test
    void aCancelUrlOutsideTheStorefrontIsRefused() throws Exception {
        UUID payment = insertPayment("PAYPAL", "125.50");

        mvc.perform(post("/api/v1/payments/{id}/paypal", orderOf(payment))
                .with(jwt().jwt(j -> j.subject(ownerOf(payment).toString())))
                .contentType(MediaType.APPLICATION_JSON)
                .content(body(RETURN_URL, "https://evil.example.com/collect")))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("REDIRECT_NOT_ALLOWED"));
    }

    /**
     * A LOOKALIKE HOST IS REFUSED, AND THIS TEST FOUND A REAL HOLE.
     *
     * `http://localhost:4200.evil.example.com/x` **starts with**
     * `http://localhost:4200`, so the first implementation — a `startsWith` on
     * the configured origin, with a comment calling it "crude on purpose" —
     * accepted it. A working open redirect into a page that can look exactly
     * like this shop and ask for a card number.
     *
     * It was caught on the first run that could execute it: Docker was stopped
     * for most of this task, so no `@SpringBootTest` here had ever run locally.
     * `StorefrontProperties.isOwn` now parses both sides and compares scheme,
     * host and port.
     */
    @Test
    void aLookalikeHostIsRefused() throws Exception {
        UUID payment = insertPayment("PAYPAL", "125.50");

        mvc.perform(post("/api/v1/payments/{id}/paypal", orderOf(payment))
                .with(jwt().jwt(j -> j.subject(ownerOf(payment).toString())))
                .contentType(MediaType.APPLICATION_JSON)
                .content(body("http://localhost:4200.evil.example.com/x", CANCEL_URL)))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("REDIRECT_NOT_ALLOWED"));
    }

    /**
     * USERINFO IS THE OTHER CLASSIC, and string matching loses to it too.
     *
     * `http://localhost:4200@evil.example.com/x` has host `evil.example.com` —
     * everything before the `@` is userinfo, which browsers honour and eyes
     * skip. Appending a `/` to the old prefix check would have closed the
     * lookalike case and left this one open, which is why the fix parses the
     * URL instead of matching harder.
     */
    @Test
    void aUserinfoTrickIsRefused() throws Exception {
        UUID payment = insertPayment("PAYPAL", "125.50");

        mvc.perform(post("/api/v1/payments/{id}/paypal", orderOf(payment))
                .with(jwt().jwt(j -> j.subject(ownerOf(payment).toString())))
                .contentType(MediaType.APPLICATION_JSON)
                .content(body("http://localhost:4200@evil.example.com/x", CANCEL_URL)))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("REDIRECT_NOT_ALLOWED"));
    }

    /**
     * A DIFFERENT PORT ON THE SAME HOST IS NOT THE STOREFRONT EITHER.
     *
     * `localhost:4201` is the dashboard. Nothing should be redirecting a payer
     * there, and the port is the only thing distinguishing them.
     */
    @Test
    void aDifferentPortOnTheSameHostIsRefused() throws Exception {
        UUID payment = insertPayment("PAYPAL", "125.50");

        mvc.perform(post("/api/v1/payments/{id}/paypal", orderOf(payment))
                .with(jwt().jwt(j -> j.subject(ownerOf(payment).toString())))
                .contentType(MediaType.APPLICATION_JSON)
                .content(body("http://localhost:4201/checkout", CANCEL_URL)))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("REDIRECT_NOT_ALLOWED"));
    }

    // =====================================================================
    //  Request validation
    // =====================================================================

    @Test
    void aMissingReturnUrlIsAValidationFailure() throws Exception {
        UUID payment = insertPayment("PAYPAL", "125.50");

        mvc.perform(post("/api/v1/payments/{id}/paypal", orderOf(payment))
                .with(jwt().jwt(j -> j.subject(ownerOf(payment).toString())))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"cancelUrl\": \"" + CANCEL_URL + "\"}"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }

    // =====================================================================
    //  Capture preconditions
    // =====================================================================

    /**
     * CAPTURING BEFORE AN APPROVAL EXISTS IS A CONFLICT, AND NEVER REACHES
     * PAYPAL.
     *
     * `provider_reference` is null until `createApproval` has run, and there is
     * nothing to capture against. Settled here rather than by letting PayPal
     * refuse a null id.
     */
    @Test
    void capturingBeforeAnApprovalExistsIsAConflict() throws Exception {
        UUID payment = insertPayment("PAYPAL", "125.50");

        mvc.perform(post("/api/v1/payments/{id}/paypal/capture", orderOf(payment))
                .with(jwt().jwt(j -> j.subject(ownerOf(payment).toString()))))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("PAYMENT_NOT_STARTED"));
    }
}
