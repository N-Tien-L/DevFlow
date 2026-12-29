package io.devflow.auth.internal;

import static org.assertj.core.api.Assertions.assertThat;

import io.devflow.auth.api.DeleteAccountRequest;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.Test;

/** T-049: account deletion takes exactly one of a password and a GitHub re-authentication grant. */
class DeleteAccountRequestTest {

    private final Validator validator = Validation.buildDefaultValidatorFactory().getValidator();

    @Test
    void exactlyOneCredentialIsRequired() {
        assertThat(validator.validate(new DeleteAccountRequest("Passw0rd!", null))).isEmpty();
        assertThat(validator.validate(new DeleteAccountRequest(null, "grant"))).isEmpty();
        assertThat(validator.validate(new DeleteAccountRequest(null, null))).isNotEmpty();
        assertThat(validator.validate(new DeleteAccountRequest(" ", ""))).isNotEmpty();
        assertThat(validator.validate(new DeleteAccountRequest("Passw0rd!", "grant"))).isNotEmpty();
    }

    @Test
    void toStringMasksBothSecrets() {
        assertThat(new DeleteAccountRequest("Passw0rd!", "grant-value").toString())
                .doesNotContain("Passw0rd!").doesNotContain("grant-value");
    }
}
