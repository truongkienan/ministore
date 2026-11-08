package com.ministore.customerauth;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
// Boot 4 package, NOT the Boot 3 org.springframework.boot.autoconfigure.domain
// one that most examples still show — it ships in spring-boot-persistence.
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;

@SpringBootApplication
@ConfigurationPropertiesScan
/*
 * @EntityScan and @EnableJpaRepositories are here because TASK-202 moved
 * OutboxEvent and OutboxEventRepository into `common`, and Boot finds neither
 * by default: it scans from THIS class's package, which never contains
 * com.ministore.common.outbox.
 *
 * BOTH PACKAGES MUST BE LISTED IN EACH. Declaring either annotation REPLACES
 * the default scan rather than adding to it, so naming only the common package
 * would drop every entity and repository this service owns — the failure reads
 * "Not a managed type" for a class that never moved, which points nowhere near
 * this annotation. Verified by deleting the local package from the list and
 * watching the service fail exactly that way.
 */
@EntityScan({"com.ministore.customerauth", "com.ministore.common.outbox"})
@EnableJpaRepositories({"com.ministore.customerauth", "com.ministore.common.outbox"})
public class CustomerAuthApplication {

    public static void main(String[] args) {
        SpringApplication.run(CustomerAuthApplication.class, args);
    }
}
