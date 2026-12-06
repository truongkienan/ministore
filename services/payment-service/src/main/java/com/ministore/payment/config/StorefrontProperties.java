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
     * -----------------------------------------------------------------------
     * THE ORIGIN IS COMPARED COMPONENT BY COMPONENT, BECAUSE A PREFIX MATCH IS
     * EXPLOITABLE AND THIS ONE WAS.
     * -----------------------------------------------------------------------
     * The first version was `url.startsWith(baseUrl)`, with a comment calling
     * it "crude on purpose". It was crude in the direction that loses:
     *
     *     http://localhost:4200.evil.example.com/collect
     *
     * starts with `http://localhost:4200` and was **accepted** — a working open
     * redirect, into a page that can look exactly like this shop and ask for a
     * card number. `PayPalApiTest.aLookalikeHostIsRefused` caught it on the
     * first run that could execute it.
     *
     * Appending a `/` to the prefix would close that one case and not the
     * family: userinfo (`http://localhost:4200@evil.example.com`) and backslash
     * tricks defeat string matching in ways that are tedious to enumerate and
     * easy to get wrong once. Parsing both sides and comparing scheme, host and
     * port asks the question that actually matters — is this the same origin —
     * and a URL too malformed to parse is refused rather than guessed at.
     */
    public boolean isOwn(String url) {
        if (url == null || url.isBlank() || baseUrl == null || baseUrl.isBlank()) {
            return false;
        }

        try {
            java.net.URI target = new java.net.URI(url);
            java.net.URI origin = new java.net.URI(baseUrl);

            return target.getScheme() != null
                && target.getScheme().equalsIgnoreCase(origin.getScheme())
                && target.getHost() != null
                && target.getHost().equalsIgnoreCase(origin.getHost())
                && target.getPort() == origin.getPort();

        } catch (java.net.URISyntaxException e) {
            return false;
        }
    }
}
