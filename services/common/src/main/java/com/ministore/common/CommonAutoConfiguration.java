package com.ministore.common;

import com.ministore.common.web.CorrelationIdFilter;
import com.ministore.common.web.GlobalExceptionHandler;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.context.annotation.Bean;
import com.ministore.common.web.CorrelationIdInterceptor;

/**
 * Registers the shared web infrastructure. A service gets all of it by adding
 * the common dependency — nothing to import or component-scan.
 */
@AutoConfiguration
public class CommonAutoConfiguration {

    @Bean
    public CorrelationIdFilter correlationIdFilter() {
        return new CorrelationIdFilter();
    }

    @Bean
    public GlobalExceptionHandler globalExceptionHandler() {
        return new GlobalExceptionHandler();
    }

    @Bean
    public CorrelationIdInterceptor correlationIdInterceptor() {
        return new CorrelationIdInterceptor();
    }
}
