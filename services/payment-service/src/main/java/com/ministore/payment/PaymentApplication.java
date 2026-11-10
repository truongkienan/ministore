package com.ministore.payment;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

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
 * No @EntityScan or @EnableJpaRepositories here, unlike the four services
 * TASK-202 touched. Those only need them because they share common.outbox, and
 * this service has no outbox yet — TASK-107 is what would add one. Declaring
 * either annotation now would REPLACE Boot's default scan for the sake of
 * nothing, and the failure mode is "Not a managed type" against a class that
 * never moved (Change Log v11.3).
 */
@SpringBootApplication
@ConfigurationPropertiesScan
public class PaymentApplication {

    public static void main(String[] args) {
        SpringApplication.run(PaymentApplication.class, args);
    }
}
