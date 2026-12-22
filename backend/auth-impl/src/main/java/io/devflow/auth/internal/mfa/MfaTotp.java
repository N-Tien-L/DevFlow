package io.devflow.auth.internal.mfa;

import com.bastiaanjansen.otp.TOTPGenerator;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import org.apache.commons.codec.binary.Base32;

final class MfaTotp {

    static final int SEED_BYTES = 20;
    private static final int PERIOD_SECONDS = 30;
    private static final Base32 BASE32 = new Base32();

    private final TOTPGenerator verifier;

    MfaTotp(String manualKey, int digits) {
        this.verifier = generator(manualKey, digits);
    }

    String codeAt(Instant time) {
        return verifier.at(time);
    }

    static String manualKey(byte[] seed) {
        // A 20-byte seed fills four Base32 groups and therefore has no padding.
        return BASE32.encodeToString(seed);
    }

    static String provisioningUri(String manualKey, String account) {
        try {
            return generator(manualKey, 6).getURI("DevFlow", account).toASCIIString();
        } catch (URISyntaxException | IllegalArgumentException failure) {
            throw MfaProblems.unavailable();
        }
    }

    /**
     * Accept the current step and one step of drift in either direction. A match in a spent
     * step is replay even in the event that the same digits also match an adjacent step.
     */
    static long verify(byte[] seed, String code, Instant now, long lastAcceptedStep) {
        if (code == null || !code.matches("[0-9]{6}")) {
            throw MfaProblems.invalidCode();
        }
        long current = Math.floorDiv(now.getEpochSecond(), PERIOD_SECONDS);
        long accepted = -1;
        boolean replayed = false;
        byte[] supplied = code.getBytes(StandardCharsets.US_ASCII);
        MfaTotp verifier = new MfaTotp(manualKey(seed), 6);
        for (long step = Math.max(0, current - 1); step <= current + 1; step++) {
            byte[] expected = verifier.codeAt(Instant.ofEpochSecond(step * PERIOD_SECONDS + 1)).getBytes(StandardCharsets.US_ASCII);
            if (MessageDigest.isEqual(expected, supplied)) {
                replayed |= step <= lastAcceptedStep;
                accepted = step;
            }
        }
        if (replayed || accepted < 0) {
            throw MfaProblems.invalidCode();
        }
        return accepted;
    }

    private static TOTPGenerator generator(String manualKey, int digits) {
        return new TOTPGenerator.Builder(manualKey)
                .withHOTPGenerator(hotp -> hotp.withPasswordLength(digits))
                .withPeriod(Duration.ofSeconds(PERIOD_SECONDS))
                .build();
    }
}
