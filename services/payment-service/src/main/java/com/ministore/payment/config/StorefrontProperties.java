package com.ministore.payment.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Where the storefront lives — TASK-105.
 *
 * ---------------------------------------------------------------------------
 * THIS EXISTS TO PREVENT AN OPEN REDIRECT, not to build URLs.
 * ---------------------------------------------------------------------------
 * `PayPalController` accepts `returnUrl` and `cancelUrl` from the caller,
 * because the storefront knows where its own checkout lives and hard-coding
 * `localhost:4200` here would break the moment TASK-178 gives it a real host.
 *
 * The cost of accepting them is that PayPal would send the payer wherever the
 * caller asked — including somewhere that looks like this shop and asks for a
 * card number. Being authenticated does not make a caller trustworthy. So the
 * URLs are checked against this origin and anything else is refused.
 *
 * @param baseUrl the storefront's origin, e.g. `http://localhost:4200`. No
 *                default: a blank value would accept every URL, which is the
 *                failure this is here to prevent, and silently.
 */
@ConfigurationProperties(prefix = "ministore.storefront")
public record StorefrontProperties(String baseUrl) {

    /**
     * Whether a redirect target belongs to the storefront.
     *
     * A prefix match on the configured origin. Crude on purpose: anything
     * cleverer invites the usual bypasses, and the only URLs this needs to
     * accept are two pages of one known application.
     */
    public boolean isOwn(String url) {
        return url != null && baseUrl != null && !baseUrl.isBlank()
            && url.startsWith(baseUrl);
    }
}
