package io.devflow.auth.internal.antiabuse;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.devflow.auth.internal.TestAuthApplication;
import io.devflow.auth.internal.security.RateLimiterService;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * T-050 (design D9): the Turnstile Siteverify call on forgot-password can take up to its 2 s connect plus 3 s read
 * timeout. It must run before the transaction opens, as on registration, or each slow call holds a pooled database
 * connection and a burst of them exhausts the pool for every endpoint.
 */
@SpringBootTest(classes = TestAuthApplication.class)
@AutoConfigureMockMvc
@DisplayName("Forgot password verifies Turnstile outside any transaction")
class ForgotPasswordTransactionBoundaryTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private RateLimiterService rateLimiterService;

    @MockitoBean
    private TurnstileService turnstileService;

    @BeforeEach
    void reset() {
        rateLimiterService.clearAll();
    }

    @Test
    void siteverifyRunsWithNoTransactionAndTheRequestStillSucceeds() throws Exception {
        AtomicReference<Boolean> transactionActive = new AtomicReference<>();
        doAnswer(invocation -> {
            transactionActive.set(TransactionSynchronizationManager.isActualTransactionActive());
            return null;
        }).when(turnstileService).verify(any(), any());

        mockMvc.perform(post("/api/v1/auth/forgot-password")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"nobody-boundary@devflow.io\",\"turnstileToken\":\"token\"}"))
                .andExpect(status().isAccepted());

        assertThat(transactionActive.get()).as("Turnstile was called").isNotNull();
        assertThat(transactionActive.get()).as("a transaction was active during Siteverify").isFalse();
    }
}
