package io.devflow.split;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

public final class GatewayApplication {
    public static void main(String[] args) throws Exception {
        if (args.length == 2 && "stomp-probe".equals(args[0])) {
            // The token comes on standard input to stay out of the process list.
            runStompProbe(new String(System.in.readAllBytes(), StandardCharsets.US_ASCII).strip(), args[1]);
            return;
        }
        Management.start(() -> true, () -> {});
    }

    private static void runStompProbe(String token, String expectedFrame) throws Exception {
        try (Socket socket = new Socket("127.0.0.1", 8080)) {
            socket.setSoTimeout(4000);
            OutputStream out = socket.getOutputStream();
            InputStream in = socket.getInputStream();
            String handshake = "GET /ws HTTP/1.1\r\nHost: localhost\r\nConnection: Upgrade\r\nUpgrade: websocket\r\n"
                    + "Sec-WebSocket-Version: 13\r\nSec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\n\r\n";
            out.write(handshake.getBytes(StandardCharsets.US_ASCII));
            out.flush();
            ByteArrayOutputStream headerBuf = new ByteArrayOutputStream();
            int b;
            while ((b = in.read()) != -1) {
                headerBuf.write(b);
                if (headerBuf.toString(StandardCharsets.US_ASCII).endsWith("\r\n\r\n")) {
                    break;
                }
            }
            if (!headerBuf.toString(StandardCharsets.US_ASCII).contains("101")) {
                throw new IllegalStateException("Expected 101 Switching Protocols, got: " + headerBuf);
            }
            byte[] payload = ("CONNECT\naccept-version:1.2\nAuthorization:Bearer " + token + "\n\n\0")
                    .getBytes(StandardCharsets.UTF_8);
            ByteArrayOutputStream frame = new ByteArrayOutputStream();
            frame.write(0x81);
            if (payload.length < 126) {
                frame.write(0x80 | payload.length);
            } else {
                frame.write(0x80 | 126);
                frame.write((payload.length >> 8) & 0xFF);
                frame.write(payload.length & 0xFF);
            }
            byte[] mask = {1, 2, 3, 4};
            frame.write(mask);
            for (int i = 0; i < payload.length; i++) {
                frame.write(payload[i] ^ mask[i % 4]);
            }
            out.write(frame.toByteArray());
            out.flush();
            byte[] resp = new byte[1024];
            int n = in.read(resp);
            String text = new String(resp, 0, Math.max(0, n), StandardCharsets.UTF_8);
            if (!text.contains(expectedFrame)) {
                throw new IllegalStateException("Expected STOMP " + expectedFrame + " but got: " + text);
            }
        }
    }
}
