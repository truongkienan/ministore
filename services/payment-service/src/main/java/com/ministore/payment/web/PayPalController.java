package com.ministore.payment.web;

import com.ministore.common.exception.BadRequestException;
import com.ministore.common.exception.ResourceNotFoundException;
import com.ministore.payment.config.StorefrontProperties;
import com.ministore.payment.repository.PaymentRepository;
import com.ministore.payment.service.PayPalPaymentService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * The storefront's PayPal endpoints — TASK-105.
 *
 * ---------------------------------------------------------------------------
 * OWNERSHIP IS THE AUTHORIZATION RULE, AND IT IS ENFORCED HERE.
 * ---------------------------------------------------------------------------
 * A customer token carries no roles and no permissions, so `SecurityConfig` can
 * only say "authenticated". The rule that matters — **a shopper may pay only
 * for their own order** — lives here, checked against `payments.customer_id`.
 * Without it any signed-in customer could capture a payment against someone
 * else's order by guessing a UUID.
 *
 * ---------------------------------------------------------------------------
 * A FOREIGN ORDER AND A NONEXISTENT ONE ARE THE SAME 404.
 * ---------------------------------------------------------------------------
 * Not a 403, which would confirm the order exists and turn this endpoint into a
 * way to enumerate other people's orders. order-service reaches the same
 * property from the other direction (v11.39: both are `ORDER_NOT_OWNED`), and
 * address-service uses a 404 as this does. What matters is that the two cases
 * are indistinguishable, not which code is chosen.
 *
 * ---------------------------------------------------------------------------
 * THE RETURN AND CANCEL URLS COME FROM THE CLIENT, AND THAT IS A DECISION.
 * ---------------------------------------------------------------------------
 * The storefront knows where its own checkout lives, and hard-coding
 * `localhost:4200` here would break the moment TASK-178 gives it a real host.
 * The risk of accepting them is an open redirect — PayPal would send the payer
 * wherever the caller said — so they are **validated against the configured
 * storefront origin** rather than trusted. A caller is authenticated, but an
 * authenticated attacker is still an attacker.
 */
@RestController
@RequestMapping("/api/v1/payments")
public class PayPalController {

    private final PayPalPaymentService paypal;
    private final PaymentRepository payments;
    private final StorefrontProperties storefront;

    public PayPalController(PayPalPaymentService paypal, PaymentRepository payments,
                            StorefrontProperties storefront) {
        this.paypal = paypal;
        this.payments = payments;
        this.storefront = storefront;
    }

    /** Where PayPal should send the payer back to. */
    public record ApprovalRequest(
        @NotBlank(message = "A return URL is required.") String returnUrl,
        @NotBlank(message = "A cancel URL is required.") String cancelUrl
    ) {
    }

    /** Where the storefront should send the payer next. */
    public record ApprovalResponse(String payPalOrderId, String approvalUrl) {
    }

    /** Whether the money has actually landed — see `settled`. */
    public record CaptureResponse(String status, boolean settled) {
    }

    /**
     * Create a PayPal order and return where to send the payer.
     *
     * 200 rather than 201: calling it twice returns the SAME PayPal order
     * rather than creating a second, so a reload is not a creation. `POST
     * /orders` in order-service makes the same distinction for the same reason
     * (v11.37).
     */
    @PostMapping("/{orderId}/paypal")
    public ResponseEntity<ApprovalResponse> createApproval(
        @PathVariable UUID orderId,
        @Valid @RequestBody ApprovalRequest request,
        @AuthenticationPrincipal Jwt customer) {

        requireOwnership(orderId, customer);
        requireOwnRedirect(request.returnUrl());
        requireOwnRedirect(request.cancelUrl());

        PayPalPaymentService.Approval approval =
            paypal.createApproval(orderId, request.returnUrl(), request.cancelUrl());

        return ResponseEntity.ok(
            new ApprovalResponse(approval.payPalOrderId(), approval.approvalUrl()));
    }

    /**
     * Capture an approved payment.
     *
     * **`settled` is the field that matters, and `status` alone is not enough.**
     * A capture PayPal accepted but has not settled — a bank-funded eCheck —
     * returns 200 with `settled: false`. The storefront must show "payment
     * received, awaiting clearance" for that, not a success and not an error.
     * Treating a 200 as paid is the defect the whole of this path is arranged to
     * prevent; TASK-106's webhook is what finally resolves it.
     */
    @PostMapping("/{orderId}/paypal/capture")
    public ResponseEntity<CaptureResponse> capture(@PathVariable UUID orderId,
                                                   @AuthenticationPrincipal Jwt customer) {
        requireOwnership(orderId, customer);

        boolean settled = paypal.capture(orderId);
        return ResponseEntity.ok(new CaptureResponse(
            settled ? "CAPTURED" : "AWAITING_SETTLEMENT", settled));
    }

    /**
     * The redirect target belongs to this storefront.
     *
     * PayPal sends the payer wherever these URLs point, so an unchecked value
     * is an open redirect into a page that can look exactly like this shop and
     * ask for a card number. Being authenticated does not make a caller
     * trustworthy.
     *
     * The message does NOT echo the rejected URL: it would be reflected back to
     * whoever supplied it and into the logs, which is the standard way a
     * refusal becomes its own small injection point.
     */
    private void requireOwnRedirect(String url) {
        if (!storefront.isOwn(url)) {
            throw new BadRequestException("REDIRECT_NOT_ALLOWED",
                "Return and cancel URLs must point at the storefront.");
        }
    }

    /**
     * The caller owns this order, or it does not exist as far as they are
     * concerned.
     *
     * The subject claim is the customer id, as every other customer-facing
     * endpoint in this project reads it.
     */
    private void requireOwnership(UUID orderId, Jwt customer) {
        UUID caller = UUID.fromString(customer.getSubject());

        boolean mine = payments.findByOrderId(orderId)
            .map(payment -> caller.equals(payment.getCustomerId()))
            .orElse(false);

        if (!mine) {
            // Deliberately the same answer as "no such order" — see the class comment.
            throw new ResourceNotFoundException("Payment for order", orderId);
        }
    }
}
