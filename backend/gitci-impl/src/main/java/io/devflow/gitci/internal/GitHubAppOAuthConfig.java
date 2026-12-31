package io.devflow.gitci.internal;

import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Separate deployment key and origin from both sign-in OAuth and manual webhook secrets. */
@Component
final class GitHubAppOAuthConfig {
    static final String ROOT = "/api/v1/gitci/github-app/";
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Base64.Encoder URL = Base64.getUrlEncoder().withoutPadding();
    final boolean enabled;
    final String origin;
    final String slug;
    final String clientId;
    final String clientSecret;
    private final SecretKeySpec key;

    GitHubAppOAuthConfig(@Value("${devflow.gitci.github-app.enabled:false}") boolean enabled,
                         @Value("${devflow.gitci.github-app.origin:}") String origin,
                         @Value("${devflow.gitci.github-app.slug:}") String slug,
                         @Value("${devflow.gitci.github-app.client-id:}") String clientId,
                         @Value("${devflow.gitci.github-app.client-secret:}") String clientSecret,
                         @Value("${devflow.gitci.github-app.key:}") String encoded) {
        this.enabled = enabled;
        this.origin = origin;
        this.slug = slug;
        this.clientId = clientId;
        this.clientSecret = clientSecret;
        if (!enabled) {
            key = null;
            return;
        }
        try {
            URI uri = URI.create(origin);
            byte[] bytes = Base64.getDecoder().decode(encoded);
            if (!"https".equals(uri.getScheme()) || uri.getHost() == null || uri.getUserInfo() != null
                    || !origin.equals("https://" + uri.getRawAuthority()) || uri.getPort() > 65535 || uri.getPort() == 0
                    || !slug.matches("[a-z0-9][a-z0-9-]{0,99}") || !clientId.matches("[a-zA-Z0-9._-]{3,128}")
                    || !clientSecret.matches("[!-~]{16,256}") || bytes.length != 32
                    || MessageDigest.isEqual(bytes, new byte[32])) throw new IllegalArgumentException();
            key = new SecretKeySpec(bytes, "AES");
        } catch (IllegalArgumentException invalid) {
            throw new IllegalStateException("Invalid GitHub App OAuth configuration");
        }
    }

    String callback() { return origin + ROOT + "callback"; }

    static String random() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return URL.encodeToString(bytes);
    }

    static String hash(String value) { return HexFormat.of().formatHex(digest(value)); }
    static String challenge(String verifier) { return URL.encodeToString(digest(verifier)); }

    private static byte[] digest(String value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException impossible) {
            throw new IllegalStateException("Missing SHA-256");
        }
    }

    byte[] seal(String context, String content) {
        byte[] nonce = new byte[12];
        RANDOM.nextBytes(nonce);
        byte[] result = crypt(Cipher.ENCRYPT_MODE, context, nonce, content.getBytes(StandardCharsets.UTF_8));
        return ByteBuffer.allocate(12 + result.length).put(nonce).put(result).array();
    }

    String open(String context, byte[] envelope) {
        if (envelope == null || envelope.length < 29) throw new IllegalStateException("Invalid OAuth envelope");
        byte[] nonce = new byte[12];
        byte[] body = new byte[envelope.length - 12];
        ByteBuffer.wrap(envelope).get(nonce).get(body);
        return new String(crypt(Cipher.DECRYPT_MODE, context, nonce, body), StandardCharsets.UTF_8);
    }

    private byte[] crypt(int mode, String context, byte[] nonce, byte[] bytes) {
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(mode, key, new GCMParameterSpec(128, nonce));
            cipher.updateAAD(("gitci:app:v1:" + clientId + ":" + context).getBytes(StandardCharsets.UTF_8));
            return cipher.doFinal(bytes);
        } catch (GeneralSecurityException invalid) {
            throw new IllegalStateException("GitHub App envelope unavailable");
        }
    }
}
