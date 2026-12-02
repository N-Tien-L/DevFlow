package io.devflow.auth.api;

import io.devflow.auth.api.validation.MaxUtf8Bytes;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Size;

/**
 * Request payload for erasing the caller's account. The caller re-authenticates with exactly one of:
 * <ul>
 *   <li>{@code password}: the current password, or</li>
 *   <li>{@code reauthToken}: a single-use grant from a fresh GitHub round trip with the linked account (T-049),
 *       for accounts that have no password.</li>
 * </ul>
 * A stolen session alone therefore cannot delete the account.
 */
public record DeleteAccountRequest(
        // No valid password is longer; checked in bytes so BCrypt never sees an over-long input.
        @MaxUtf8Bytes(value = MaxUtf8Bytes.BCRYPT_MAX, message = "The password is incorrect.")
        String password,

        @Size(max = 128, message = "The re-authentication token is malformed.")
        String reauthToken
) {

    /** Password-only form, kept for callers written before GitHub re-authentication existed. */
    public DeleteAccountRequest(String password) {
        this(password, null);
    }

    @AssertTrue(message = "Provide either your password or a GitHub re-authentication, not both.")
    public boolean isExactlyOneCredential() {
        return hasPassword() != hasReauthToken();
    }

    public boolean hasPassword() {
        return password != null && !password.isBlank();
    }

    public boolean hasReauthToken() {
        return reauthToken != null && !reauthToken.isBlank();
    }

    @Override
    public String toString() {
        return "DeleteAccountRequest[password=" + (password == null ? "null" : "***")
                + ", reauthToken=" + (reauthToken == null ? "null" : "***") + "]";
    }
}
