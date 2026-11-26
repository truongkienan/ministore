package com.ministore.notification;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/**
 * The eleventh and last service — TASK-110, which opens Phase 11.
 *
 * NO @EntityScan AND NO @EnableJpaRepositories, unlike every other service
 * here, and the reason is not that they were forgotten. Both are JPA
 * annotations, and this service has no datastore at all yet: TASK-111 chooses
 * between MongoDB and PostgreSQL and TASK-112 defines the model. If the answer
 * is MongoDB neither annotation will ever apply.
 *
 * WHEN THEY DO ARRIVE, BOTH PACKAGES MUST BE LISTED IN EACH — v11.3 recorded
 * this being verified in catalog-service and payment-service repeats the
 * warning. Declaring either annotation REPLACES Boot's default scan rather than
 * adding to it, so naming only the common package drops every entity the
 * service owns, and the failure reads "Not a managed type" for a class that
 * never moved.
 *
 * @ConfigurationPropertiesScan SCANS THIS PACKAGE ONLY, which is why it is safe
 * here with nothing to bind: it finds the service's own @ConfigurationProperties
 * types, of which there are none yet, and does not reach into
 * `com.ministore.common` — `ServiceTokenProperties` lives there and is enabled
 * by whoever needs it, not by every service that depends on common.
 *
 * SO IT IS NOT LOAD-BEARING TODAY, and a break probe confirmed it: removing it
 * fails nothing. It is kept because every other service declares it and the
 * first @ConfigurationProperties type added here would otherwise bind silently
 * to nothing — which is this project's most expensive defect shape. Stated
 * rather than left implied, because "all eight breaks caught" would have been a
 * false claim about this one.
 *
 * WHAT THIS SERVICE MUST NEVER DO is already recorded: `architecture.md` lists
 * it as a "pure event consumer" whose must-not column reads "trigger or alter
 * any business process". So the shape to preserve through TASK-113 and TASK-115
 * is consume-and-read — no writes back into another service's domain, and no
 * synchronous call that an order or a payment waits on.
 */
@SpringBootApplication
@ConfigurationPropertiesScan
public class NotificationApplication {

    public static void main(String[] args) {
        SpringApplication.run(NotificationApplication.class, args);
    }
}
