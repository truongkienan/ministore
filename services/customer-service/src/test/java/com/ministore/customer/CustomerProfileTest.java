package com.ministore.customer;

import com.ministore.customer.client.AddressHierarchyClient;
import com.ministore.customer.event.CustomerRegisteredPayload;
import com.ministore.customer.service.CustomerSetupService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.util.UUID;
import java.time.Instant;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The ownership model — customer-service's first tests, TASK-088.
 *
 * This is the highest-risk untested behaviour in the project: ownership is the
 * ENTIRE authorization model here, because a customer token carries no roles and
 * no perms (authentication.md: "A customer is authorized by ownership ... checked
 * against sub in the service, never from a claim"). There is no @PreAuthorize to
 * fall back on and @EnableMethodSecurity is deliberately absent, so if the check
 * in CustomerProfileService is wrong, nothing else catches it.
 *
 * AddressHierarchyClient is mocked at class level because the context needs the
 * bean, not because these tests use it — its base-url points at localhost:1, so
 * an accidental call fails loudly rather than hanging.
 */
@AutoConfigureMockMvc
class CustomerProfileTest extends AbstractIntegrationTest {

    private static final String CUSTOMERS = "/api/v1/customers";

    @Autowired private MockMvc mvc;
    @Autowired private CustomerSetupService setup;

    @MockitoBean private AddressHierarchyClient addresses;

    private final UUID customer = UUID.randomUUID();
    private final UUID other = UUID.randomUUID();

    @Test
    void anUnauthenticatedCallIsRefused() throws Exception {
        mvc.perform(get(CUSTOMERS + "/me"))
            .andExpect(status().isUnauthorized());
    }

    @Test
    void meReturnsTheCallersOwnProfile() throws Exception {
        seedProfile(customer, "alice@example.com", "Alice");

        mvc.perform(get(CUSTOMERS + "/me").with(asCustomer(customer)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.id").value(customer.toString()))
            .andExpect(jsonPath("$.email").value("alice@example.com"))
            .andExpect(jsonPath("$.fullName").value("Alice"));
    }

    /**
     * 403, not 404. The caller has already proven who they are, so "that is not
     * yours" leaks nothing they did not already know — and TASK-080 specifies it.
     */
    @Test
    void readingAnotherCustomersProfileIsForbidden() throws Exception {
        seedProfile(customer, "alice@example.com", "Alice");
        seedProfile(other, "bob@example.com", "Bob");

        mvc.perform(get(CUSTOMERS + "/" + other).with(asCustomer(customer)))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("ACCESS_DENIED"));
    }

    /**
     * The assertion that pins the ORDER of the check. requireOwnership runs
     * before load, so an id that exists nowhere is still 403 — a 404 here would
     * confirm non-existence to a caller who has no business asking, turning the
     * endpoint into an existence oracle.
     */
    @Test
    void aForeignIdThatExistsNowhereIsStillForbiddenNotNotFound() throws Exception {
        seedProfile(customer, "alice@example.com", "Alice");

        mvc.perform(get(CUSTOMERS + "/" + UUID.randomUUID()).with(asCustomer(customer)))
            .andExpect(status().isForbidden());
    }

    /** Explicitly naming your own id is allowed; it resolves the same row as /me. */
    @Test
    void readingYourOwnProfileByIdIsTheSameAsMe() throws Exception {
        seedProfile(customer, "alice@example.com", "Alice");

        mvc.perform(get(CUSTOMERS + "/" + customer).with(asCustomer(customer)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.id").value(customer.toString()));
    }

    /**
     * 404, not an empty profile. Nothing creates a row until CustomerRegistered
     * arrives, so an authenticated customer with no profile is a real state.
     */
    @Test
    void aCallerWithNoProfileRowIsNotFound() throws Exception {
        mvc.perform(get(CUSTOMERS + "/me").with(asCustomer(customer)))
            .andExpect(status().isNotFound())
            .andExpect(jsonPath("$.code").value("RESOURCE_NOT_FOUND"));
    }

    @Test
    void updatingMyProfilePersistsEveryField() throws Exception {
        seedProfile(customer, "alice@example.com", "Alice");

        mvc.perform(put(CUSTOMERS + "/me")
                .with(asCustomer(customer))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"fullName":"Alice Nguyen","phone":"0912345678",
                     "dateOfBirth":"1990-05-17","gender":"FEMALE",
                     "avatarUrl":"https://img.test/a.jpg"}
                    """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.fullName").value("Alice Nguyen"))
            .andExpect(jsonPath("$.phone").value("0912345678"))
            .andExpect(jsonPath("$.gender").value("FEMALE"));

        // Read back through a separate request, so this proves persistence
        // rather than the response echoing what was sent.
        mvc.perform(get(CUSTOMERS + "/me").with(asCustomer(customer)))
            .andExpect(jsonPath("$.dateOfBirth").value("1990-05-17"))
            .andExpect(jsonPath("$.avatarUrl").value("https://img.test/a.jpg"));
    }

    @Test
    void updatingAnotherCustomersProfileIsForbiddenAndChangesNothing() throws Exception {
        seedProfile(customer, "alice@example.com", "Alice");
        seedProfile(other, "bob@example.com", "Bob");

        mvc.perform(put(CUSTOMERS + "/" + other)
                .with(asCustomer(customer))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"fullName\":\"Hacked\"}"))
            .andExpect(status().isForbidden());

        mvc.perform(get(CUSTOMERS + "/me").with(asCustomer(other)))
            .andExpect(jsonPath("$.fullName").value("Bob"));
    }

    /** An empty phone from a cleared form means "removed", not "empty string". */
    @Test
    void anEmptyPhoneOrAvatarIsStoredAsNullNotAsBlank() throws Exception {
        seedProfile(customer, "alice@example.com", "Alice");

        mvc.perform(put(CUSTOMERS + "/me")
                .with(asCustomer(customer))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"fullName\":\"Alice\",\"phone\":\"\",\"avatarUrl\":\"\"}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.phone").doesNotExist())
            .andExpect(jsonPath("$.avatarUrl").doesNotExist());
    }

    @Test
    void aBlankFullNameIsRejected() throws Exception {
        seedProfile(customer, "alice@example.com", "Alice");

        mvc.perform(put(CUSTOMERS + "/me")
                .with(asCustomer(customer))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"fullName\":\"  \"}"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }

    @Test
    void aNonVietnamesePhoneIsRejected() throws Exception {
        seedProfile(customer, "alice@example.com", "Alice");

        mvc.perform(put(CUSTOMERS + "/me")
                .with(asCustomer(customer))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"fullName\":\"Alice\",\"phone\":\"+15551234567\"}"))
            .andExpect(status().isBadRequest());
    }

    @Test
    void aFutureDateOfBirthIsRejected() throws Exception {
        seedProfile(customer, "alice@example.com", "Alice");

        mvc.perform(put(CUSTOMERS + "/me")
                .with(asCustomer(customer))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"fullName\":\"Alice\",\"dateOfBirth\":\"2099-01-01\"}"))
            .andExpect(status().isBadRequest());
    }

    /**
     * Email is a replica maintained by event, not an editable field —
     * customer-auth-service owns it. UpdateProfileRequest has no email
     * component, so one sent in the body is ignored rather than applied.
     */
    @Test
    void emailCannotBeChangedThroughTheProfileEndpoint() throws Exception {
        seedProfile(customer, "alice@example.com", "Alice");

        mvc.perform(put(CUSTOMERS + "/me")
                .with(asCustomer(customer))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"fullName\":\"Alice\",\"email\":\"attacker@example.com\"}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.email").value("alice@example.com"));
    }

    // --- helpers ---

    private RequestPostProcessor asCustomer(UUID customerId) {
        return jwt().jwt(builder -> builder
            .subject(customerId.toString())
            .claim("typ", "access"));
    }

    /** The production path: the same call CustomerEventListener makes. */
    private void seedProfile(UUID customerId, String email, String fullName) {
        setup.createIfAbsent(new CustomerRegisteredPayload(
            customerId, email, fullName, Instant.now()));
    }
}
