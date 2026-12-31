package io.devflow.ai.internal.ask;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class FoldingTest {

    @ParameterizedTest
    @CsvSource(delimiter = ';', quoteCharacter = '`', textBlock = """
            Đơn hàng: ĐÃ xong!     ; don hang da xong
            T-017, PR #8           ; t-017 pr #8
            What's   new?          ; what s new
            日本                   ; ``
            """)
    void keepsPlainWords(String text, String folded) {
        assertThat(Folding.fold(text)).isEqualTo(folded);
    }
}
