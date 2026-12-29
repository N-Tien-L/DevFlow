package io.devflow.auth.internal.mfa;

import java.security.ProviderException;
import java.security.SecureRandom;
import org.springframework.stereotype.Component;

@Component
class MfaEntropy {

    private final SecureRandom random;

    MfaEntropy() {
        this(new SecureRandom());
    }

    MfaEntropy(SecureRandom random) {
        this.random = random;
    }

    byte[] bytes(int length) {
        byte[] bytes = new byte[length];
        try {
            random.nextBytes(bytes);
        } catch (ProviderException failure) {
            throw MfaProblems.unavailable();
        }
        return bytes;
    }
}
