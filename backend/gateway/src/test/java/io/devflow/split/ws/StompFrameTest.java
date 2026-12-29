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
    void keepsTheBodyOfASendAsItWasCounted() {
        String body = "{\"message\":\"T\u1ea1o\\nhai d\u00f2ng\"}\r\n";
        int length = body.getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
        for (String head : List.of("SEND\ndestination:/app/chat\ncontent-length:" + length + "\n\n",
                "SEND\r\ndestination:/app/chat\r\ncontent-length:" + length + "\r\n\r\n",
                "SEND\ndestination:/app/chat\n\n")) {
            var frame = StompFrame.parse(head + body + "\0\r\n");
            assertThat(frame.body()).isEqualTo(body);
            assertThat(frame.headers()).containsEntry("destination", "/app/chat");
        }
        // The longest question that the API takes, in a script with three bytes per character.
        String longest = "SEND\ndestination:/app/chat\n\n" + "\u6f22".repeat(2000) + "\0";
        assertThat(StompFrame.parse(longest).body()).hasSize(2000);
        for (String frame : List.of("SEND\ncontent-length:" + (length - 1) + "\n\n" + body + "\0",
                "SEND\ncontent-length:x\n\n" + body + "\0", "SEND\n\na\0b\0", "SEND\ncontent-length:3\n\na\0b\0")) {
            assertThatIllegalArgumentException().isThrownBy(() -> StompFrame.parse(frame));
        }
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
