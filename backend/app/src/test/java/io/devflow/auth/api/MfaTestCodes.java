package io.devflow.auth.api;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Locale;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

final class MfaTestCodes {
    private static final String BASE32 = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";

    private MfaTestCodes() {}

    static byte[] decode(String key) {
        byte[] bytes = new byte[key.length() * 5 / 8];
        int bits = 0;
        int buffer = 0;
        int offset = 0;
        for (char character : key.toCharArray()) {
            int value = BASE32.indexOf(character);
            if (value < 0) {
                throw new IllegalArgumentException("Invalid fixture Base32");
            }
            buffer = (buffer << 5) | value;
            bits += 5;
            if (bits >= 8) {
                bits -= 8;
                bytes[offset++] = (byte) (buffer >> bits);
            }
        }
        return bytes;
    }

    static String at(String key, Instant time) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA1");
        mac.init(new SecretKeySpec(decode(key), "HmacSHA1"));
        byte[] hmac = mac.doFinal(ByteBuffer.allocate(Long.BYTES).putLong(time.getEpochSecond() / 30).array());
        int offset = hmac[hmac.length - 1] & 0x0f;
        int code = ByteBuffer.wrap(hmac, offset, Integer.BYTES).getInt() & Integer.MAX_VALUE;
        return String.format(Locale.ROOT, "%06d", code % 1_000_000);
    }

    static String hash(String code) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(code.getBytes(StandardCharsets.UTF_8)));
    }
}
