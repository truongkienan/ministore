package com.ministore.notification.config;

import com.ministore.common.client.ServiceTokenClient;
import com.ministore.common.client.ServiceTokenProperties;
import com.ministore.notification.client.CustomerEmailClient;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.web.client.RestClient;

import java.time.Duration;

/**
 * The email channel's wiring — TASK-114.
 *
 * ---------------------------------------------------------------------------
 * @EnableScheduling LIVES HERE, NOT ON THE APPLICATION CLASS.
 * ---------------------------------------------------------------------------
 * Next to the only scheduled thing in the service, so the two are read
 * together — and so that a test which excludes this configuration gets no
 * worker AND no scheduler, rather than an idle scheduler looking for beans
 * that are not there.
 *
 * ---------------------------------------------------------------------------
 * A TIMED RestClient, BECAUSE THE DEFAULT WAITS FOREVER.
 * ---------------------------------------------------------------------------
 * TASK-108 found payment-service with no read timeout at all: a hung upstream
 * held a request thread indefinitely. The same applies to a scheduled worker,
 * where the symptom is quieter — the pass never finishes, `fixedDelay` never
 * fires again, and email delivery simply stops with nothing in the log.
 */
@Configuration
@EnableScheduling
@EnableConfigurationProperties(ServiceTokenProperties.class)
public class EmailConfig {

    /**
     * The customer lookup, with a service token.
     *
     * The STATIC `RestClient.builder()`, for v11.76's reason: the injectable
     * `RestClient.Builder` bean needs spring-boot-starter-restclient, and this
     * service has no web starter — it serves no HTTP at all.
     */
    @Bean
    public CustomerEmailClient customerEmailClient(
        ServiceTokenProperties serviceToken,
        @Value("${ministore.customer-service.base-url}") String customerServiceUrl,
        @Value("${ministore.customer-service.timeout:5s}") Duration timeout) {

        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory();
        requestFactory.setReadTimeout(timeout);

        RestClient http = RestClient.builder()
            .baseUrl(customerServiceUrl)
            .requestFactory(requestFactory)
            .build();

        return new CustomerEmailClient(http,
            ServiceTokenClient.withDefaultTransport(serviceToken));
    }
}
