package com.ministore.payment;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
// Boot 4 package, NOT the Boot 3 org.springframework.boot.autoconfigure.domain
// one that most examples still show — it ships in spring-boot-persistence.
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;

/**
 * The tenth service, and the first of the two that had been commented out in the
 * parent pom since TASK-019 — TASK-101.
 *
 * Its database was provisioned in Phase 3 and has existed all along:
 * infra/postgres/init/01-create-databases.sh creates ministore_payment owned by
 * payment_user, and PAYMENT_DB_PASSWORD was already in infra/.env. So this task
 * needed no infrastructure work, only the module and three environment
 * variables.
 *
 * @EntityScan AND @EnableJpaRepositories ARRIVED WITH TASK-103, which gave this
 * service an outbox earlier than TASK-101 predicted. TASK-101's comment here
 * said they were unnecessary "because this service has no outbox yet — TASK-107
 * is what would add one"; Cash on Delivery needed one first, to publish
 * PaymentSucceeded in the same transaction as the capture.
 *
 * BOTH PACKAGES MUST BE LISTED IN EACH. Declaring either annotation REPLACES
 * Boot's default scan rather than adding to it, so naming only the common
 * package would drop every entity and repository this service owns — and the
 * failure reads "Not a managed type" for a class that never moved, which points
 * nowhere near this annotation. Change Log v11.3 records it being verified that
 * way in catalog.
 */
@SpringBootApplication
@ConfigurationPropertiesScan
@EntityScan({"com.ministore.payment", "com.ministore.common.outbox"})
@EnableJpaRepositories({"com.ministore.payment", "com.ministore.common.outbox"})
public class PaymentApplication {

    public static void main(String[] args) {
        SpringApplication.run(PaymentApplication.class, args);
    }
}
