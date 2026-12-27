package io.devflow.split.ws;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class StompFrameTest {
    @Test
    void decodesEscapedHeadersExceptOnConnectAndKeepsTheFirstOccurrence() {
        var frame = StompFrame.parse("\n\r\nSUBSCRIBE\r\nid:a\\cb\\\\n\\r\\n\r\nid:second\r\n\r\n\0\n");
        assertThat(frame.command()).isEqualTo("SUBSCRIBE");
        assertThat(frame.headers()).isEqualTo(Map.of("id", "a:b\\n\r\n"));
        assertThat(StompFrame.parse("CONNECT\nlogin:a\\cb:c\n\n\0").headers()).isEqualTo(Map.of("login", "a\\cb:c"));
        assertThat(StompFrame.parse("STOMP\nlogin:a\\cb:c\n\n\0").headers()).isEqualTo(Map.of("login", "a\\cb:c"));
        assertThat(StompFrame.parse("\r\n\n")).isNull();
    }

    @Test
    void neverPicksOneOfTwoCredentials() {
        assertThat(StompFrame.parse("CONNECT\nAuthorization:Bearer a\nauthorization:Bearer b\n\n\0").headers())
                .isEqualTo(Map.of("Authorization", ""));
    }

    @Test
    void refusesMalformedAndOversizedFrames() {
        for (String frame : List.of("SUBSCRIBE\nid:1\n\n", "SUBSCRIBE\nid:1\n\nbody\0", "SUBSCRIBE\nid\n\n\0",
                "SUBSCRIBE\n:1\n\n\0", "SUBSCRIBE\nid:a:b\n\n\0", "SUBSCRIBE\nid:a\\t\n\n\0", "SUBSCRIBE\nid:a\\\n\n\0",
                "SUBSCRIBE\nid:1\r2\n\n\0", "SUBSCRIBE\ncontent-length:4\n\n\0", "subscribe\nid:1\n\n\0",
                "UNSUBSCRIBE\nid:1\n\n\0SUBSCRIBE\nid:1\n\n\0", "SUBSCRIBE\nid:" + "a".repeat(8192) + "\n\n\0",
                "SUBSCRIBE\nid:" + "\u20ac".repeat(3000) + "\n\n\0")) {
            assertThatIllegalArgumentException().as(frame.substring(0, 20 > frame.length() ? frame.length() : 20))
                    .isThrownBy(() -> StompFrame.parse(frame));
        }
    }

    @Test
    void escapesOutgoingHeadersOnly() {
        assertThat(StompFrame.encode("MESSAGE", Map.of("subscription", "a:b\\\r\n"), "{\"a\":1}"))
                .isEqualTo("MESSAGE\nsubscription:a\\cb\\\\\\r\\n\n\n{\"a\":1}\0");
    }
}
