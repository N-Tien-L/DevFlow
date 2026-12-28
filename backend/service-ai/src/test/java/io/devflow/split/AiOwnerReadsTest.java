package io.devflow.split;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class AiOwnerReadsTest {

    record Known(String title) {}

    /** During an upgrade Board may already send more than this service knows. */
    @Test
    void aFieldFromANewerOwnerIsIgnored() {
        assertThat(AiOwnerReads.parse("{\"title\":\"Pay\",\"addedLater\":true}", Known.class))
                .isEqualTo(new Known("Pay"));
    }
}
