package io.devflow.auth.internal.mfa;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.devflow.auth.internal.exception.AuthProblemException;
import io.devflow.auth.internal.mfa.MfaSeedProtection.Purpose;
import io.devflow.auth.internal.support.AuthMetrics;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.charset.StandardCharsets;
import java.security.ProviderException;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

@ExtendWith(OutputCaptureExtension.class)
class MfaCryptoTest {

    private static final byte[] RFC_SEED = "12345678901234567890".getBytes(StandardCharsets.US_ASCII);
    private static final UUID OWNER = UUID.randomUUID();
    private final MfaEntropy entropy = new MfaEntropy();
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private final AuthMetrics metrics = new AuthMetrics(
            new StaticListableBeanFactory(Map.of("meters", meters)).getBeanProvider(MeterRegistry.class));

    @ParameterizedTest
    @CsvSource({
            "59,94287082", "1111111109,07081804", "1111111111,14050471",
            "1234567890,89005924", "2000000000,69279037", "20000000000,65353130"
    })
    void matchesRfc6238AppendixBSha1Vectors(long seconds, String code) {
        String manualKey = MfaTotp.manualKey(RFC_SEED);
        assertThat(new MfaTotp(manualKey, 8).codeAt(Instant.ofEpochSecond(seconds))).isEqualTo(code);
        assertThat(MfaTotp.verify(RFC_SEED, code.substring(2), Instant.ofEpochSecond(seconds), -1))
                .isEqualTo(seconds / 30);
    }

    @Test
    void validAdjacentStepCannotReplayOrMoveReplayMarkerBackward() {
        Instant time = Instant.ofEpochSecond(60);
        long prior = MfaTotp.verify(RFC_SEED, "287082", time, -1);
        assertThat(prior).isEqualTo(1);
        assertThatThrownBy(() -> MfaTotp.verify(RFC_SEED, "287082", time, prior))
                .isInstanceOfSatisfying(AuthProblemException.class,
                        failure -> assertThat(failure.getCode()).isEqualTo("INVALID_MFA_CODE"));
    }

    @Test
    void keyRotationRetainsReadsAndBindsCiphertextToOwnerAndPurpose() {
        String oldKey = testKey("v1");
        String newKey = testKey("v2");
        MfaSeedProtection original = new MfaSeedProtection("v1", oldKey, entropy, metrics);
        var encrypted = original.encrypt(OWNER, Purpose.PENDING, RFC_SEED);
        var active = original.encrypt(OWNER, Purpose.ACTIVE, RFC_SEED);
        var rotated = new MfaSeedProtection("v2", oldKey + "," + newKey, entropy, metrics);
        assertThat(rotated.decrypt(OWNER, Purpose.PENDING, encrypted)).isEqualTo(RFC_SEED);
        assertThat(rotated.decrypt(OWNER, Purpose.ACTIVE, active)).isEqualTo(RFC_SEED);
        assertThat(rotated.encrypt(OWNER, Purpose.ACTIVE, RFC_SEED).keyId()).isEqualTo("v2");

        assertUnavailable(() -> rotated.decrypt(UUID.randomUUID(), Purpose.PENDING, encrypted));
        assertUnavailable(() -> rotated.decrypt(OWNER, Purpose.ACTIVE, encrypted));
        assertUnavailable(() -> new MfaSeedProtection("v2", newKey, entropy, metrics)
                .decrypt(OWNER, Purpose.PENDING, encrypted));
        assertUnavailable(() -> new MfaSeedProtection("v2", "v1=invalid," + newKey, entropy, metrics).requireReady());
        encrypted.ciphertext()[encrypted.ciphertext().length - 1] ^= 1;
        assertUnavailable(() -> rotated.decrypt(OWNER, Purpose.PENDING, encrypted));
    }

    @Test
    void reportsConfigurationAndDecryptFailuresUsingFixedReasons(CapturedOutput output) {
        String configured = testKey("private-key-id");
        var ready = new MfaSeedProtection("private-key-id", configured, entropy, metrics);
        assertThat(ready.isReady()).isTrue();
        assertThat(new MfaSeedProtection("", "", entropy, metrics).isReady()).isFalse();
        assertThat(new MfaSeedProtection("private-key-id", "private-malformed-fixture", entropy, metrics)
                .isReady()).isFalse();
        assertThat(new MfaSeedProtection("private-missing-id", configured, entropy, metrics).isReady()).isFalse();
        var missingEntropy = new MfaEntropy(new SecureRandom() {
            @Override
            public void nextBytes(byte[] bytes) {
                throw new ProviderException("private-provider-message");
            }
        });
        assertThat(new MfaSeedProtection("private-key-id", configured, missingEntropy, metrics).isReady()).isFalse();
        var pending = ready.encrypt(OWNER, Purpose.PENDING, RFC_SEED);
        assertUnavailable(() -> ready.decrypt(OWNER, Purpose.ACTIVE, pending));

        for (String reason : new String[] {"configuration_missing", "keyring_invalid", "active_key_missing",
                "active_key_unusable", "decryption_failed"}) {
            assertThat(meters.get("devflow.auth.mfa.seed_protection.failure").tag("reason", reason)
                    .counter().count()).isEqualTo(1);
            assertThat(output).contains("MFA seed protection unavailable reason=" + reason);
        }
        assertThat(output).doesNotContain("private-key-id", "private-missing-id", configured,
                "private-malformed-fixture", "private-provider-message", new String(RFC_SEED, StandardCharsets.US_ASCII));
    }

    @Test
    void seedGenerationFailsClosedOnEntropyProviderFailure() {
        var unavailableEntropy = new MfaEntropy(new SecureRandom() {
            @Override
            public void nextBytes(byte[] bytes) {
                throw new ProviderException("synthetic provider failure");
            }
        });
        assertUnavailable(() -> unavailableEntropy.bytes(MfaTotp.SEED_BYTES));
    }

    private String testKey(String keyId) {
        return keyId + "=" + Base64.getEncoder().encodeToString(entropy.bytes(32));
    }

    private void assertUnavailable(org.assertj.core.api.ThrowableAssert.ThrowingCallable action) {
        assertThatThrownBy(action).isInstanceOfSatisfying(AuthProblemException.class, failure -> {
            assertThat(failure.getCode()).isEqualTo("MFA_UNAVAILABLE");
            assertThat(failure.getCause()).isNull();
        });
    }
}
