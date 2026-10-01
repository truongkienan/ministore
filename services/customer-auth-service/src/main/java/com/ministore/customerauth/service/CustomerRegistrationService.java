package com.ministore.customerauth.service;

import tools.jackson.databind.ObjectMapper;
import com.ministore.customerauth.domain.CustomerCredential;
import com.ministore.customerauth.domain.OutboxEvent;
import com.ministore.customerauth.exception.DuplicateEmailException;
import com.ministore.customerauth.repository.CustomerCredentialRepository;
import com.ministore.customerauth.repository.OutboxEventRepository;
import com.ministore.customerauth.web.dto.RegisterCustomerRequest;
import com.ministore.customerauth.web.dto.RegisterCustomerResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.ministore.customerauth.config.AuthProperties;
import com.ministore.customerauth.exception.PasswordTooShortException;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

@Service
public class CustomerRegistrationService {

    private static final Logger log = LoggerFactory.getLogger(CustomerRegistrationService.class);

    private final CustomerCredentialRepository credentials;
    private final OutboxEventRepository outbox;
    private final PasswordEncoder passwordEncoder;
    private final ObjectMapper objectMapper;
    private final AuthProperties properties;

    public CustomerRegistrationService(CustomerCredentialRepository credentials,
                                       OutboxEventRepository outbox,
                                       PasswordEncoder passwordEncoder,
                                       ObjectMapper objectMapper,
                                       AuthProperties properties) {
        this.credentials = credentials;
        this.outbox = outbox;
        this.passwordEncoder = passwordEncoder;
        this.objectMapper = objectMapper;
        this.properties = properties;
    }

    @Transactional
    public RegisterCustomerResponse register(RegisterCustomerRequest request) {
        if (request.password().length() < properties.passwordMinLength()) {
            throw new PasswordTooShortException(properties.passwordMinLength());
        }

        if (credentials.existsByEmail(request.email())) {
            throw new DuplicateEmailException();
        }

        CustomerCredential credential = new CustomerCredential(
            request.email(),
            passwordEncoder.encode(request.password()));

        try {
            credentials.saveAndFlush(credential);
        } catch (DataIntegrityViolationException ex) {
            // Two concurrent registrations both passed the check above.
            // The unique index is the real guarantee, not existsByEmail.
            throw new DuplicateEmailException();
        }

        outbox.save(new OutboxEvent(
            "Customer",
            credential.getCustomerId(),
            "CustomerRegistered",
            buildPayload(credential, request.fullName())));

        log.info("Registered customer {}", credential.getCustomerId());

        return new RegisterCustomerResponse(credential.getCustomerId(), credential.getEmail());
    }

    private String buildPayload(CustomerCredential credential, String fullName) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("customerId", credential.getCustomerId().toString());
        payload.put("email", credential.getEmail());
        payload.put("fullName", fullName);
        payload.put("registeredAt", Instant.now().toString());

        return objectMapper.writeValueAsString(payload);
    }
}
